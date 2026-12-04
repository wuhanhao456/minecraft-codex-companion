import { mkdtemp, rm } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import type { BridgeCommand, TaskRecord } from "@mc/protocol";
import { afterEach, describe, expect, it } from "vitest";
import { BackendTaskFailure, type TaskCallbacks } from "./backend.js";
import { BUILTIN_BUILD_IDS } from "./builtin-content.js";
import { ControlService } from "./control-service.js";
import { SimulatorBackend } from "./simulator-backend.js";

/** A backend whose tasks finish only when the test says so. */
class ManualBackend extends SimulatorBackend {
  readonly commands: BridgeCommand[] = [];
  readonly said: string[] = [];
  readonly pending = new Map<string, { resolve: (message: string) => void; reject: (error: Error) => void; callbacks: TaskCallbacks }>();

  override runTask(task: TaskRecord, callbacks: TaskCallbacks, signal: AbortSignal): Promise<string> {
    return new Promise((resolve, reject) => {
      this.pending.set(task.id, { resolve, reject, callbacks });
      signal.addEventListener("abort", () => reject(signal.reason instanceof Error ? signal.reason : new Error("aborted")), { once: true });
    });
  }

  override async sendChat(message: string): Promise<void> {
    this.said.push(message);
  }

  async sendBridgeCommand(command: BridgeCommand): Promise<void> {
    this.commands.push(command);
  }
}

const directories: string[] = [];

async function stateDirectory(): Promise<string> {
  const directory = await mkdtemp(path.join(os.tmpdir(), "mc-control-"));
  directories.push(directory);
  return directory;
}

afterEach(async () => {
  await Promise.all(directories.splice(0).map((directory) => rm(directory, { recursive: true, force: true })));
});

async function until(check: () => boolean, timeoutMs = 2_000): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  while (!check()) {
    if (Date.now() > deadline) throw new Error("timed out");
    await new Promise((resolve) => setTimeout(resolve, 5));
  }
}

function connected(options: ConstructorParameters<typeof ControlService>[0] = {}) {
  const service = new ControlService(options);
  const backend = new ManualBackend("wayfellow", "Wayfellow");
  service.registerBackend(backend);
  return { service, backend };
}

