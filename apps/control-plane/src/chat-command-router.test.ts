import type { BridgeCommand, ChatControlSettings, ChatLinkStatus, TaskRecord } from "@mc/protocol";
import { describe, expect, it } from "vitest";
import type { TaskCallbacks } from "./backend.js";
import { ChatCommandRouter, matchChatTrigger, parseChatCommand } from "./chat-command-router.js";
import { ChatControlSettingsStore, computeChatLinkStatus } from "./chat-settings.js";
import { ControlService } from "./control-service.js";
import { SimulatorBackend } from "./simulator-backend.js";

class ChatTestBackend extends SimulatorBackend {
  readonly said: string[] = [];
  readonly started: TaskRecord[] = [];
  readonly abortedIds: string[] = [];
  homePos: { x: number; y: number; z: number } | null = null;

  constructor(id = "wayfellow", name = "Wayfellow", private readonly owner = "wuhanhao") {
    super(id, name);
  }

  override describe() {
    return { ...super.describe(), ownerName: this.owner };
  }

  override snapshot() {
    const base = super.snapshot();
    return {
      ...base,
      ...(this.homePos
        ? {
          homeState: {
            dimension: "minecraft:overworld",
            position: this.homePos,
            temporary: false,
            coreRadius: 24,
            boundarySource: "manual" as const,
            confidence: 1,
          },
        }
        : {}),
    };
  }

  override runTask(task: TaskRecord, _callbacks: TaskCallbacks, signal: AbortSignal): Promise<string> {
    this.started.push(task);
    return new Promise((_resolve, reject) => {
      signal.addEventListener("abort", () => {
        this.abortedIds.push(task.id);
        reject(signal.reason instanceof Error ? signal.reason : new Error("cancelled"));
      }, { once: true });
    });
  }

  override async sendChat(message: string): Promise<void> {
    this.said.push(message);
  }

  async sendBridgeCommand(_command: BridgeCommand): Promise<void> {}
}

function makeHarness(options: {
  settings?: Partial<ChatControlSettings>;
  aiConnected?: boolean;
  homePos?: { x: number; y: number; z: number };
} = {}) {
  const service = new ControlService();
  const backend = new ChatTestBackend("wayfellow", "Wayfellow", "wuhanhao");
  if (options.homePos) backend.homePos = options.homePos;
  service.registerBackend(backend);
  service.setProfile({ name: "wu", persona: "可靠向导" }, "agent");

  const store = new ChatControlSettingsStore();
  if (options.settings) store.update(options.settings);
  const linkStatus = (): ChatLinkStatus => computeChatLinkStatus({
    wakeConfigured: options.aiConnected ?? false,
    polling: false,
    activeWaiters: 0,
    lastPollAt: null,
    settings: store.settings(),
  });

  const router = new ChatCommandRouter({
    service,
    settings: () => store.settings(),
    linkStatus,
  });
  service.setIncomingChatHandler((input) => router.prepare(input));
  return { service, backend, router, store };
}

describe("matchChatTrigger", () => {
  it("protects ASCII word boundaries and evaluates all 4 trigger modes", () => {
    const names = ["wu", "Wayfellow"];

    expect(matchChatTrigger("wu在吗", { triggerMode: "mention", nearbyRadius: 16 }, names, 50)).toEqual({
      addressed: true,
      via: "prefix",
      triggered: true,
      body: "在吗",
    });

    expect(matchChatTrigger("@wu 帮我挖挖矿吧", { triggerMode: "mention", nearbyRadius: 16 }, names, 50)).toEqual({
      addressed: true,
      via: "prefix",
      triggered: true,
      body: "帮我挖挖矿吧",
    });

    expect(matchChatTrigger("帮我挖矿 @wu", { triggerMode: "mention", nearbyRadius: 16 }, names, 50)).toEqual({
      addressed: true,
      via: "mention",
      triggered: true,
      body: "帮我挖矿",
    });

    // Prefix mode requires leading address, not trailing @mention.
    expect(matchChatTrigger("帮我挖矿 @wu", { triggerMode: "prefix", nearbyRadius: 16 }, names, 5)).toMatchObject({
      addressed: true,
      via: "mention",
      triggered: false,
    });

    // Must not falsely match owner name "wuhanhao" or "@wuhanhao".
    expect(matchChatTrigger("wuhanhao 在吗", { triggerMode: "mention", nearbyRadius: 16 }, names, 5)).toMatchObject({
      addressed: false,
      via: "none",
      triggered: false,
    });
    expect(matchChatTrigger("@wuhanhao hi", { triggerMode: "mention", nearbyRadius: 16 }, names, 5)).toMatchObject({
      addressed: false,
      via: "none",
      triggered: false,
    });

    // Nearby mode checks ownerDistance against nearbyRadius unless addressed.
    expect(matchChatTrigger("帮我砍树", { triggerMode: "nearby", nearbyRadius: 16 }, names, 12).triggered).toBe(true);
    expect(matchChatTrigger("帮我砍树", { triggerMode: "nearby", nearbyRadius: 16 }, names, 20).triggered).toBe(false);
    expect(matchChatTrigger("@wu 帮我砍树", { triggerMode: "nearby", nearbyRadius: 16 }, names, 40).triggered).toBe(true);
  });
});

