import { spawn as nodeSpawn, type ChildProcessWithoutNullStreams, type SpawnOptionsWithoutStdio } from "node:child_process";
import { cp, mkdir, readFile, rename, stat, writeFile } from "node:fs/promises";
import path from "node:path";
import type { ChatMessage, ChatSettings } from "@mc/protocol";
import {
  externalAgentPrompt,
  type ExternalAgentPromptProfile,
  type ExternalAgentTriggerContext,
  type ExternalAgentTurnSettings,
} from "./antigravity-agent-bridge.js";
import { HERMES_MCP_SERVER_NAME } from "./hermes-config.js";
import { redactSensitiveText } from "./skill-security.js";

/**
 * Bridge from Minecraft `T` chat to DeepSeek harness (DSH).
 *
 * Each forwarded player message (or autonomy wake / game-event batch) runs one
 * `dsh --profile headless --json` process. The first turn starts a fresh DSH
 * Session; its id comes back in the opening `session` event and is stored, so
 * later turns continue the same conversation with `--session-id`. A generated
 * `--patch` file mounts this project's MCP server, so DSH sees the tools as
 * `mcp__minecraft_codex_companion__mc_*`. DSH answers and acts only through
 * those tools with owner `dsh-autoplay`; its final stdout text is never shown
 * to the player, mirroring the Hermes and Antigravity flows.
 *
 * DSH runs in a private workspace under the state directory. The workspace
 * holds a copy of the `play-minecraft` Skill under `.agents/skills`, which DSH
 * discovers as a project skill.
 */

export const DSH_OWNER = "dsh-autoplay";
export const DSH_PROMPT_PROFILE: ExternalAgentPromptProfile = {
  label: "DSH",
  owner: DSH_OWNER,
  toolPrefix: `mcp__${HERMES_MCP_SERVER_NAME}__`,
};

const SESSION_STATE_FILE = "dsh-session.json";
const SESSION_STATE_VERSION = 1;
const DEFAULT_TURN_TIMEOUT_MS = 180_000;
const MAX_ERROR_DETAIL = 300;
const MAX_CAPTURED_BYTES = 4 * 1024 * 1024;
const DSH_RECOVERY_MESSAGE = /^\s*(?:(?:恢复|重连|重置)(?:一下)?\s*(?:dsh|deepseek(?:\s*harness)?)(?:\s*会话)?|(?:dsh|deepseek(?:\s*harness)?)(?:\s*会话)?\s*(?:恢复|重连|重置)|(?:recover|reconnect|reset)\s+dsh|dsh\s+(?:recover|reconnect|reset))\s*[。！!]*\s*$/iu;

export function isDshRecoveryMessage(message: string): boolean {
  return DSH_RECOVERY_MESSAGE.test(message);
}

export type DshFailureCode =
  | "DSH_NOT_INSTALLED"
  | "DSH_TIMEOUT"
  | "DSH_SESSION_LOST"
  | "DSH_TURN_FAILED";

export class DshAgentError extends Error {
  constructor(message: string, readonly code: DshFailureCode) {
    super(message);
    this.name = "DshAgentError";
  }
}

interface StoredDshSession {
  version: 1;
  sessionId: string;
  createdAt: string;
  turnCount: number;
}

export interface DshAgentBridgeStatus {
  command: string;
  profile: string;
  workspace: string;
  patchPath: string;
  sessionId: string | null;
  turnCount: number;
  busy: boolean;
  queuedTurns: number;
  message: string;
}

export interface DshTurnResult {
  sessionId: string;
  /** DSH's final assistant text. Only for diagnostics: players see mc_chat output. */
  output: string;
}

type SpawnFunction = (
  command: string,
  args: readonly string[],
  options: SpawnOptionsWithoutStdio,
) => ChildProcessWithoutNullStreams;

export interface DshAgentBridgeOptions {
  stateDirectory: string;
  /** This project's Streamable HTTP MCP endpoint, e.g. http://127.0.0.1:8765/mcp. */
  mcpUrl: string;
  /** The `play-minecraft` Skill directory copied into the DSH workspace, when present. */
  skillDirectory?: string;
  environment?: NodeJS.ProcessEnv;
  spawn?: SpawnFunction;
  platform?: NodeJS.Platform;
  turnTimeoutMs?: number;
  now?: () => Date;
}

interface DshRunOutcome {
  sessionId: string | null;
  finalText: string | null;
  reason: string | null;
  error: string | null;
  exitCode: number | null;
  stderr: string;
}