describe("ControlService", () => {
  it("has no companion until a game connects", () => {
    const service = new ControlService();
    expect(service.companion()).toBeNull();
    expect(() => service.requireCompanion()).toThrow();
    expect(() => service.assignTask({ kind: "follow", player: "Steve", distance: 3, requestedBy: "agent" })).toThrow();
  });

  it("treats the latest connected game as the one companion", () => {
    const service = new ControlService();
    service.registerBackend(new ManualBackend("old", "Old"));
    service.registerBackend(new ManualBackend("new", "New"));
    expect(service.requireCompanion().id).toBe("new");
  });

  it("runs a task and puts its result in the agent inbox", async () => {
    const { service, backend } = connected();
    const task = service.assignTask({ kind: "follow", player: "Steve", distance: 3, requestedBy: "agent" });
    await until(() => backend.pending.has(task.id));
    expect(service.getTask(task.id).status).toBe("running");

    backend.pending.get(task.id)!.callbacks.onProgress(0.5, "半路");
    expect(service.getTask(task.id)).toMatchObject({ progress: 0.5, message: "半路" });

    const waiting = service.waitForTask(task.id, 5);
    backend.pending.get(task.id)!.resolve("到了");
    expect(await waiting).toMatchObject({ status: "succeeded", message: "到了", progress: 1 });

    const inbox = await service.waitEvents(0, 0);
    expect(inbox.find((item) => item.kind === "task")).toMatchObject({ taskId: task.id, taskStatus: "succeeded" });
  });

  it("runs tasks one at a time unless the backend supports concurrency", async () => {
    const { service, backend } = connected();
    const first = service.assignTask({ kind: "follow", player: "Steve", distance: 3, requestedBy: "agent" });
    const second = service.assignTask({ kind: "follow", player: "Alex", distance: 3, requestedBy: "agent" });
    await until(() => backend.pending.has(first.id));
    expect(service.getTask(second.id).status).toBe("queued");
    backend.pending.get(first.id)!.resolve("ok");
    await until(() => backend.pending.has(second.id));
  });

  it("retries a failed task under the same id so the game can resume it", async () => {
    const { service, backend } = connected();
    const task = service.assignTask({ kind: "build", planId: BUILTIN_BUILD_IDS.basicShelter, requestedBy: "agent" } as never);
    await until(() => backend.pending.has(task.id));
    backend.pending.get(task.id)!.callbacks.onProgress(0.4, "40%");
    backend.pending.get(task.id)!.reject(new BackendTaskFailure("OUT_OF_BLOCKS", "木板不够"));
    await until(() => service.getTask(task.id).status === "failed");
    expect(service.getTask(task.id).error).toMatchObject({ code: "OUT_OF_BLOCKS", retryable: true });

    backend.pending.delete(task.id);
    const retried = service.retryTask(task.id);
    expect(retried.id).toBe(task.id);
    await until(() => backend.pending.has(task.id));
    expect(service.getTask(task.id)).toMatchObject({ status: "running", error: null });
  });

  it("refuses to retry a task that did not fail", async () => {
    const { service, backend } = connected();
    const task = service.assignTask({ kind: "follow", player: "Steve", distance: 3, requestedBy: "agent" });
    await until(() => backend.pending.has(task.id));
    backend.pending.get(task.id)!.resolve("ok");
    await until(() => service.getTask(task.id).status === "succeeded");
    expect(() => service.retryTask(task.id)).toThrow(/失败/u);
  });

  it("rejects a build of a plan that does not exist", () => {
    const { service } = connected();
    expect(() => service.assignTask({ kind: "build", planId: "00000000-0000-4000-8000-000000000000", requestedBy: "agent" } as never)).toThrow();
  });

  it("cancels queued and running tasks, and emergency stop clears everything", async () => {
    const { service, backend } = connected();
    const running = service.assignTask({ kind: "follow", player: "Steve", distance: 3, requestedBy: "agent" });
    const queued = service.assignTask({ kind: "follow", player: "Alex", distance: 3, requestedBy: "agent" });
    await until(() => backend.pending.has(running.id));
    expect(service.cancelTask(queued.id, "不用了").status).toBe("cancelled");
    await service.emergencyStop(false);
    expect(service.getTask(running.id).status).toBe("cancelled");
  });

  it("records player chat, tells listeners and long-polls the inbox", async () => {
    const { service } = connected();
    const heard: string[] = [];
    service.onPlayerMessage((item) => heard.push(item.text));
    const after = service.inboxSequence();
    const waiting = service.waitEvents(after, 5);
    service.recordIncomingChat({ companionId: "wayfellow", sender: "Player", message: "帮我砍树 sk-abcdefghijklmnopqrstuvwxyz" });
    const items = await waiting;
    expect(items).toHaveLength(1);
    expect(items[0]).toMatchObject({ kind: "chat", from: "Player", fromOwner: true });
    expect(items[0]!.text).not.toContain("sk-abcdefghijklmnopqrstuvwxyz");
    expect(heard).toHaveLength(1);
    expect(await service.waitEvents(service.inboxSequence(), 0)).toEqual([]);
  });

  it("marks chat from other players as not from the owner", () => {
    const { service } = connected();
    expect(service.recordIncomingChat({ companionId: "wayfellow", sender: "Stranger", message: "hi" }).fromOwner).toBe(false);
  });

  it("counts only agent speech for wake deduplication", async () => {
    const { service, backend } = connected();
    await service.say("你好", "agent");
    await service.say("测试", "dashboard");
    await service.say("收到", "chat-command");
    await service.say("唤醒", "wake");
    expect(backend.said).toEqual(["你好", "测试", "收到", "唤醒"]);
    expect(service.agentSpeechCount()).toBe(1);
  });

  it("cancels queued tasks before in-flight tasks in cancelAllTasks", async () => {
    const { service, backend } = connected();
    const first = service.assignTask({ kind: "follow", player: "Steve", distance: 3, requestedBy: "agent" });
    const second = service.assignTask({ kind: "follow", player: "Alex", distance: 3, requestedBy: "agent" });
    await until(() => backend.pending.has(first.id));
    expect(service.getTask(second.id).status).toBe("queued");

    const cancelled = service.cancelAllTasks("玩家打断");
    expect(cancelled.map((t) => t.id).sort()).toEqual([first.id, second.id].sort());
    expect(service.getTask(first.id).status).toBe("cancelled");
    expect(service.getTask(second.id).status).toBe("cancelled");
    expect(backend.pending.has(second.id)).toBe(false);
  });

  it("tracks active event waiters and ignores zero-wait or aborted polls", async () => {
    const { service } = connected();
    expect(service.eventListenerStatus()).toMatchObject({ polling: false, activeWaiters: 0, lastPollAt: null });

    await service.waitEvents(service.inboxSequence(), 0);
    expect(service.eventListenerStatus()).toMatchObject({ polling: false, activeWaiters: 0, lastPollAt: null });

    const abort = new AbortController();
    const pending = service.waitEvents(service.inboxSequence(), 5, abort.signal);
    expect(service.eventListenerStatus()).toMatchObject({ polling: true, activeWaiters: 1 });
    abort.abort();
    await expect(pending).resolves.toEqual([]);
    expect(service.eventListenerStatus()).toMatchObject({ polling: false, activeWaiters: 0, lastPollAt: null });
  });

  it("applies incomingChatHandler metadata synchronously before inbox listeners wake", async () => {
    const { service } = connected();
    service.setIncomingChatHandler(() => ({
      metadata: { addressed: true, triggered: true, handledLocally: true, localAction: "gather" },
    }));
    const after = service.inboxSequence();
    const waiting = service.waitEvents(after, 5);
    service.recordIncomingChat({ companionId: "wayfellow", sender: "Player", message: "@Wayfellow 挖矿" });
    const items = await waiting;
    expect(items[0]).toMatchObject({
      addressed: true,
      triggered: true,
      handledLocally: true,
      localAction: "gather",
    });
  });

  it("lets the agent set the profile, persists it and pushes it to the game", async () => {
    const directory = await stateDirectory();
    const { service, backend } = connected({ stateDirectory: directory });
    expect(service.profile.needsSetup()).toBe(true);
    expect(backend.commands.some((command) => command.type === "set-profile")).toBe(false);

    const profile = service.setProfile({ name: "Pip", persona: "安静的向导", model: "fox.json" });
    expect(profile).toMatchObject({ name: "Pip", setBy: "agent" });
    expect(backend.commands).toContainEqual({ type: "set-profile", name: "Pip", model: "fox.json" });

    const reloaded = new ControlService({ stateDirectory: directory });
    expect(reloaded.getProfile()).toMatchObject({ name: "Pip", persona: "安静的向导" });
    expect(reloaded.profile.needsSetup()).toBe(false);

    reloaded.resetProfile();
    expect(reloaded.profile.needsSetup()).toBe(true);
  });

  it("re-sends the saved profile when the game reconnects", async () => {
    const directory = await stateDirectory();
    const { service } = connected({ stateDirectory: directory });
    service.setProfile({ name: "Pip" });
    const again = new ManualBackend("wayfellow", "Wayfellow");
    service.registerBackend(again);
    expect(again.commands).toContainEqual(expect.objectContaining({ type: "set-profile", name: "Pip" }));
  });

  it("keeps queued tasks across a control program restart", async () => {
    const directory = await stateDirectory();
    const first = new ControlService({ stateDirectory: directory });
    const blocker = new ManualBackend("wayfellow", "Wayfellow");
    first.registerBackend(blocker);
    const running = first.assignTask({ kind: "follow", player: "Steve", distance: 3, requestedBy: "agent" });
    const queued = first.assignTask({ kind: "follow", player: "Alex", distance: 3, requestedBy: "agent" });
    await until(() => blocker.pending.has(running.id));

    const second = new ControlService({ stateDirectory: directory });
    const backend = new ManualBackend("wayfellow", "Wayfellow");
    second.registerBackend(backend);
    await until(() => second.getTask(running.id).status === "failed");
    await until(() => backend.pending.has(queued.id));
    await first.emergencyStop(false);
  });
});