describe("parseChatCommand", () => {
  it("parses dispatch, compound replace, stance, coordinate move, and smelting from inventory", () => {
    expect(parseChatCommand("帮我挖挖矿吧", { sender: "wuhanhao" })).toMatchObject({
      kind: "task",
      replaceExisting: false,
      spec: { kind: "gather", itemId: "minecraft:raw_iron", count: 16 },
    });

    expect(parseChatCommand("别挖了，改去炼铁", {
      sender: "wuhanhao",
      inventory: [{ id: "minecraft:iron_ore", displayName: "铁矿石", count: 12, slot: 0 }],
    })).toMatchObject({
      kind: "task",
      replaceExisting: true,
      spec: { kind: "smelt", itemId: "minecraft:iron_ore", count: 12 },
    });

    expect(parseChatCommand("炼铁", { sender: "wuhanhao", inventory: [] })).toMatchObject({
      kind: "task",
      spec: { kind: "smelt", itemId: "minecraft:raw_iron", count: 8 },
    });

    expect(parseChatCommand("给我做2把铁镐", { sender: "wuhanhao" })).toMatchObject({
      kind: "task",
      spec: { kind: "craft", itemId: "minecraft:iron_pickaxe", count: 2, deliverTo: "wuhanhao" },
    });

    expect(parseChatCommand("去 100 64 -200", { sender: "wuhanhao" })).toMatchObject({
      kind: "task",
      spec: { kind: "move", target: { x: 100, y: 64, z: -200 } },
    });

    expect(parseChatCommand("去坐标 100, 64, -200", { sender: "wuhanhao" })).toMatchObject({
      kind: "task",
      spec: { kind: "move", target: { x: 100, y: 64, z: -200 } },
    });

    expect(parseChatCommand("采集 2组 minecraft:oak_log", { sender: "wuhanhao" })).toMatchObject({
      kind: "task",
      spec: { kind: "gather", itemId: "minecraft:oak_log", count: 128 },
    });

    expect(parseChatCommand("合成 1组 minecraft:torch", { sender: "wuhanhao" })).toMatchObject({
      kind: "task",
      spec: { kind: "craft", itemId: "minecraft:torch", count: 64 },
    });

    expect(parseChatCommand("巡逻 24格", { sender: "wuhanhao" })).toMatchObject({
      kind: "task",
      replaceExisting: true,
      spec: { kind: "guard", player: "wuhanhao", radius: 24, priority: 90 },
    });

    expect(parseChatCommand("自由探索 128", { sender: "wuhanhao" })).toMatchObject({
      kind: "task",
      spec: { kind: "explore", radius: 128, direction: "any" },
    });

    expect(parseChatCommand("stop mining, cancel and follow me", { sender: "wuhanhao" })).toMatchObject({
      kind: "control",
      action: "follow",
      replaceExisting: true,
    });
  });

  it("ignores casual chatter instead of triggering false-positive tasks", () => {
    expect(parseChatCommand("今天我去挖矿了，挖了好多铁", { sender: "wuhanhao" })).toBeNull();
    expect(parseChatCommand("我想去砍树但是懒得走", { sender: "wuhanhao" })).toBeNull();
    expect(parseChatCommand("哈哈哈哈太好笑了", { sender: "wuhanhao" })).toBeNull();
  });
});

