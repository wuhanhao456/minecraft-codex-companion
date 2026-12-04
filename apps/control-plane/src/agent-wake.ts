import { randomBytes } from "node:crypto";
import { mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import path from "node:path";
import { wakeSettingsDraftSchema, type WakeSettings, type WakeSettingsDraft } from "@mc/protocol";
import { z } from "zod";
import { ControlError } from "./errors.js";
import type { SecretProtector } from "./secret-protector.js";
import { redactSensitiveText } from "./security.js";

/**
 * "Wake the agent" for players who chat in game.
 *
 * Every agent plays through the same MCP server. An agent that runs its own
 * loop simply calls mc_wait_events. Agents that only act when spoken to (a
 * Hermes gateway, any OpenAI-compatible agent server, or a plain LLM) get one
 * POST to an OpenAI-compatible /v1/chat/completions URL per player message.
 * That is the only per-agent setting: URL, optional key, model name.
 */

const FILE_NAME = "agent-wake.json";
const DEFAULT_MODEL = "default";
const TURN_TIMEOUT_MS = 600_000;
const MAX_QUEUED_TURNS = 16;

const storedSchema = z.object({
  version: z.literal(1),
  enabled: z.boolean(),
  url: z.string().max(512),
  model: z.string().max(128),
  encryptedApiKey: z.string().nullable(),
  sessionId: z.string().max(128),
  updatedAt: z.string().datetime().nullable(),
});
type StoredWake = z.infer<typeof storedSchema>;

/** Accepts http://host:8642, http://host:8642/v1 or the full chat completions URL. */
export function chatCompletionsUrl(raw: string): string {
  const trimmed = raw.trim().replace(/\/+$/u, "");
  if (/\/chat\/completions$/iu.test(trimmed)) return trimmed;
  if (/\/v1$/iu.test(trimmed)) return `${trimmed}/chat/completions`;
  return `${trimmed}/v1/chat/completions`;
}

function validatedUrl(raw: string): string {
  if (!raw.trim()) return "";
  let url: URL;
  try {
    url = new URL(raw.trim());
  } catch {
    throw new ControlError({ code: "WAKE_URL_INVALID", message: "唤醒地址不是有效的 URL", statusCode: 400 });
  }
  if (url.protocol !== "http:" && url.protocol !== "https:") {
    throw new ControlError({ code: "WAKE_URL_INVALID", message: "唤醒地址必须是 http 或 https", statusCode: 400 });
  }
  if (url.username || url.password || url.search || url.hash) {
    throw new ControlError({
      code: "WAKE_URL_INVALID",
      message: "唤醒地址不能包含账号、密钥、查询参数或 #；密钥请填在密钥栏",
      statusCode: 400,
    });
  }
  return raw.trim().replace(/\/+$/u, "");
}

function newSessionId(): string {
  return `wayfellow-${randomBytes(12).toString("hex")}`;
}

export interface WakeTurn {
  /** What happened, in one line, e.g. `wu: 帮我砍点树`. */
  summary: string;
  /** Extra lines the agent should know (current task, profile setup hint...). */
  context: string[];
}

export interface AgentWakeOptions {
  stateDirectory?: string;
  protector?: SecretProtector;
  fetchImpl?: typeof fetch;
  /** Speaks a fallback reply when the agent answered in text instead of calling mc_say. */
  speak: (message: string) => Promise<void>;
  /** Counts mc_say calls so a text answer is only spoken when the agent stayed silent in game. */
  agentSpeechCount: () => number;
  onWarning?: (message: string) => void;
  turnTimeoutMs?: number;
}

export class AgentWake {
  readonly #statePath: string | null;
  readonly #protector: SecretProtector | undefined;
  readonly #fetch: typeof fetch;
  readonly #options: AgentWakeOptions;
  #state: StoredWake;
  #queue: WakeTurn[] = [];
  #running = false;
  #lastResult: { at: string; ok: boolean; message: string } | null = null;

  constructor(options: AgentWakeOptions) {
    this.#options = options;
    this.#statePath = options.stateDirectory ? path.join(options.stateDirectory, FILE_NAME) : null;
    this.#protector = options.protector;
    this.#fetch = options.fetchImpl ?? fetch;
    this.#state = this.#load() ?? {
      version: 1,
      enabled: false,
      url: "",
      model: DEFAULT_MODEL,
      encryptedApiKey: null,
      sessionId: newSessionId(),
      updatedAt: null,
    };
  }

  /**
   * Imports the Hermes provider of older versions once, so an existing
   * Hermes setup keeps answering in-game chat after the update.
   */
  async migrateLegacyHermes(stateDirectory: string): Promise<boolean> {
    if (this.#statePath && this.#state.updatedAt !== null) return false;
    try {
      const providers = JSON.parse(readFileSync(path.join(stateDirectory, "ai-providers.json"), "utf8")) as {
        providers?: Array<{ kind?: string; baseUrl?: string | null; model?: string | null; encryptedApiKey?: string | null }>;
      };
      const hermes = providers.providers?.find((provider) => provider.kind === "hermes-agent");
      if (!hermes) return false;
      let chatTarget = "";
      let freeChat = false;
      try {
        const chat = JSON.parse(readFileSync(path.join(stateDirectory, "chat-settings.json"), "utf8")) as {
          profiles?: Array<{ target?: string; freeChatEnabled?: boolean }>;
        };
        const active = chat.profiles?.find((profile) => profile.target === "hermes-agent");
        chatTarget = active?.target ?? "";
        freeChat = active?.freeChatEnabled === true;
      } catch {
        // No chat settings: keep the import disabled until the player turns it on.
      }
      // Keys the old Windows build sealed with DPAPI cannot be read any more;
      // keep only a key this version can decrypt, and ask for it again otherwise.
      let encryptedApiKey = hermes.encryptedApiKey ?? null;
      if (encryptedApiKey !== null) {
        const readable = this.#protector
          ? await this.#protector.unprotect(encryptedApiKey).then(() => true, () => false)
          : false;
        if (!readable) {
          encryptedApiKey = null;
          this.#options.onWarning?.("旧版保存的 Hermes 密钥无法读取，请在控制面板「聊天时叫醒 AI」里重新填写密钥");
        }
      }
      this.#state = {
        version: 1,
        enabled: freeChat && chatTarget === "hermes-agent",
        url: hermes.baseUrl?.trim() || "http://127.0.0.1:8642",
        model: hermes.model?.trim() || "hermes-agent",
        encryptedApiKey,
        sessionId: newSessionId(),
        updatedAt: new Date().toISOString(),
      };
      this.#save();
      return true;
    } catch {
      return false;
    }
  }

  settings(): WakeSettings {
    return {
      enabled: this.#state.enabled,
      url: this.#state.url,
      model: this.#state.model,
      hasApiKey: this.#state.encryptedApiKey !== null,
      updatedAt: this.#state.updatedAt,
    };
  }

  status(): { configured: boolean; busy: boolean; queued: number; last: AgentWake["lastResult"] } {
    return {
      configured: this.#state.enabled && this.#state.url.length > 0,
      busy: this.#running,
      queued: this.#queue.length,
      last: this.#lastResult,
    };
  }

  get lastResult(): { at: string; ok: boolean; message: string } | null {
    return this.#lastResult;
  }

  async update(input: WakeSettingsDraft): Promise<WakeSettings> {
    const draft = wakeSettingsDraftSchema.parse(input);
    const next: StoredWake = { ...this.#state, updatedAt: new Date().toISOString() };
    if (draft.url !== undefined) {
      const url = validatedUrl(draft.url);
      if (url !== next.url) next.sessionId = newSessionId();
      next.url = url;
    }
    if (draft.model !== undefined) next.model = draft.model || DEFAULT_MODEL;
    if (draft.enabled !== undefined) next.enabled = draft.enabled;
    if (draft.apiKey !== undefined) {
      if (!draft.apiKey.trim()) next.encryptedApiKey = null;
      else if (!this.#protector) throw new ControlError({ code: "SECRET_STORAGE_UNAVAILABLE", message: "无法安全保存密钥", statusCode: 500 });
      else next.encryptedApiKey = await this.#protector.protect(draft.apiKey.trim());
    }
    if (next.enabled && !next.url) {
      throw new ControlError({ code: "WAKE_URL_REQUIRED", message: "开启聊天唤醒前请先填写地址", statusCode: 400 });
    }
    this.#state = next;
    this.#save();
    return this.settings();
  }

  /** Starts a fresh conversation on the agent side (new session id). */
  resetSession(): void {
    this.#state = { ...this.#state, sessionId: newSessionId() };
    this.#save();
  }

  /** Queues one wake-up. Returns false when waking is off. */
  trigger(turn: WakeTurn): boolean {
    if (!this.#state.enabled || !this.#state.url) return false;
    if (this.#queue.length >= MAX_QUEUED_TURNS) this.#queue.shift();
    this.#queue.push(turn);
    void this.#drain();
    return true;
  }

  /** Sends one test turn and returns the agent's text answer. */
  async test(): Promise<string> {
    if (!this.#state.url) throw new ControlError({ code: "WAKE_URL_REQUIRED", message: "请先填写唤醒地址", statusCode: 400 });
    return this.#send({ summary: "连接测试：请只回复“收到”，不要调用游戏工具。", context: [] }, true);
  }

  async #drain(): Promise<void> {
    if (this.#running) return;
    this.#running = true;
    try {
      while (this.#queue.length > 0) {
        // Messages that arrived while the agent was busy go out as one turn.
        const turns = this.#queue.splice(0, this.#queue.length);
        const merged: WakeTurn = {
          summary: turns.map((turn) => turn.summary).join("\n"),
          context: turns.at(-1)?.context ?? [],
        };
        const spokenBefore = this.#options.agentSpeechCount();
        try {
          const answer = await this.#send(merged, false);
          this.#lastResult = { at: new Date().toISOString(), ok: true, message: "已唤醒 AI" };
          const text = answer.trim();
          if (text && this.#options.agentSpeechCount() === spokenBefore) {
            await this.#options.speak(text.replace(/\s+/gu, " ").slice(0, 240)).catch(() => undefined);
          }
        } catch (caught) {
          const message = redactSensitiveText(caught instanceof Error ? caught.message : String(caught));
          this.#lastResult = { at: new Date().toISOString(), ok: false, message };
          this.#options.onWarning?.(`唤醒 AI 失败：${message}`);
        }
      }
    } finally {
      this.#running = false;
    }
  }

  async #send(turn: WakeTurn, test: boolean): Promise<string> {
    const apiKey = this.#state.encryptedApiKey && this.#protector
      ? await this.#protector.unprotect(this.#state.encryptedApiKey)
      : null;
    const prompt = test ? turn.summary : wakePrompt(turn);
    let response: Response;
    try {
      response = await this.#fetch(chatCompletionsUrl(this.#state.url), {
        method: "POST",
        headers: {
          Accept: "application/json",
          "Content-Type": "application/json",
          ...(apiKey ? { Authorization: `Bearer ${apiKey}` } : {}),
          // Agent gateways that keep conversations (Hermes and others) read
          // one of these to continue the same session across turns.
          "X-Session-Id": this.#state.sessionId,
          "X-Hermes-Session-Id": this.#state.sessionId,
        },
        body: JSON.stringify({
          model: this.#state.model || DEFAULT_MODEL,
          stream: false,
          user: this.#state.sessionId,
          messages: [{ role: "user", content: prompt }],
        }),
        signal: AbortSignal.timeout(this.#options.turnTimeoutMs ?? TURN_TIMEOUT_MS),
      });
    } catch (caught) {
      const name = caught instanceof Error ? caught.name : "";
      if (name === "TimeoutError" || name === "AbortError") throw new Error("AI 在规定时间内没有回应（游戏任务会继续运行）");
      throw new Error(`连不上 ${this.#state.url}，请确认 AI 服务已启动`);
    }
    const raw = await response.text();
    if (response.status === 401 || response.status === 403) throw new Error("AI 服务拒绝了密钥，请检查密钥");
    if (!response.ok) throw new Error(`AI 服务返回 HTTP ${response.status}：${raw.slice(0, 200)}`);
    try {
      const parsed = JSON.parse(raw) as { choices?: Array<{ message?: { content?: unknown } }> };
      const content = parsed.choices?.[0]?.message?.content;
      return typeof content === "string" ? redactSensitiveText(content) : "";
    } catch {
      throw new Error("AI 服务返回了无法解析的内容（需要 OpenAI 兼容的 chat completions 接口）");
    }
  }

  #load(): StoredWake | null {
    if (!this.#statePath) return null;
    try {
      return storedSchema.parse(JSON.parse(readFileSync(this.#statePath, "utf8")));
    } catch {
      return null;
    }
  }

  #save(): void {
    if (!this.#statePath) return;
    try {
      mkdirSync(path.dirname(this.#statePath), { recursive: true });
      const temporary = `${this.#statePath}.${process.pid}.tmp`;
      writeFileSync(temporary, `${JSON.stringify(this.#state, null, 2)}\n`, { encoding: "utf8", mode: 0o600 });
      renameSync(temporary, this.#statePath);
    } catch {
      // Keep running with the in-memory settings.
    }
  }
}

export function wakePrompt(turn: WakeTurn): string {
  return [
    "[Minecraft / wu's Wayfellow] 你是游戏里的 AI 伙伴，通过名为 wayfellow 的 MCP 工具在游戏里行动。",
    "刚刚发生：",
    turn.summary,
    ...(turn.context.length ? ["", ...turn.context] : []),
    "",
    "玩家在游戏里的对话是直接控制通道：",
    "- 派发任务（挖矿、砍树、合成、熔炼、去某坐标等）：用 mc_do 下达，并用 mc_say 简短确认已开工；",
    "- 修改或打断当前任务（“先回来”“停下”“改去……”）：用 mc_cancel_task / mc_stop 取消旧任务再 mc_do，或用 priority=75 插队；",
    "- 切换跟随/等待/召回/护卫姿态：用 mc_control 或 mc_do (follow / guard)。",
    "请先用 mc_status / mc_observe 了解情况，用 mc_say 在游戏里回复玩家（简短口语化，不确定时先问）。这条消息本身的文字回答玩家看不到，除非你没有调用 mc_say。",
  ].join("\n");
}
