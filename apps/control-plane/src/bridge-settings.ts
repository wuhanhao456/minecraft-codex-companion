import {
  chatControlSettingsDraftSchema,
  type ChatControlSettings,
  type ChatControlSettingsDraft,
  type ChatLinkStatus,
  type CompanionProfile,
  type SettingsDescriptor,
  type SettingsField,
  type SettingsPatch,
  type SettingsSection,
  type WakeSettings,
  type WakeSettingsDraft,
} from "@mc/protocol";

/**
 * What the mod's in-game settings screen (Alt + companion key) shows from the
 * control program. Deliberately small: the companion's identity is chosen by
 * the AI and only shown here; the player can flip chat wake, chat trigger mode,
 * and local chat command behavior. Addresses and keys stay in the Dashboard.
 */
export interface BridgeSettingsDependencies {
  profile(): CompanionProfile;
  needsSetup(): boolean;
  resetProfile(): void;
  wake(): WakeSettings;
  updateWake(input: WakeSettingsDraft): Promise<WakeSettings>;
  chat?: () => ChatControlSettings;
  updateChat?: (input: ChatControlSettingsDraft) => ChatControlSettings;
  chatChannel?: () => ChatLinkStatus;
}

const WAKE_KEY = "wake.enabled";
const RESET_KEY = "profile.askAgain";
const CHAT_CHANNEL_STATUS_KEY = "chat.channelStatus";
const CHAT_TRIGGER_MODE_KEY = "chat.triggerMode";
const CHAT_NEARBY_RADIUS_KEY = "chat.nearbyRadius";
const CHAT_LOCAL_COMMANDS_KEY = "chat.localCommands";

const TRIGGER_MODE_OPTIONS = [
  { value: "all", label: "全部主人聊天" },
  { value: "mention", label: "仅 @提及 或叫名字" },
  { value: "prefix", label: "仅名字前缀" },
  { value: "nearby", label: "附近或 @提及" },
];

const LOCAL_COMMANDS_OPTIONS = [
  { value: "always", label: "始终启用（秒响应+确认）" },
  { value: "offline-only", label: "仅 AI 未连接时" },
  { value: "off", label: "关闭" },
];

function channelSummary(status: ChatLinkStatus): string {
  switch (status.mode) {
    case "ai-both":
      return "已接通 AI（唤醒 + 事件轮询）";
    case "ai-wake":
      return "已接通 AI（聊天唤醒）";
    case "ai-polling":
      return "已接通 AI（mc_wait_events 轮询）";
    case "local-only":
      return "AI 未接通 · 仅本地基础指令可用";
    case "disconnected":
      return "聊天链路未接上（本地指令已关闭）";
  }
}

export function describeBridgeSettings(dependencies: BridgeSettingsDependencies): SettingsDescriptor {
  const profile = dependencies.profile();
  const wake = dependencies.wake();
  const profileFields: SettingsField[] = [
    field("profile.name", "名字", "string", dependencies.needsSetup() ? "（等 AI 来取名）" : profile.name, {
      readOnly: true,
      readOnlyReason: "名字由 AI 自己决定；想换就直接在聊天里让它改。",
    }),
    field("profile.persona", "人设", "text", profile.persona || "（AI 还没写）", { readOnly: true, readOnlyReason: "由 AI 设定" }),
    field("profile.model", "外观模型", "string", profile.model || "默认", { readOnly: true, readOnlyReason: "由 AI 从 models 文件夹里选" }),
    field(RESET_KEY, "让 AI 重新设定", "bool", false, {
      description: "打开并保存后，AI 下次行动时会重新给自己取名、写人设、选外观。",
      defaultValue: false,
    }),
  ];
  const wakeFields: SettingsField[] = [
    field(WAKE_KEY, "聊天时唤醒 AI", "bool", wake.enabled, {
      description: wake.url
        ? "开启后，你在游戏里说话会立刻叫醒 AI 来回应。地址和密钥在控制面板里填。"
        : "还没填唤醒地址：请先在控制面板“连接 AI”里填写。会自己循环等待游戏消息（mc_wait_events）的 AI 不需要这个。",
      defaultValue: false,
      ...(wake.url ? {} : { readOnly: true, readOnlyReason: "先在控制面板填写唤醒地址" }),
    }),
  ];
  const sections: SettingsSection[] = [
    { id: "profile", title: "伙伴", description: "这些由 AI 自己设定。", fields: profileFields },
    { id: "wake", title: "AI 唤醒", description: "游戏里说话时是否主动叫醒 AI。", fields: wakeFields },
  ];

  if (dependencies.chat) {
    const chat = dependencies.chat();
    const channel = dependencies.chatChannel?.();
    const chatFields: SettingsField[] = [];
    if (channel) {
      chatFields.push(field(CHAT_CHANNEL_STATUS_KEY, "聊天链路状态", "string", channelSummary(channel), {
        description: channel.warning ?? "游戏内聊天可正常送达 AI 或本地指令通道。",
        readOnly: true,
        readOnlyReason: "自动检测唤醒设置与 mc_wait_events 轮询",
      }));
    }
    chatFields.push(
      field(CHAT_TRIGGER_MODE_KEY, "聊天触发方式", "enum", chat.triggerMode, {
        description: "公共服建议选“仅 @提及 或叫名字”或“附近或 @提及”避免误触。",
        defaultValue: "all",
        options: TRIGGER_MODE_OPTIONS,
      }),
      field(CHAT_NEARBY_RADIUS_KEY, "邻近触发距离（格）", "int", chat.nearbyRadius, {
        description: "触发方式为“附近或 @提及”时，距离伙伴多少格内直接响应。",
        defaultValue: 16,
        min: 2,
        max: 128,
      }),
      field(CHAT_LOCAL_COMMANDS_KEY, "本地聊天指令", "enum", chat.localCommands, {
        description: "直接通过聊天派发挖矿/砍树/炼铁、改派任务或切换跟随/等待姿态。",
        defaultValue: "always",
        options: LOCAL_COMMANDS_OPTIONS,
      }),
    );
    sections.push({
      id: "chat",
      title: "游戏内聊天指令",
      description: "控制游戏里聊天如何触发任务、姿态切换与 AI 唤醒。",
      fields: chatFields,
    });
  }

  return {
    source: "control",
    editable: true,
    note: "AI 用通用 MCP 连接控制程序；连接方式和密钥只在控制面板里设置。",
    sections,
  };
}

