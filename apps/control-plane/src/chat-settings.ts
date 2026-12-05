import { mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import path from "node:path";
import {
  chatControlSettingsDraftSchema,
  chatControlSettingsSchema,
  type ChatControlSettings,
  type ChatControlSettingsDraft,
  type ChatLinkMode,
  type ChatLinkStatus,
} from "@mc/protocol";
import { z } from "zod";

const FILE_NAME = "chat-control.json";

const storedSchema = z.object({
  version: z.literal(1),
  settings: chatControlSettingsSchema,
});
type StoredChatControl = z.infer<typeof storedSchema>;

function defaultSettings(): ChatControlSettings {
  return {
    triggerMode: "all",
    nearbyRadius: 16,
    localCommands: "always",
    updatedAt: null,
  };
}

/**
 * Persists player preferences for how in-game chat triggers companion tasks
 * and AI turns. Kept separate from legacy chat-settings.json so upgrades never
 * fail on or clobber old files.
 */
export class ChatControlSettingsStore {
  readonly #statePath: string | null;
  #settings: ChatControlSettings;

  constructor(stateDirectory?: string) {
    this.#statePath = stateDirectory ? path.join(stateDirectory, FILE_NAME) : null;
    this.#settings = this.#load() ?? defaultSettings();
  }

  settings(): ChatControlSettings {
    return { ...this.#settings };
  }

  update(input: ChatControlSettingsDraft): ChatControlSettings {
    const draft = chatControlSettingsDraftSchema.parse(input);
    this.#settings = {
      ...this.#settings,
      ...(draft.triggerMode === undefined ? {} : { triggerMode: draft.triggerMode }),
      ...(draft.nearbyRadius === undefined ? {} : { nearbyRadius: draft.nearbyRadius }),
      ...(draft.localCommands === undefined ? {} : { localCommands: draft.localCommands }),
      updatedAt: new Date().toISOString(),
    };
    this.#save();
    return this.settings();
  }

  #load(): ChatControlSettings | null {
    if (!this.#statePath) return null;
    try {
      const parsed = storedSchema.parse(JSON.parse(readFileSync(this.#statePath, "utf8")));
      return parsed.settings;
    } catch {
      return null;
    }
  }

  #save(): void {
    if (!this.#statePath) return;
    try {
      mkdirSync(path.dirname(this.#statePath), { recursive: true });
      const temporary = `${this.#statePath}.${process.pid}.tmp`;
      const payload: StoredChatControl = { version: 1, settings: this.#settings };
      writeFileSync(temporary, `${JSON.stringify(payload, null, 2)}\n`, { encoding: "utf8", mode: 0o600 });
      renameSync(temporary, this.#statePath);
    } catch {
      // Keep running with in-memory settings.
    }
  }
}

export interface ChatLinkStatusInput {
  wakeConfigured: boolean;
  polling: boolean;
  activeWaiters: number;
  lastPollAt: string | null;
  settings: ChatControlSettings;
}

export function computeChatLinkStatus(input: ChatLinkStatusInput): ChatLinkStatus {
  const aiConnected = input.wakeConfigured || input.polling;
  let mode: ChatLinkMode;
  if (input.wakeConfigured && input.polling) mode = "ai-both";
  else if (input.wakeConfigured) mode = "ai-wake";
  else if (input.polling) mode = "ai-polling";
  else mode = input.settings.localCommands === "off" ? "disconnected" : "local-only";

  let warning: string | null = null;
  if (!aiConnected) {
    warning = mode === "local-only"
      ? "聊天链路未接上 AI（未开启「聊天时叫醒 AI」，也没有 AI 在轮询 mc_wait_events）：当前仅本地基础指令可用（挖矿/砍树/炼铁/跟我来/停下/回家等）。若要自由对话或复杂任务，请开启聊天唤醒或让 AI 循环调用 mc_wait_events。"
      : "聊天链路未接上 AI（未开启「聊天时叫醒 AI」，也没有 AI 在轮询 mc_wait_events），且本地聊天指令已关闭：游戏内说话不会得到任何回复或任务响应。";
  }

  return {
    mode,
    aiConnected,
    wakeConfigured: input.wakeConfigured,
    eventPolling: input.polling,
    activeEventWaiters: Math.max(0, Math.trunc(input.activeWaiters)),
    lastEventPollAt: input.lastPollAt,
    localCommands: input.settings.localCommands,
    triggerMode: input.settings.triggerMode,
    warning,
  };
}