describe("ChatCommandRouter", () => {
  it("handles Issue #21 flow end-to-end: ping, task dispatch, live replacement, stop, stance, and home", async () => {
    const { service, backend, router } = makeHarness({ aiConnected: false });

    const pingWait = service.waitEvents(service.inboxSequence(), 5);
    const pingItem = service.recordIncomingChat({ companionId: "wayfellow", sender: "wuhanhao", message: "wu在吗" });
    expect(pingItem).toMatchObject({ addressed: true, triggered: true, handledLocally: true, localAction: "status-ping" });
    expect((await pingWait)[0]).toMatchObject({ handledLocally: true, localAction: "status-ping" });
    await router.whenIdle();
    expect(backend.said.at(-1)).toContain("AI 聊天未接通");

    // Task dispatch
    const mineItem = service.recordIncomingChat({ companionId: "wayfellow", sender: "wuhanhao", message: "@wu 帮我挖挖矿吧" });
    expect(mineItem).toMatchObject({ handledLocally: true, localAction: "task:gather" });
    await router.whenIdle();
    expect(backend.started).toHaveLength(1);
    const mineTaskId = backend.started[0]!.id;
    expect(backend.started[0]!.spec).toMatchObject({ kind: "gather", itemId: "minecraft:raw_iron", count: 16 });
    expect(backend.said.at(-1)).toContain("挖矿");

    // Live task interrupt & replace
    service.recordIncomingChat({ companionId: "wayfellow", sender: "wuhanhao", message: "@wu 别挖了，改去炼铁" });
    await router.whenIdle();
    expect(backend.abortedIds).toContain(mineTaskId);
    expect(service.getTask(mineTaskId).status).toBe("cancelled");
    expect(backend.started).toHaveLength(2);
    expect(backend.started[1]!.spec).toMatchObject({ kind: "smelt", itemId: "minecraft:raw_iron" });
    expect(backend.said.at(-1)).toContain("已取消原任务");

    // Stance control: stay / recall / follow
    service.recordIncomingChat({ companionId: "wayfellow", sender: "wuhanhao", message: "@wu 原地等我" });
    await router.whenIdle();
    expect(backend.snapshot().stance).toBe("stay");

    service.recordIncomingChat({ companionId: "wayfellow", sender: "wuhanhao", message: "@wu 先回来" });
    await router.whenIdle();
    expect(backend.snapshot().stance).toBe("follow");

    service.recordIncomingChat({ companionId: "wayfellow", sender: "wuhanhao", message: "@wu 停下" });
    await router.whenIdle();
    expect(backend.snapshot().stance).toBe("stay");

    // Go home when no home is set -> falls back to recall with clear reply
    service.recordIncomingChat({ companionId: "wayfellow", sender: "wuhanhao", message: "@wu 回家" });
    await router.whenIdle();
    expect(backend.said.at(-1)).toContain("还没有记录家的位置");
  });

  it("explains offline AI link on complex addressed requests, but forwards them when AI is connected", async () => {
    const offline = makeHarness({ aiConnected: false });
    const offlineItem = offline.service.recordIncomingChat({
      companionId: "wayfellow",
      sender: "wuhanhao",
      message: "@wu 帮我建一座三层别墅",
    });
    expect(offlineItem).toMatchObject({ addressed: true, triggered: true, handledLocally: true, localAction: "offline-hint" });
    await offline.router.whenIdle();
    expect(offline.backend.said.at(-1)).toContain("AI 聊天未接通");

    const online = makeHarness({ aiConnected: true });
    const onlineItem = online.service.recordIncomingChat({
      companionId: "wayfellow",
      sender: "wuhanhao",
      message: "@wu 帮我建一座三层别墅",
    });
    expect(onlineItem).toMatchObject({ addressed: true, triggered: true, handledLocally: false });
    await online.router.whenIdle();
    expect(online.backend.said).toHaveLength(0);
  });

  it("moves to recorded homeState when asked to go home", async () => {
    const { backend, router, service } = makeHarness({
      aiConnected: false,
      homePos: { x: 10, y: 64, z: -20 },
    });
    service.recordIncomingChat({ companionId: "wayfellow", sender: "wuhanhao", message: "@wu 回家" });
    await router.whenIdle();
    expect(backend.started.at(-1)?.spec).toMatchObject({
      kind: "move",
      target: { x: 10, y: 64, z: -20 },
      dimension: "minecraft:overworld",
    });
  });

  it("respects localCommands modes (offline-only and off) and ignores non-owners", async () => {
    const onlineHarness = makeHarness({ settings: { localCommands: "offline-only" }, aiConnected: true });
    const onlineItem = onlineHarness.service.recordIncomingChat({
      companionId: "wayfellow",
      sender: "wuhanhao",
      message: "@wu 帮我挖挖矿吧",
    });
    expect(onlineItem).toMatchObject({ addressed: true, triggered: true, handledLocally: false });
    await onlineHarness.router.whenIdle();
    expect(onlineHarness.backend.started).toHaveLength(0);

    const offlineHarness = makeHarness({ settings: { localCommands: "offline-only" }, aiConnected: false });
    const offlineItem = offlineHarness.service.recordIncomingChat({
      companionId: "wayfellow",
      sender: "wuhanhao",
      message: "@wu 帮我挖挖矿吧",
    });
    expect(offlineItem).toMatchObject({ handledLocally: true, localAction: "task:gather" });
    await offlineHarness.router.whenIdle();
    expect(offlineHarness.backend.started).toHaveLength(1);

    const disabledHarness = makeHarness({ settings: { localCommands: "off" }, aiConnected: false });
    expect(disabledHarness.service.recordIncomingChat({
      companionId: "wayfellow",
      sender: "wuhanhao",
      message: "@wu 停下",
    }).handledLocally).toBe(false);

    // Non-owner messages are ignored by local router
    const strangerItem = offlineHarness.service.recordIncomingChat({
      companionId: "wayfellow",
      sender: "griefer",
      message: "@wu 停下",
    });
    expect(strangerItem).toMatchObject({ fromOwner: false, addressed: false, triggered: false, handledLocally: false });
  });

  it("excludes untriggered owner chat from polling queue and inbox sequence", async () => {
    const { service } = makeHarness({ settings: { triggerMode: "mention" }, aiConnected: true });
    const after = service.inboxSequence();
    const pending = service.waitEvents(after, 5);

    const excluded = service.recordIncomingChat({
      companionId: "wayfellow",
      sender: "wuhanhao",
      message: "今天天气不错",
    });
    expect(excluded).toMatchObject({ fromOwner: true, addressed: false, triggered: false, handledLocally: false });
    expect(service.inboxSequence()).toBe(after);
    await expect(service.waitEvents(after, 0)).resolves.toEqual([]);

    service.recordIncomingChat({
      companionId: "wayfellow",
      sender: "wuhanhao",
      message: "@wu 今天天气不错",
    });
    const events = await pending;
    expect(events).toHaveLength(1);
    expect(events[0]).toMatchObject({ text: "@wu 今天天气不错", addressed: true, triggered: true });
  });

  it("ignores local commands from an inactive companion bridge when another bridge is active", async () => {
    const { service, router } = makeHarness({ settings: { triggerMode: "mention", localCommands: "always" }, aiConnected: false });
    await new Promise((resolve) => setTimeout(resolve, 5));
    const second = new ChatTestBackend("bridge-2", "Second", "bob");
    service.registerBackend(second);
    expect(service.companion()?.id).toBe("bridge-2");

    service.assignTask({ kind: "follow", player: "bob", distance: 3, requestedBy: "agent" });
    const after = service.inboxSequence();

    const stopOld = service.recordIncomingChat({
      companionId: "wayfellow",
      sender: "wuhanhao",
      message: "@wu 停下",
    });
    const mineOld = service.recordIncomingChat({
      companionId: "wayfellow",
      sender: "wuhanhao",
      message: "@wu 挖矿",
    });
    expect(stopOld).toMatchObject({ fromOwner: true, addressed: false, triggered: false, handledLocally: false });
    expect(mineOld).toMatchObject({ fromOwner: true, addressed: false, triggered: false, handledLocally: false });

    await router.whenIdle();
    expect(second.abortedIds).toEqual([]);
    expect(second.started).toHaveLength(1);
    expect(second.said).toEqual([]);
    await expect(service.waitEvents(after, 0)).resolves.toEqual([]);

    const stopCurrent = service.recordIncomingChat({
      companionId: "bridge-2",
      sender: "bob",
      message: "@wu 停下",
    });
    expect(stopCurrent).toMatchObject({ fromOwner: true, triggered: true, handledLocally: true, localAction: "stop" });
    await router.whenIdle();
    expect(second.abortedIds).toHaveLength(1);
    expect(second.said).toHaveLength(1);
  });
});