/** YAML for the `--patch` file that mounts this project's MCP server in DSH. */
export function dshMcpPatchYaml(mcpUrl: string): string {
  return [
    "# Mounts the Minecraft Companion MCP server in DeepSeek harness (DSH).",
    "# Use with: dsh --profile headless --patch <this file>",
    "# Tools appear as mcp__minecraft_codex_companion__mc_*.",
    "- insert:",
    "    - id: mcp-minecraft-codex-companion",
    "      name: '@deepseek-ai/dsh-mcp-client'",
    "      config:",
    `        serverName: ${HERMES_MCP_SERVER_NAME}`,
    "        transport: streamable-http",
    `        url: ${JSON.stringify(mcpUrl)}`,
    "        toolCallTimeoutMs: 120000",
    "",
  ].join("\n");
}

function quoteWindowsArgument(value: string): string {
  if (/^[A-Za-z0-9_./:\\=-]+$/u.test(value)) return value;
  return `"${value.replace(/(\\*)"/gu, "$1$1\\\"").replace(/(\\+)$/u, "$1$1")}"`;
}

/** Depth-first search for a `sessionId` string in one parsed event. */
function findSessionId(value: unknown, depth = 0): string | null {
  if (!value || typeof value !== "object" || depth > 4) return null;
  const record = value as Record<string, unknown>;
  if (typeof record.sessionId === "string" && record.sessionId.trim()) return record.sessionId;
  for (const nested of Object.values(record)) {
    const found = findSessionId(nested, depth + 1);
    if (found) return found;
  }
  return null;
}

/** Folds the headless `--json` NDJSON stream into one outcome. */
export function parseDshJsonStream(stdout: string): Omit<DshRunOutcome, "exitCode" | "stderr"> {
  let sessionId: string | null = null;
  let finalText: string | null = null;
  let reason: string | null = null;
  let error: string | null = null;
  for (const line of stdout.split(/\r?\n/u)) {
    const trimmed = line.trim();
    if (!trimmed.startsWith("{")) continue;
    let event: Record<string, unknown>;
    try {
      event = JSON.parse(trimmed) as Record<string, unknown>;
    } catch {
      continue;
    }
    sessionId ??= findSessionId(event);
    if (event.type === "final") {
      if (typeof event.sessionId === "string") sessionId = event.sessionId;
      finalText = typeof event.text === "string" ? event.text : "";
      reason = typeof event.reason === "string" ? event.reason : null;
    } else if (event.type === "error") {
      error = typeof event.message === "string" ? event.message : "DSH 返回了错误";
    }
  }
  return { sessionId, finalText, reason, error };
}

export class DshAgentBridge {
  readonly #statePath: string;
  readonly #workspace: string;
  readonly #generatedPatchPath: string;
  readonly #mcpUrl: string;
  readonly #skillDirectory: string | undefined;
  readonly #environment: NodeJS.ProcessEnv;
  readonly #spawn: SpawnFunction;
  readonly #platform: NodeJS.Platform;
  readonly #turnTimeoutMs: number;
  readonly #now: () => Date;
  #queue: Promise<void> = Promise.resolve();
  #queueGeneration = 0;
  #pendingTurns = 0;
  #busy = false;
  #prepared = false;

  constructor(options: DshAgentBridgeOptions) {
    const root = path.join(path.resolve(options.stateDirectory), "dsh");
    this.#statePath = path.join(root, SESSION_STATE_FILE);
    this.#workspace = path.join(root, "workspace");
    this.#generatedPatchPath = path.join(root, "minecraft-mcp.patch.yml");
    this.#mcpUrl = options.mcpUrl;
    this.#skillDirectory = options.skillDirectory;
    this.#environment = options.environment ?? process.env;
    this.#spawn = options.spawn ?? (nodeSpawn as SpawnFunction);
    this.#platform = options.platform ?? process.platform;
    const configuredTimeout = Number(this.#environment.MC_DSH_TURN_TIMEOUT_MS);
    const timeout = options.turnTimeoutMs ?? (Number.isFinite(configuredTimeout) && configuredTimeout > 0
      ? configuredTimeout
      : DEFAULT_TURN_TIMEOUT_MS);
    this.#turnTimeoutMs = Math.min(15 * 60_000, Math.max(5_000, Math.trunc(timeout)));
    this.#now = options.now ?? (() => new Date());
  }

  get #command(): string {
    return this.#environment.MC_DSH_COMMAND?.trim() || "dsh";
  }

