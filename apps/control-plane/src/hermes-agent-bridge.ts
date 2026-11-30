import { randomBytes } from "node:crypto";
import { mkdir, readFile, rename, writeFile } from "node:fs/promises";
import path from "node:path";
import type { ChatMessage, ChatSettings } from "@mc/protocol";
import {
  externalAgentPrompt,
  type ExternalAgentPromptProfile,
  type ExternalAgentTriggerContext,
  type ExternalAgentTurnSettings,
} from "./antigravity-agent-bridge.js";
import type { RuntimeAiProvider } from "./ai-provider-store.js";
import { ControlError } from "./errors.js";
import { assertNetworkTargetAllowed, redactSensitiveText } from "./skill-security.js";

/**
 * Bridge from Minecraft `T` chat to a Nous Research Hermes Agent.
 *
 * Hermes runs its own gateway API server (OpenAI-compatible, default
 * http://127.0.0.1:8642) and is configured with this project's MCP server.
 * Each forwarded player message becomes one `/v1/chat/completions` turn in a
 * single pinned Hermes session (`X-Hermes-Session-Id`), so Hermes keeps its own
 * memory/persona while the transcript stays server-side. Hermes then answers
 * and acts exclusively through Minecraft MCP tools (`mc_chat`,
 * `mc_submit_ai_decision`, task tools) using owner `hermes-autoplay`; the text
 * it returns over HTTP is never shown to the player, mirroring the Antigravity
 * flow so replies cannot be duplicated.
 */

export const HERMES_OWNER = "hermes-autoplay";
export const HERMES_PROMPT_PROFILE: ExternalAgentPromptProfile = {
  label: "Hermes",
  owner: HERMES_OWNER,
};

export const DEFAULT_HERMES_BASE_URL = "http://127.0.0.1:8642";
export const DEFAULT_HERMES_MODEL = "hermes-agent";
const SESSION_STATE_FILE = "hermes-session.json";
const SESSION_STATE_VERSION = 1;
const DEFAULT_TURN_TIMEOUT_MS = 180_000;
const STATUS_TIMEOUT_MS = 5_000;
const MAX_ERROR_DETAIL = 300;
const HERMES_RECOVERY_MESSAGE = /^\s*(?:(?:恢复|重连|重置)(?:一下)?\s*(?:hermes|赫尔墨斯)(?:\s*会话)?|(?:hermes|赫尔墨斯)(?:\s*会话)?\s*(?:恢复|重连|重置)|(?:recover|reconnect|reset)\s+hermes|hermes\s+(?:recover|reconnect|reset))\s*[。！!]*\s*$/iu;

export function isHermesRecoveryMessage(message: string): boolean {
  return HERMES_RECOVERY_MESSAGE.test(message);
}

export type HermesFailureCode =
  | "HERMES_NOT_CONFIGURED"
  | "HERMES_API_KEY_MISSING"
  | "HERMES_UNREACHABLE"
  | "HERMES_AUTH_FAILED"
  | "HERMES_SESSION_CONFLICT"
  | "HERMES_BUSY"
  | "HERMES_TIMEOUT"
  | "HERMES_TURN_FAILED";

export class HermesAgentError extends Error {
  constructor(message: string, readonly code: HermesFailureCode) {
    super(message);
    this.name = "HermesAgentError";
  }
}

interface StoredHermesSession {
  version: 1;
  sessionId: string;
  createdAt: string;
  turnCount: number;
}

export interface HermesAgentBridgeStatus {
  configured: boolean;
  available: boolean;
  baseUrl: string | null;
  model: string | null;
  sessionId: string | null;
  turnCount: number;
  busy: boolean;
  queuedTurns: number;
  message: string;
}

export interface HermesTurnResult {
  sessionId: string;
  /** Hermes' final assistant text. Only for diagnostics: players see mc_chat output. */
  output: string;
}

interface HermesConnection {
  baseUrl: string;
  apiKey: string | null;
  model: string;
}

export interface HermesAgentBridgeOptions {
  stateDirectory: string;
  /** Returns the configured Hermes provider (decrypted key) or null. */
  resolveProvider: () => Promise<RuntimeAiProvider | null>;
  environment?: NodeJS.ProcessEnv;
  fetchImpl?: typeof fetch;
  turnTimeoutMs?: number;
  createSessionId?: () => string;
  now?: () => Date;
}

function defaultSessionId(): string {
  return `mc-companion-${randomBytes(12).toString("hex")}`;
}

function normalizedBaseUrl(value: string): string {
  // Accept both http://host:8642 and the OpenAI-style http://host:8642/v1.
  return value.trim().replace(/\/+$/u, "").replace(/\/v1$/iu, "");
}

