import {
  autonomySettingsDraftSchema,
  chatSettingsDraftSchema,
  DEFAULT_AUTONOMY_OBJECTIVE,
  DEFAULT_CHAT_ACTION_MODE,
  DEFAULT_CHAT_TOKEN_BUDGET,
  MAX_CHAT_TOKEN_BUDGET,
  MIN_CHAT_TOKEN_BUDGET,
  type AiProviderProfile,
  type AutonomySettings,
  type AutonomySettingsDraft,
  type ChatSettings,
  type ChatSettingsDraft,
  type SettingsDescriptor,
  type SettingsField,
  type SettingsPatch,
} from "@mc/protocol";

/**
 * Control-program settings shown in the mod's in-game settings screen. The
 * control program describes its own fields, so the mod renders whatever is
 * listed here without knowing the schema. API keys and URLs never leave the
 * Dashboard: only choices, names and texts the player already sees there.
 */
export interface BridgeSettingsDependencies {
  getChatSettings(companionId?: string): Promise<ChatSettings>;
  updateChatSettings(input: ChatSettingsDraft): Promise<ChatSettings>;
  getAutonomySettings(): Promise<AutonomySettings>;
  updateAutonomySettings(input: AutonomySettingsDraft): Promise<AutonomySettings>;
  providers?: {
    list(): Promise<AiProviderProfile[]>;
    activate(id: string): Promise<unknown>;
  };
}

const TARGET_OPTIONS = [
  { value: "active-provider", label: "当前 AI 服务" },
  { value: "multi-agent", label: "多代理协作" },
  { value: "antigravity-mcp", label: "反重力 MCP" },
  { value: "hermes-agent", label: "Hermes Agent" },
  { value: "dsh-agent", label: "DeepSeek harness (DSH)" },
];

const ACTION_MODE_OPTIONS = [
  { value: "stable", label: "稳定：本地解析指令" },
  { value: "smart", label: "智能：AI 理解并规划" },
];

const PERSONA_MODE_OPTIONS = [
  { value: "inherit", label: "沿用 AI 自己的人格" },
  { value: "custom", label: "使用下面的自定义人格" },
];

const CHAT_KEYS = new Set([
  "chat.freeChatEnabled", "chat.playerName", "chat.target", "chat.actionMode", "chat.tokenBudget",
  "persona.mode", "persona.displayName", "persona.personality", "persona.speakingStyle", "persona.memoryNotes",
]);
const AUTONOMY_KEYS = new Set(["autonomy.enabled", "autonomy.objective", "autonomy.idleSeconds", "autonomy.wakeOnFailure"]);
const PROVIDER_KEY = "ai.activeProvider";

export async function describeBridgeSettings(
  dependencies: BridgeSettingsDependencies,
  companionId: string,
): Promise<SettingsDescriptor> {
  const [chat, autonomy, providers] = await Promise.all([
    dependencies.getChatSettings(companionId),
    dependencies.getAutonomySettings(),
    dependencies.providers?.list().catch(() => [] as AiProviderProfile[]) ?? Promise.resolve([] as AiProviderProfile[]),
  ]);
  const executable = providers.filter((provider) => provider.executable);
  const active = executable.find((provider) => provider.active);
  const aiFields: SettingsField[] = [
    field("chat.freeChatEnabled", "自由聊天", "bool", chat.freeChatEnabled, {
      description: "开启后，下面这名玩家在游戏里说的话会转给 AI 回答；关闭后只响应本地识别的固定指令。",
      defaultValue: false,
    }),
    field("chat.playerName", "转发谁的聊天", "string", chat.playerName, {
      description: "只有这个玩家名的聊天会交给 AI，通常就是你自己的游戏名。",
      maxLength: 64,
    }),
    field("chat.target", "由谁回答", "enum", chat.target, {
      description: "当前 AI 服务 = 控制程序里选中的 Codex/Claude/API；Hermes、DSH 和反重力是外部智能体，需要先在控制面板配置好。",
      options: TARGET_OPTIONS,
      defaultValue: "active-provider",
    }),
    ...(executable.length > 0 ? [field(PROVIDER_KEY, "当前 AI 服务", "enum", active?.id ?? executable[0]!.id, {
      description: "“由谁回答”选当前 AI 服务或多代理协作时使用。新增服务、填写 API Key 请在控制面板里操作。",
      options: executable.slice(0, 64).map((provider) => ({ value: provider.id, label: provider.name.slice(0, 80) })),
    })] : []),
    field("chat.actionMode", "动作模式", "enum", chat.actionMode, {
      description: "稳定模式只执行本地能识别的指令，其余交给 AI 闲聊；智能模式由 AI 理解请求并规划任务（更灵活，消耗更多 token）。",
      options: ACTION_MODE_OPTIONS,
      defaultValue: DEFAULT_CHAT_ACTION_MODE,
    }),
    field("chat.tokenBudget", "每轮输出预算", "int", chat.tokenBudget, {
      description: "AI 每次回复和决策可用的输出 token 上限（软限制）。",
      min: MIN_CHAT_TOKEN_BUDGET,
      max: MAX_CHAT_TOKEN_BUDGET,
      defaultValue: DEFAULT_CHAT_TOKEN_BUDGET,
    }),
  ];
  const personaFields: SettingsField[] = [
    field("persona.mode", "人格来源", "enum", chat.persona.mode, {
      description: "沿用 = 不覆盖外部 AI 已设定的人格；自定义 = 用下面几项作为伙伴在 Minecraft 里的人格。",
      options: PERSONA_MODE_OPTIONS,
      defaultValue: "inherit",
    }),
    field("persona.displayName", "人格称呼", "string", chat.persona.displayName, { maxLength: 64, defaultValue: "" }),
    field("persona.personality", "性格", "text", chat.persona.personality, { maxLength: 1_200, defaultValue: "" }),
    field("persona.speakingStyle", "说话风格", "text", chat.persona.speakingStyle, { maxLength: 600, defaultValue: "" }),
    field("persona.memoryNotes", "记忆备注", "text", chat.persona.memoryNotes, {
      description: "希望伙伴一直记得的事，例如你的习惯和称呼。",
      maxLength: 2_000,
      defaultValue: "",
    }),
  ];
  const autonomyFields: SettingsField[] = [
    field("autonomy.enabled", "空闲时自己玩", "bool", autonomy.enabled, {
      description: "伙伴空闲一段时间后，AI 会朝下面的长期目标自己安排下一步。需要开启自由聊天。",
      defaultValue: false,
    }),
    field("autonomy.objective", "长期目标", "text", autonomy.objective, { maxLength: 500, defaultValue: DEFAULT_AUTONOMY_OBJECTIVE }),
    field("autonomy.idleSeconds", "空闲多久后行动（秒）", "int", autonomy.idleSeconds, { min: 20, max: 3_600, defaultValue: 90 }),
    field("autonomy.wakeOnFailure", "任务失败后重新规划", "bool", autonomy.wakeOnFailure, {
      description: "任务失败时唤醒一次 AI，让它修正原因或换一种做法。",
      defaultValue: true,
    }),
  ];
  return {
    source: "control",
    editable: true,
    note: "AI 服务的 API Key、外部智能体地址等敏感项只能在控制面板里修改。",
    sections: [
      { id: "ai", title: "AI 与聊天", description: "谁来回答游戏里的聊天、怎样理解你的指令。", fields: aiFields },
      { id: "persona", title: "人格", description: "伙伴在 Minecraft 里说话的方式。", fields: personaFields },
      { id: "autonomy", title: "自主模式", description: "没人下指令时伙伴是否自己玩，以及失败后的处理。", fields: autonomyFields },
    ],
  };
}

