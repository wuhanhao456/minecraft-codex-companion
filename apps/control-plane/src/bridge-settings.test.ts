import {
  chatSettingsSchema,
  settingsDescriptorSchema,
  type AiProviderProfile,
  type AutonomySettings,
  type ChatSettings,
} from "@mc/protocol";
import { describe, expect, it, vi } from "vitest";
import { applyBridgeSettings, describeBridgeSettings, type BridgeSettingsDependencies } from "./bridge-settings.js";

function provider(id: string, active: boolean, executable = true): AiProviderProfile {
  return {
    id,
    name: id.toUpperCase(),
    kind: "openai-compatible",
    active,
    builtIn: false,
    executable,
    hasApiKey: true,
    baseUrl: null,
    model: null,
    mcpUrl: null,
    state: "ready",
    stateMessage: "",
    lastTestedAt: null,
    createdAt: "2026-12-01T00:00:00.000Z",
    updatedAt: "2026-12-01T00:00:00.000Z",
  } as unknown as AiProviderProfile;
}

function dependencies() {
  let chat: ChatSettings = chatSettingsSchema.parse({
    freeChatEnabled: false,
    playerName: "Crow",
    companionName: "Codex",
    target: "active-provider",
    persona: { mode: "inherit", displayName: "", personality: "", speakingStyle: "", memoryNotes: "" },
    updatedAt: "2026-12-01T00:00:00.000Z",
  });
  let autonomy: AutonomySettings = {
    enabled: false,
    objective: "活下去",
    idleSeconds: 90,
    wakeOnFailure: true,
    updatedAt: "2026-12-01T00:00:00.000Z",
  };
  const providers = [provider("alpha", false), provider("beta", true), provider("hidden", false, false)];
  const deps = {
    getChatSettings: vi.fn(async () => chat),
    updateChatSettings: vi.fn(async (input) => {
      chat = chatSettingsSchema.parse({ ...input, companionName: input.companionName ?? chat.companionName, updatedAt: chat.updatedAt });
      return chat;
    }),
    getAutonomySettings: vi.fn(async () => autonomy),
    updateAutonomySettings: vi.fn(async (input) => {
      autonomy = { ...autonomy, ...input };
      return autonomy;
    }),
    providers: {
      list: vi.fn(async () => providers),
      activate: vi.fn(async (id: string) => {
        if (!providers.some((entry) => entry.id === id && entry.executable)) throw new Error("没有这个 AI 服务");
        for (const entry of providers) (entry as { active: boolean }).active = entry.id === id;
      }),
    },
  } satisfies BridgeSettingsDependencies;
  return deps;
}

function values(descriptor: Awaited<ReturnType<typeof describeBridgeSettings>>): Record<string, unknown> {
  return Object.fromEntries(descriptor.sections.flatMap((section) => section.fields.map((field) => [field.key, field.value])));
}

describe("in-game control-program settings", () => {
  it("describes chat, persona and autonomy fields in the shared descriptor format without secrets", async () => {
    const descriptor = await describeBridgeSettings(dependencies(), "codex");
    expect(settingsDescriptorSchema.parse(descriptor)).toEqual(descriptor);
    expect(descriptor.sections.map((section) => section.id)).toEqual(["ai", "persona", "autonomy"]);
    const provider = descriptor.sections[0]!.fields.find((field) => field.key === "ai.activeProvider");
    expect(provider?.value).toBe("beta");
    expect(provider?.options?.map((option) => option.value)).toEqual(["alpha", "beta"]);
    const keys = descriptor.sections.flatMap((section) => section.fields.map((field) => field.key));
    expect(keys.filter((key) => /apiKey|baseUrl|mcpUrl|secret/iu.test(key))).toEqual([]);
    expect(descriptor.sections.flatMap((section) => section.fields).some((field) => field.type === "secret")).toBe(false);
  });

  it("applies valid groups, keeps unrelated settings and reports per-field errors", async () => {
    const deps = dependencies();
    const result = await applyBridgeSettings(deps, "codex", {
      "chat.freeChatEnabled": true,
      "persona.personality": "爱开玩笑",
      "autonomy.idleSeconds": 5,
      "ai.activeProvider": "alpha",
      "dashboard.secret": "x",
    });
    expect(deps.updateChatSettings).toHaveBeenCalledTimes(1);
    expect(deps.updateChatSettings.mock.calls[0]![0]).toMatchObject({
      freeChatEnabled: true,
      playerName: "Crow",
      target: "active-provider",
      persona: { mode: "inherit", personality: "爱开玩笑" },
    });
    expect(deps.updateAutonomySettings).not.toHaveBeenCalled();
    expect(Object.keys(result.errors).sort()).toEqual(["autonomy.idleSeconds", "dashboard.secret"]);
    const after = values(result.descriptor);
    expect(after).toMatchObject({
      "chat.freeChatEnabled": true,
      "persona.personality": "爱开玩笑",
      "autonomy.idleSeconds": 90,
      "ai.activeProvider": "alpha",
    });
  });

  it("rejects an invalid chat group as a whole and an unknown provider", async () => {
    const deps = dependencies();
    const result = await applyBridgeSettings(deps, "codex", {
      "chat.playerName": "   ",
      "chat.tokenBudget": 512,
      "ai.activeProvider": "hidden",
    });
    expect(deps.updateChatSettings).not.toHaveBeenCalled();
    expect(result.errors["chat.playerName"]).toBeTruthy();
    expect(result.errors["chat.tokenBudget"]).toBe("同组设置有误，本组未保存");
    expect(result.errors["ai.activeProvider"]).toContain("没有这个 AI 服务");
  });

  it("saves autonomy changes on their own", async () => {
    const deps = dependencies();
    const result = await applyBridgeSettings(deps, "codex", { "autonomy.enabled": true, "autonomy.objective": "建一座城堡" });
    expect(result.errors).toEqual({});
    expect(deps.updateAutonomySettings).toHaveBeenCalledWith({ enabled: true, objective: "建一座城堡" });
    expect(deps.updateChatSettings).not.toHaveBeenCalled();
  });
});