function errorDetail(raw: string): string {
  try {
    const parsed = JSON.parse(raw) as { error?: { message?: unknown; code?: unknown } | string; detail?: unknown };
    if (typeof parsed.error === "string") return parsed.error;
    if (parsed.error && typeof parsed.error.message === "string") return parsed.error.message;
    if (typeof parsed.detail === "string") return parsed.detail;
  } catch {
    // Plain-text bodies are summarized below.
  }
  return raw;
}

export class HermesAgentBridge {
  readonly #statePath: string;
  readonly #resolveProvider: () => Promise<RuntimeAiProvider | null>;
  readonly #environment: NodeJS.ProcessEnv;
  readonly #fetch: typeof fetch;
  readonly #turnTimeoutMs: number;
  readonly #createSessionId: () => string;
  readonly #now: () => Date;
  #queue: Promise<void> = Promise.resolve();
  #queueGeneration = 0;
  #pendingTurns = 0;
  #busy = false;

  constructor(options: HermesAgentBridgeOptions) {
    this.#statePath = path.join(path.resolve(options.stateDirectory), SESSION_STATE_FILE);
    this.#resolveProvider = options.resolveProvider;
    this.#environment = options.environment ?? process.env;
    this.#fetch = options.fetchImpl ?? fetch;
    const configuredTimeout = Number(this.#environment.MC_HERMES_TURN_TIMEOUT_MS);
    const timeout = options.turnTimeoutMs ?? (Number.isFinite(configuredTimeout) && configuredTimeout > 0
      ? configuredTimeout
      : DEFAULT_TURN_TIMEOUT_MS);
    this.#turnTimeoutMs = Math.min(15 * 60_000, Math.max(5_000, Math.trunc(timeout)));
    this.#createSessionId = options.createSessionId ?? defaultSessionId;
    this.#now = options.now ?? (() => new Date());
  }

  /**
   * Forward one Minecraft chat message (or game-event batch) to Hermes. Turns are
   * serialized so the single pinned Hermes session never runs two turns at once.
   */
  trigger(
    message: ChatMessage,
    settings: ChatSettings["persona"] | ExternalAgentTurnSettings,
    context: ExternalAgentTriggerContext | (() => ExternalAgentTriggerContext | undefined) = {},
  ): Promise<HermesTurnResult> {
    const generation = this.#queueGeneration;
    this.#pendingTurns += 1;
    const execute = async (): Promise<HermesTurnResult> => {
      if (generation !== this.#queueGeneration) {
        throw new HermesAgentError("本条消息已被 Hermes 会话重置取消；请重新发送需要执行的内容。", "HERMES_TURN_FAILED");
      }
      this.#busy = true;
      try {
        // A factory lets callers create one-use smart decisions only once this
        // turn leaves the queue, so queue time never eats their lifetime.
        const turnContext = (typeof context === "function" ? context() : context) ?? {};
        const prompt = externalAgentPrompt(message, settings, turnContext, HERMES_PROMPT_PROFILE);
        const idempotencyKey = `mc-${turnContext.interactionId ?? `chat-${message.sequence}`}`.slice(0, 200);
        return await this.#runTurn(prompt, idempotencyKey, generation);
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

  /** Start a fresh Hermes session and drop queued turns (the `恢复 Hermes` command). */
  async resetSession(): Promise<HermesAgentBridgeStatus> {
    this.#queueGeneration += 1;
    await this.#saveSession({
      version: SESSION_STATE_VERSION,
      sessionId: this.#createSessionId(),
      createdAt: this.#now().toISOString(),
      turnCount: 0,
    });
    const status = await this.status();
    return {
      ...status,
      message: status.available
        ? `已为 Minecraft 新建 Hermes 会话 ${status.sessionId}；之后的消息会在新会话中处理。`
        : `已重置 Hermes 会话，但 ${status.message}`,
    };
  }

  async status(): Promise<HermesAgentBridgeStatus> {
    const session = await this.#readSession();
    const base = {
      sessionId: session?.sessionId ?? null,
      turnCount: session?.turnCount ?? 0,
      busy: this.#busy,
      queuedTurns: Math.max(0, this.#pendingTurns - (this.#busy ? 1 : 0)),
    };
    let connection: HermesConnection;
    try {
      connection = await this.#connection();
    } catch (caught) {
      return {
        ...base,
        configured: false,
        available: false,
        baseUrl: null,
        model: null,
        message: caught instanceof Error ? caught.message : String(caught),
      };
    }
    try {
      await this.#probe(connection);
      return {
        ...base,
        configured: true,
        available: true,
        baseUrl: connection.baseUrl,
        model: connection.model,
        message: connection.apiKey
          ? "Hermes API Server 在线"
          : "Hermes API Server 在线，但尚未填写 API_SERVER_KEY；Hermes 需要它才能续接固定会话",
      };
    } catch (caught) {
      return {
        ...base,
        configured: true,
        available: false,
        baseUrl: connection.baseUrl,
        model: connection.model,
        message: caught instanceof Error ? caught.message : String(caught),
      };
    }
  }

  /** Connection test used by the Dashboard: liveness plus an authenticated call. */
  async test(provider: RuntimeAiProvider): Promise<string> {
    const connection = this.#connectionFrom(provider);
    await this.#probe(connection);
    if (!connection.apiKey) {
      throw new HermesAgentError(
        "Hermes 在线，但未填写 API Key。请在 Hermes 的 .env 中设置 API_SERVER_KEY，并把同一个值填到这里。",
        "HERMES_API_KEY_MISSING",
      );
    }
    const response = await this.#request(connection, "GET", "/v1/models", undefined, STATUS_TIMEOUT_MS);
    if (!response.ok) throw this.#httpError(response.status, await response.text());
    return `Hermes API Server 可用：${connection.baseUrl}（模型 ${connection.model}）`;
  }

  async #runTurn(prompt: string, idempotencyKey: string, generation: number): Promise<HermesTurnResult> {
    const connection = await this.#connection();
    if (!connection.apiKey) {
      throw new HermesAgentError(
        "Hermes 未配置 API Key：固定会话续接需要 Hermes 的 API_SERVER_KEY。请在控制程序的 AI 服务里为 Hermes 填写它。",
        "HERMES_API_KEY_MISSING",
      );
    }
    let session = await this.#ensureSession();
    let rotated = false;
    for (;;) {
      const response = await this.#request(connection, "POST", "/v1/chat/completions", {
        model: connection.model,
        stream: false,
        messages: [{ role: "user", content: prompt }],
      }, this.#turnTimeoutMs, {
        "X-Hermes-Session-Id": session.sessionId,
        "Idempotency-Key": idempotencyKey,
      });
      const raw = await response.text();
      if (response.status === 409 && !rotated && /permission_denied|owned|surface/iu.test(raw)) {
        // The pinned id was claimed by another Hermes surface (CLI/TUI/ACP).
        // Never write into someone else's conversation: start our own once.
        rotated = true;
        if (generation !== this.#queueGeneration) {
          throw new HermesAgentError("本条消息已被 Hermes 会话重置取消；请重新发送需要执行的内容。", "HERMES_TURN_FAILED");
        }
        session = {
          version: SESSION_STATE_VERSION,
          sessionId: this.#createSessionId(),
          createdAt: this.#now().toISOString(),
          turnCount: 0,
        };
        await this.#saveSession(session);
        continue;
      }
      if (!response.ok) throw this.#httpError(response.status, raw);
      let output = "";
      try {
        const parsed = JSON.parse(raw) as { choices?: Array<{ message?: { content?: unknown } }> };
        const content = parsed.choices?.[0]?.message?.content;
        output = typeof content === "string" ? content : "";
      } catch {
        throw new HermesAgentError("Hermes 返回了无法解析的响应", "HERMES_TURN_FAILED");
      }
      // A reset that happened while this turn was in flight already persisted a
      // fresh session; never let the finished old turn write its id back.
      if (generation === this.#queueGeneration) {
        await this.#saveSession({ ...session, turnCount: session.turnCount + 1 });
      }
      return { sessionId: session.sessionId, output: redactSensitiveText(output) };
    }
  }

  async #probe(connection: HermesConnection): Promise<void> {
    const response = await this.#request(connection, "GET", "/health", undefined, STATUS_TIMEOUT_MS, {}, false);
    if (!response.ok) throw this.#httpError(response.status, await response.text());
  }

  async #request(
    connection: HermesConnection,
    method: "GET" | "POST",
    route: string,
    body: unknown,
    timeoutMs: number,
    headers: Record<string, string> = {},
    authenticated = true,
  ): Promise<Response> {
    try {
      return await this.#fetch(`${connection.baseUrl}${route}`, {
        method,
        headers: {
          Accept: "application/json",
          ...(body === undefined ? {} : { "Content-Type": "application/json" }),
          ...(authenticated && connection.apiKey ? { Authorization: `Bearer ${connection.apiKey}` } : {}),
          ...headers,
        },
        ...(body === undefined ? {} : { body: JSON.stringify(body) }),
        signal: AbortSignal.timeout(timeoutMs),
      });
    } catch (caught) {
      const name = caught instanceof Error ? caught.name : "";
      if (name === "TimeoutError" || name === "AbortError") {
        throw new HermesAgentError(
          `Hermes 在 ${Math.round(timeoutMs / 1_000)} 秒内没有完成本轮；已分配的游戏任务会继续运行。`,
          "HERMES_TIMEOUT",
        );
      }
      throw new HermesAgentError(
        `无法连接 Hermes API Server（${connection.baseUrl}）。请确认已用 hermes gateway 启动网关，并在 Hermes 的 .env 中设置 API_SERVER_ENABLED=true。`,
        "HERMES_UNREACHABLE",
      );
    }
  }

  #httpError(status: number, raw: string): HermesAgentError {
    const detail = redactSensitiveText(errorDetail(raw)).replace(/\s+/gu, " ").trim().slice(0, MAX_ERROR_DETAIL);
    if (status === 401) {
      return new HermesAgentError("Hermes 拒绝了 API Key：请确认这里填写的值与 Hermes 的 API_SERVER_KEY 一致。", "HERMES_AUTH_FAILED");
    }
    if (status === 403) {
      return new HermesAgentError(
        `Hermes 拒绝了请求${detail ? `：${detail}` : ""}。固定会话续接要求 Hermes 设置 API_SERVER_KEY。`,
        "HERMES_AUTH_FAILED",
      );
    }
    if (status === 409) {
      return new HermesAgentError(
        "Hermes 会话被其他入口占用；可在 T 聊天输入“恢复 Hermes”新建 Minecraft 专用会话。",
        "HERMES_SESSION_CONFLICT",
      );
    }
    if (status === 429 || status === 503) {
      return new HermesAgentError("Hermes 当前繁忙，请稍后再发送。", "HERMES_BUSY");
    }
    return new HermesAgentError(`Hermes 返回 HTTP ${status}${detail ? `：${detail}` : ""}`, "HERMES_TURN_FAILED");
  }

  async #connection(): Promise<HermesConnection> {
    const provider = await this.#resolveProvider();
    const envUrl = this.#environment.MC_HERMES_URL?.trim();
    if (!provider && !envUrl) {
      throw new HermesAgentError(
        "尚未配置 Hermes：请在控制程序的 AI 服务中新增 Hermes Agent（API Server 地址与 API_SERVER_KEY）。",
        "HERMES_NOT_CONFIGURED",
      );
    }
    return this.#connectionFrom(provider);
  }

  #connectionFrom(provider: RuntimeAiProvider | null): HermesConnection {
    const rawUrl = this.#environment.MC_HERMES_URL?.trim() || provider?.baseUrl || DEFAULT_HERMES_BASE_URL;
    let url: URL;
    try {
      url = assertNetworkTargetAllowed(rawUrl, this.#environment.MC_HERMES_ALLOW_HOSTS);
    } catch (caught) {
      if (caught instanceof ControlError) {
        throw new HermesAgentError(
          `Hermes 地址 ${redactSensitiveText(rawUrl)} 不在允许列表中；本机以外的 Hermes 需要在 MC_HERMES_ALLOW_HOSTS 中显式放行。`,
          "HERMES_NOT_CONFIGURED",
        );
      }
      throw caught;
    }
    return {
      baseUrl: normalizedBaseUrl(url.toString()),
      apiKey: this.#environment.MC_HERMES_API_KEY?.trim() || provider?.apiKey || null,
      model: provider?.model?.trim() || DEFAULT_HERMES_MODEL,
    };
  }

  async #ensureSession(): Promise<StoredHermesSession> {
    const existing = await this.#readSession();
    if (existing) return existing;
    const created: StoredHermesSession = {
      version: SESSION_STATE_VERSION,
      sessionId: this.#createSessionId(),
      createdAt: this.#now().toISOString(),
      turnCount: 0,
    };
    await this.#saveSession(created);
    return created;
  }

  async #readSession(): Promise<StoredHermesSession | null> {
    try {
      const parsed = JSON.parse(await readFile(this.#statePath, "utf8")) as Partial<StoredHermesSession>;
      if (
        parsed.version !== SESSION_STATE_VERSION
        || typeof parsed.sessionId !== "string"
        || !/^[A-Za-z0-9._-]{8,128}$/u.test(parsed.sessionId)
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

  async #saveSession(session: StoredHermesSession): Promise<void> {
    await mkdir(path.dirname(this.#statePath), { recursive: true });
    const temporary = `${this.#statePath}.${process.pid}.tmp`;
    await writeFile(temporary, `${JSON.stringify(session, null, 2)}\n`, { encoding: "utf8", mode: 0o600 });
    await rename(temporary, this.#statePath);
  }
}