export interface ApplyBridgeSettingsResult {
  descriptor: SettingsDescriptor;
  errors: Record<string, string>;
}

/**
 * Applies the changed values from the in-game screen. Each group is validated
 * with the same schema the Dashboard uses; a group that fails is left as it
 * was and its keys get an error message, while other groups still save.
 */
export async function applyBridgeSettings(
  dependencies: BridgeSettingsDependencies,
  companionId: string,
  patch: SettingsPatch,
): Promise<ApplyBridgeSettingsResult> {
  const errors: Record<string, string> = {};
  const entries = Object.entries(patch);
  for (const [key] of entries) {
    if (!CHAT_KEYS.has(key) && !AUTONOMY_KEYS.has(key) && key !== PROVIDER_KEY) errors[key] = "未知设置项";
  }
  const chatEntries = entries.filter(([key]) => CHAT_KEYS.has(key));
  if (chatEntries.length > 0) {
    const current = await dependencies.getChatSettings(companionId);
    const draft: Record<string, unknown> = {
      freeChatEnabled: current.freeChatEnabled,
      playerName: current.playerName,
      companionName: current.companionName,
      target: current.target,
      actionMode: current.actionMode,
      tokenBudget: current.tokenBudget,
      persona: { ...current.persona },
    };
    for (const [key, value] of chatEntries) {
      const [group, name] = key.split(".") as [string, string];
      if (group === "persona") (draft.persona as Record<string, unknown>)[name] = value;
      else draft[name] = value;
    }
    const parsed = chatSettingsDraftSchema.safeParse(draft);
    if (parsed.success) {
      await dependencies.updateChatSettings(parsed.data);
    } else {
      for (const issue of parsed.error.issues) {
        const path = issue.path.map(String);
        const key = path[0] === "persona" ? `persona.${path[1] ?? "mode"}` : `chat.${path[0] ?? "freeChatEnabled"}`;
        errors[key] = issue.message.slice(0, 200);
      }
      for (const [key] of chatEntries) errors[key] ??= "同组设置有误，本组未保存";
    }
  }
  const autonomyEntries = entries.filter(([key]) => AUTONOMY_KEYS.has(key));
  if (autonomyEntries.length > 0) {
    const draft = Object.fromEntries(autonomyEntries.map(([key, value]) => [key.slice("autonomy.".length), value]));
    const parsed = autonomySettingsDraftSchema.safeParse(draft);
    if (parsed.success) {
      await dependencies.updateAutonomySettings(parsed.data);
    } else {
      for (const issue of parsed.error.issues) errors[`autonomy.${String(issue.path[0] ?? "enabled")}`] = issue.message.slice(0, 200);
      for (const [key] of autonomyEntries) errors[key] ??= "同组设置有误，本组未保存";
    }
  }
  if (PROVIDER_KEY in patch) {
    const id = patch[PROVIDER_KEY];
    if (typeof id !== "string" || !dependencies.providers) {
      errors[PROVIDER_KEY] = "无法切换 AI 服务";
    } else {
      try {
        await dependencies.providers.activate(id);
      } catch (caught) {
        errors[PROVIDER_KEY] = (caught instanceof Error ? caught.message : String(caught)).slice(0, 200);
      }
    }
  }
  return { descriptor: await describeBridgeSettings(dependencies, companionId), errors };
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
