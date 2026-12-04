import type { CompanionProfile, SettingsDescriptor, SettingsField, SettingsPatch, WakeSettings, WakeSettingsDraft } from "@mc/protocol";

/**
 * What the mod's in-game settings screen (Alt + companion key) shows from the
 * control program. Deliberately small: the companion's identity is chosen by
 * the AI and only shown here; the one switch the player may flip in game is
 * whether chatting wakes the AI. Addresses and keys stay in the Dashboard.
 */
export interface BridgeSettingsDependencies {
  profile(): CompanionProfile;
  needsSetup(): boolean;
  resetProfile(): void;
  wake(): WakeSettings;
  updateWake(input: WakeSettingsDraft): Promise<WakeSettings>;
}

const WAKE_KEY = "wake.enabled";
const RESET_KEY = "profile.askAgain";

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
        : "还没填唤醒地址：请先在控制面板“连接 AI”里填写。自己会循环等待消息的 AI（例如 Claude Code、Codex）不需要这个。",
      defaultValue: false,
      ...(wake.url ? {} : { readOnly: true, readOnlyReason: "先在控制面板填写唤醒地址" }),
    }),
  ];
  return {
    source: "control",
    editable: true,
    note: "AI 用通用 MCP 连接控制程序；连接方式和密钥只在控制面板里设置。",
    sections: [
      { id: "profile", title: "伙伴", description: "这些由 AI 自己设定。", fields: profileFields },
      { id: "wake", title: "AI 唤醒", description: "游戏里说话时是否主动叫醒 AI。", fields: wakeFields },
    ],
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
    } else {
      errors[key] = key.startsWith("profile.") ? "这一项由 AI 设定" : "未知设置项";
    }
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
