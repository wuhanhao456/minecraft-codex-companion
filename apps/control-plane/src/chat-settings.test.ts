import { mkdtemp, rm, writeFile } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { ChatControlSettingsStore, computeChatLinkStatus } from "./chat-settings.js";

const directories: string[] = [];

async function stateDirectory(): Promise<string> {
  const directory = await mkdtemp(path.join(os.tmpdir(), "mc-chat-settings-"));
  directories.push(directory);
  return directory;
}

afterEach(async () => {
  await Promise.all(directories.splice(0).map((directory) => rm(directory, { recursive: true, force: true })));
});

describe("ChatControlSettingsStore", () => {
  it("starts with safe defaults, validates updates, and persists across reloads", async () => {
    const directory = await stateDirectory();
    const store = new ChatControlSettingsStore(directory);
    expect(store.settings()).toEqual({
      triggerMode: "all",
      nearbyRadius: 16,
      localCommands: "always",
      updatedAt: null,
    });

    const updated = store.update({
      triggerMode: "nearby",
      nearbyRadius: 24,
      localCommands: "offline-only",
    });
    expect(updated).toMatchObject({
      triggerMode: "nearby",
      nearbyRadius: 24,
      localCommands: "offline-only",
    });
    expect(updated.updatedAt).not.toBeNull();

    const reloaded = new ChatControlSettingsStore(directory);
    expect(reloaded.settings()).toEqual(updated);

    expect(() => store.update({ nearbyRadius: 1 })).toThrow();
  });

  it("falls back to defaults when state file is corrupt", async () => {
    const directory = await stateDirectory();
    await writeFile(path.join(directory, "chat-control.json"), "{bad json", "utf8");
    const store = new ChatControlSettingsStore(directory);
    expect(store.settings()).toEqual({
      triggerMode: "all",
      nearbyRadius: 16,
      localCommands: "always",
      updatedAt: null,
    });
  });
});

describe("computeChatLinkStatus", () => {
  const baseSettings = new ChatControlSettingsStore().settings();

  it("covers all 5 chat link modes and emits actionable offline warnings", () => {
    expect(computeChatLinkStatus({
      wakeConfigured: true,
      polling: true,
      activeWaiters: 1,
      lastPollAt: "2026-12-04T00:00:00.000Z",
      settings: baseSettings,
    })).toMatchObject({ mode: "ai-both", aiConnected: true, warning: null });

    expect(computeChatLinkStatus({
      wakeConfigured: true,
      polling: false,
      activeWaiters: 0,
      lastPollAt: null,
      settings: baseSettings,
    })).toMatchObject({ mode: "ai-wake", aiConnected: true, warning: null });

    expect(computeChatLinkStatus({
      wakeConfigured: false,
      polling: true,
      activeWaiters: 1,
      lastPollAt: "2026-12-04T00:00:00.000Z",
      settings: baseSettings,
    })).toMatchObject({ mode: "ai-polling", aiConnected: true, warning: null });

    const localOnly = computeChatLinkStatus({
      wakeConfigured: false,
      polling: false,
      activeWaiters: 0,
      lastPollAt: null,
      settings: baseSettings,
    });
    expect(localOnly).toMatchObject({ mode: "local-only", aiConnected: false });
    expect(localOnly.warning).toContain("聊天链路未接上");
    expect(localOnly.warning).toContain("仅本地基础指令可用");

    const disconnected = computeChatLinkStatus({
      wakeConfigured: false,
      polling: false,
      activeWaiters: 0,
      lastPollAt: null,
      settings: { ...baseSettings, localCommands: "off" },
    });
    expect(disconnected).toMatchObject({ mode: "disconnected", aiConnected: false });
    expect(disconnected.warning).toContain("本地聊天指令已关闭");
  });
});