export interface ApplyBridgeSettingsResult {
  descriptor: SettingsDescriptor;
  errors: Record<string, string>;
}

export async function applyBridgeSettings(
  dependencies: BridgeSettingsDependencies,
  patch: SettingsPatch,
): Promise<ApplyBridgeSettingsResult> {
  const errors: Record<string, string> = {};
  const chatDraft: ChatControlSettingsDraft = {};
  let hasChatDraft = false;

  for (const [key, value] of Object.entries(patch)) {
    if (key === WAKE_KEY) {
      if (typeof value !== "boolean") errors[key] = "需要开或关";
      else {
        try {
          await dependencies.updateWake({ enabled: value });
        } catch (caught) {
          errors[key] = (caught instanceof Error ? caught.message : String(caught)).slice(0, 200);
        }
      }
    } else if (key === RESET_KEY) {
      if (value === true) dependencies.resetProfile();
    } else if (key === CHAT_TRIGGER_MODE_KEY) {
      if (!dependencies.updateChat) {
        errors[key] = "当前不支持修改聊天触发方式";
      } else {
        const parsed = chatControlSettingsDraftSchema.shape.triggerMode.safeParse(value);
        if (!parsed.success || parsed.data === undefined) errors[key] = "无效的触发方式";
        else {
          chatDraft.triggerMode = parsed.data;
          hasChatDraft = true;
        }
      }
    } else if (key === CHAT_NEARBY_RADIUS_KEY) {
      if (!dependencies.updateChat) {
        errors[key] = "当前不支持修改邻近距离";
      } else {
        const parsed = chatControlSettingsDraftSchema.shape.nearbyRadius.safeParse(value);
        if (!parsed.success || parsed.data === undefined) errors[key] = "距离必须是 2 到 128 的整数";
        else {
          chatDraft.nearbyRadius = parsed.data;
          hasChatDraft = true;
        }
      }
    } else if (key === CHAT_LOCAL_COMMANDS_KEY) {
      if (!dependencies.updateChat) {
        errors[key] = "当前不支持修改本地指令模式";
      } else {
        const parsed = chatControlSettingsDraftSchema.shape.localCommands.safeParse(value);
        if (!parsed.success || parsed.data === undefined) errors[key] = "无效的本地指令模式";
        else {
          chatDraft.localCommands = parsed.data;
          hasChatDraft = true;
        }
      }
    } else {
      errors[key] = key.startsWith("profile.")
        ? "这一项由 AI 设定"
        : key === CHAT_CHANNEL_STATUS_KEY
          ? "状态项只读"
          : "未知设置项";
    }
  }

  if (hasChatDraft && dependencies.updateChat) {
    dependencies.updateChat(chatDraft);
  }

  return { descriptor: describeBridgeSettings(dependencies), errors };
}

function field(
  key: string,
  label: string,
  type: SettingsField["type"],
  value: unknown,
  extra: Partial<Omit<SettingsField, "key" | "label" | "type" | "value">> = {},
): SettingsField {
  return { key, label, type, value, description: extra.description ?? "", ...extra };
}