  get #profile(): string {
    return this.#environment.MC_DSH_PROFILE?.trim() || "headless";
  }

  get #patchPath(): string {
    return this.#environment.MC_DSH_PATCH?.trim() || this.#generatedPatchPath;
  }

  /**
   * Forward one Minecraft chat message (or game-event batch) to DSH. Turns are
   * serialized so the pinned DSH Session never runs two turns at once.
   */
  trigger(
    message: ChatMessage,
    settings: ChatSettings["persona"] | ExternalAgentTurnSettings,
    context: ExternalAgentTriggerContext | (() => ExternalAgentTriggerContext | undefined) = {},
  ): Promise<DshTurnResult> {
    const generation = this.#queueGeneration;
    this.#pendingTurns += 1;
    const execute = async (): Promise<DshTurnResult> => {
      if (generation !== this.#queueGeneration) {
        throw new DshAgentError("本条消息已被 DSH 会话重置取消；请重新发送需要执行的内容。", "DSH_TURN_FAILED");
      }
      this.#busy = true;
      try {
        await this.#prepareWorkspace();
        // Smart decisions are created only when the turn leaves the queue.
        const turnContext = (typeof context === "function" ? context() : context) ?? {};
        const prompt = externalAgentPrompt(message, settings, turnContext, DSH_PROMPT_PROFILE);
        return await this.#runTurn(prompt, generation);
      } finally {
        this.#busy = false;
      }
    };
    const next = this.#queue.then(execute, execute);
    const tracked = next.finally(() => {
      this.#pendingTurns = Math.max(0, this.#pendingTurns - 1);
    });
    this.#queue = tracked.then(() => undefined, () => undefined);
    return tracked;
  }

  /** Forget the pinned DSH Session and drop queued turns (the `重置 DSH` command). */
  async resetSession(): Promise<DshAgentBridgeStatus> {
    this.#queueGeneration += 1;
    await this.#clearSession();
    const status = await this.status();
    return { ...status, message: "已重置 DSH 会话；下一条消息会开启新的 DSH 会话。" };
  }

  async status(): Promise<DshAgentBridgeStatus> {
    const session = await this.#readSession();
    return {
      command: this.#command,
      profile: this.#profile,
      workspace: this.#workspace,
      patchPath: this.#patchPath,
      sessionId: session?.sessionId ?? null,
      turnCount: session?.turnCount ?? 0,
      busy: this.#busy,
      queuedTurns: Math.max(0, this.#pendingTurns - (this.#busy ? 1 : 0)),
      message: session
        ? `DSH 会话 ${session.sessionId} 已处理 ${session.turnCount} 轮`
        : "还没有 DSH 会话；下一条消息会新建一个",
    };
  }

  async #prepareWorkspace(): Promise<void> {
    if (this.#prepared) return;
    await mkdir(this.#workspace, { recursive: true });
    if (!this.#environment.MC_DSH_PATCH?.trim()) {
      await writeFile(this.#generatedPatchPath, dshMcpPatchYaml(this.#mcpUrl), { encoding: "utf8", mode: 0o600 });
    }
    if (this.#skillDirectory) {
      try {
        if ((await stat(path.join(this.#skillDirectory, "SKILL.md"))).isFile()) {
          await cp(this.#skillDirectory, path.join(this.#workspace, ".agents", "skills", "play-minecraft"), {
            recursive: true,
            force: true,
          });
        }
      } catch {
        // The Skill is guidance only; the per-turn prompt already carries the rules.
      }
    }
    this.#prepared = true;
  }

  async #runTurn(prompt: string, generation: number): Promise<DshTurnResult> {
    const session = await this.#readSession();
    let outcome = await this.#runProcess(prompt, session?.sessionId ?? null);
    if (session && outcome.finalText === null && /session|does not exist|adopt/iu.test(`${outcome.error ?? ""} ${outcome.stderr}`)) {
      // The stored Session can no longer be adopted (deleted, moved, or another
      // owner holds it). Start a fresh one once instead of failing every turn.
      if (generation !== this.#queueGeneration) {
        throw new DshAgentError("本条消息已被 DSH 会话重置取消；请重新发送需要执行的内容。", "DSH_TURN_FAILED");
      }
      await this.#clearSession();
      outcome = await this.#runProcess(prompt, null);
    }
    if (outcome.finalText === null) {
      const detail = redactSensitiveText(outcome.error ?? outcome.stderr)
        .replace(/\s+/gu, " ")
        .trim()
        .slice(0, MAX_ERROR_DETAIL);
      throw new DshAgentError(`DSH 本轮没有完成${detail ? `：${detail}` : ""}`, "DSH_TURN_FAILED");
    }
    const sessionId = outcome.sessionId ?? session?.sessionId;
    if (sessionId && generation === this.#queueGeneration) {
      const previous = session?.sessionId === sessionId ? session : null;
      await this.#saveSession({
        version: SESSION_STATE_VERSION,
        sessionId,
        createdAt: previous?.createdAt ?? this.#now().toISOString(),
        turnCount: (previous?.turnCount ?? 0) + 1,
      });
    }
    if (outcome.exitCode !== 0) {
      throw new DshAgentError(`DSH 本轮以 ${outcome.reason ?? `退出码 ${outcome.exitCode}`} 结束；已分配的游戏任务会继续运行。`, "DSH_TURN_FAILED");
    }
    return { sessionId: sessionId ?? "", output: redactSensitiveText(outcome.finalText) };
  }

  #runProcess(prompt: string, sessionId: string | null): Promise<DshRunOutcome> {
    const args = [
      "--profile", this.#profile,
      "--patch", this.#patchPath,
      "--json",
      "--approval-policy", "never",
      ...(sessionId ? ["--session-id", sessionId] : []),
      "-",
    ];
    const windows = this.#platform === "win32";
    // npm installs `dsh` as a .cmd shim on Windows, which needs a shell.
    const command = windows ? [this.#command, ...args].map(quoteWindowsArgument).join(" ") : this.#command;
    return new Promise<DshRunOutcome>((resolve, reject) => {
      let child: ChildProcessWithoutNullStreams;
      try {
        child = this.#spawn(command, windows ? [] : args, {
          cwd: this.#workspace,
          env: this.#environment,
          shell: windows,
          windowsHide: true,
        });
      } catch {
        reject(this.#notInstalled());
        return;
      }
      let stdout = "";
      let stderr = "";
      let settled = false;
      const finish = (action: () => void) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        action();
      };
      const timer = setTimeout(() => {
        child.kill();
        finish(() => reject(new DshAgentError(
          `DSH 在 ${Math.round(this.#turnTimeoutMs / 1_000)} 秒内没有完成本轮；已分配的游戏任务会继续运行。`,
          "DSH_TIMEOUT",
        )));
      }, this.#turnTimeoutMs);
      timer.unref?.();
      child.stdout.setEncoding("utf8");
      child.stderr.setEncoding("utf8");
      child.stdout.on("data", (chunk: string) => {
        if (stdout.length < MAX_CAPTURED_BYTES) stdout += chunk;
      });
      child.stderr.on("data", (chunk: string) => {
        if (stderr.length < MAX_CAPTURED_BYTES) stderr += chunk;
      });
      child.on("error", (caught: NodeJS.ErrnoException) => {
        finish(() => reject(caught.code === "ENOENT" ? this.#notInstalled() : new DshAgentError(
          `无法启动 DSH：${redactSensitiveText(caught.message)}`,
          "DSH_TURN_FAILED",
        )));
      });
      child.on("close", (exitCode) => {
        finish(() => {
          if (windows && exitCode !== 0 && !stdout.trim() && /not recognized|不是内部或外部命令/iu.test(stderr)) {
            reject(this.#notInstalled());
            return;
          }
          resolve({ ...parseDshJsonStream(stdout), exitCode, stderr });
        });
      });
      child.stdin.on("error", () => undefined);
      child.stdin.end(prompt, "utf8");
    });
  }

  #notInstalled(): DshAgentError {
    return new DshAgentError(
      `找不到 DSH 命令（${this.#command}）。请先安装 DeepSeek harness，或用 MC_DSH_COMMAND 指定 dsh 的完整路径。`,
      "DSH_NOT_INSTALLED",
    );
  }

  async #readSession(): Promise<StoredDshSession | null> {
    try {
      const parsed = JSON.parse(await readFile(this.#statePath, "utf8")) as Partial<StoredDshSession>;
      if (
        parsed.version !== SESSION_STATE_VERSION
        || typeof parsed.sessionId !== "string"
        || !/^[A-Za-z0-9._:-]{4,160}$/u.test(parsed.sessionId)
      ) return null;
      return {
        version: SESSION_STATE_VERSION,
        sessionId: parsed.sessionId,
        createdAt: typeof parsed.createdAt === "string" ? parsed.createdAt : this.#now().toISOString(),
        turnCount: Number.isInteger(parsed.turnCount) && Number(parsed.turnCount) >= 0 ? Number(parsed.turnCount) : 0,
      };
    } catch (caught) {
      const code = caught instanceof Error && "code" in caught ? (caught as NodeJS.ErrnoException).code : undefined;
      if (code === "ENOENT" || caught instanceof SyntaxError) return null;
      throw caught;
    }
  }

  async #saveSession(session: StoredDshSession): Promise<void> {
    await mkdir(path.dirname(this.#statePath), { recursive: true });
    const temporary = `${this.#statePath}.${process.pid}.tmp`;
    await writeFile(temporary, `${JSON.stringify(session, null, 2)}\n`, { encoding: "utf8", mode: 0o600 });
    await rename(temporary, this.#statePath);
  }

  async #clearSession(): Promise<void> {
    await mkdir(path.dirname(this.#statePath), { recursive: true });
    await writeFile(this.#statePath, "{}\n", { encoding: "utf8", mode: 0o600 });
  }
}
