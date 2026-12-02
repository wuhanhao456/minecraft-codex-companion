import { mkdtemp, rm } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import type { AutonomySettings, ChatSettings, Companion, GoalRecord, TaskRecord } from "@mc/protocol";
import {
  AutonomyScheduler,
  AutonomySettingsStore,
  autonomyPromptLinesZh,
  parseAutonomyCommand,
  type AutonomyBriefing,
} from "./autonomy.js";

const directories: string[] = [];
afterEach(async () => {
  await Promise.all(directories.splice(0).map((directory) => rm(directory, { recursive: true, force: true })));
});

function companion(overrides: Partial<Companion["snapshot"]> = {}): Companion {
  return {
    id: "npc-1",
    name: "Luna",
    connected: true,
    snapshot: {
      dimension: "minecraft:overworld",
      position: { x: 1.2, y: 64, z: -3.7 },
      health: 18,
      maxHealth: 20,
      food: 15,
      maxFood: 20,
      timeOfDay: 6_000,
      weather: "clear",
      stance: "follow",
      ...overrides,
    },
  } as unknown as Companion;
}

function task(id: string, status: TaskRecord["status"], at: number, extra: Partial<TaskRecord> = {}): TaskRecord {
  const iso = new Date(at).toISOString();
  return {
    id,
    companionId: "npc-1",
    spec: { kind: "craft", itemId: "minecraft:iron_pickaxe", count: 1, requestedBy: "Steve" },
    status,
    progress: 0,
    message: "",
    createdAt: iso,
    startedAt: iso,
    finishedAt: ["succeeded", "failed", "cancelled"].includes(status) ? iso : null,
    error: status === "failed"
      ? { code: "MISSING_MATERIAL", message: "缺少铁锭", retryable: true, suggestedRecovery: "先采集铁矿" }
      : null,
    ...extra,
  } as TaskRecord;
}

function harness(options: {
  autonomy?: Partial<AutonomySettings>;
  chat?: Partial<ChatSettings>;
  companion?: Companion;
} = {}) {
  let now = 1_000_000;
  const tasks: TaskRecord[] = [];
  const goals: GoalRecord[] = [];
  const wakes: AutonomyBriefing[] = [];
  let failWake = false;
  const scheduler = new AutonomyScheduler({
    control: {
      listCompanions: () => [options.companion ?? companion()],
      listTasks: () => tasks,
      listGoals: () => goals,
      getChatSettings: async () => ({ freeChatEnabled: true, playerName: "Steve", target: "active-provider", ...options.chat }) as ChatSettings,
      getAutonomySettings: async () => ({
        enabled: false,
        objective: "打败末影龙",
        idleSeconds: 60,
        wakeOnFailure: true,
        updatedAt: new Date(0).toISOString(),
        ...options.autonomy,
      }),
    },
    wake: async (_companionId, briefing) => {
      wakes.push(briefing);
      if (failWake) throw new Error("provider offline");
    },
    now: () => now,
    minWakeGapMs: 30_000,
  });
  return {
    scheduler,
    tasks,
    wakes,
    advance: (ms: number) => { now += ms; },
    now: () => now,
    failWakes: () => { failWake = true; },
  };
}

describe("parseAutonomyCommand", () => {
  it("recognizes in-game autonomy commands without catching ordinary chat", () => {
    expect(parseAutonomyCommand("开启自主模式")).toEqual({ kind: "enable" });
    expect(parseAutonomyCommand("关闭自主模式！")).toEqual({ kind: "disable" });
    expect(parseAutonomyCommand("enable autonomy")).toEqual({ kind: "enable" });
    expect(parseAutonomyCommand("长期目标是什么？")).toEqual({ kind: "query" });
    expect(parseAutonomyCommand("长期目标：打败末影龙。")).toEqual({ kind: "set-objective", objective: "打败末影龙" });
    expect(parseAutonomyCommand("把长期目标改成 建一座城堡")).toEqual({ kind: "set-objective", objective: "建一座城堡" });
    expect(parseAutonomyCommand("给我做一把钻石镐")).toBeNull();
    expect(parseAutonomyCommand("停")).toBeNull();
  });
});

describe("AutonomySettingsStore", () => {
  it("persists partial updates", async () => {
    const directory = await mkdtemp(path.join(os.tmpdir(), "mc-autonomy-"));
    directories.push(directory);
    const store = new AutonomySettingsStore(directory);
    expect((await store.get()).enabled).toBe(false);
    expect((await store.get()).wakeOnFailure).toBe(true);
    await store.update({ enabled: true, objective: "通关末地" });
    const reloaded = await new AutonomySettingsStore(directory).get();
    expect(reloaded).toMatchObject({ enabled: true, objective: "通关末地", idleSeconds: 90, wakeOnFailure: true });
  });
});

describe("AutonomyScheduler", () => {
  it("wakes the AI once for each failed task, with the error and recovery hint", async () => {
    const h = harness();
    h.advance(1_000);
    h.tasks.push(task("t-1", "failed", h.now()));
    await h.scheduler.tick();
    await h.scheduler.tick();
    expect(h.wakes).toHaveLength(1);
    expect(h.wakes[0]!.reason).toBe("task-failed");
    expect(h.wakes[0]!.situation).toContain("MISSING_MATERIAL");
    expect(h.wakes[0]!.situation).toContain("先采集铁矿");
    expect(h.wakes[0]!.recentTasks[0]).toContain("minecraft:iron_pickaxe");
  });

  it("ignores failures from before the service started and failures while other work runs", async () => {
    const h = harness();
    h.tasks.push(task("old", "failed", h.now() - 60_000));
    h.advance(1_000);
    h.tasks.push(task("t-1", "failed", h.now()), task("t-2", "running", h.now()));
    await h.scheduler.tick();
    expect(h.wakes).toHaveLength(0);
  });

  it("does not wake on failure when wakeOnFailure is off", async () => {
    const h = harness({ autonomy: { wakeOnFailure: false } });
    h.advance(1_000);
    h.tasks.push(task("t-1", "failed", h.now()));
    await h.scheduler.tick();
    expect(h.wakes).toHaveLength(0);
  });

  it("wakes an idle companion toward the objective only when enabled", async () => {
    const off = harness();
    off.advance(120_000);
    await off.scheduler.tick();
    expect(off.wakes).toHaveLength(0);

    const h = harness({ autonomy: { enabled: true } });
    h.advance(59_000);
    await h.scheduler.tick();
    expect(h.wakes).toHaveLength(0);
    h.advance(2_000);
    await h.scheduler.tick();
    expect(h.wakes).toHaveLength(1);
    expect(h.wakes[0]).toMatchObject({ reason: "idle", objective: "打败末影龙" });
    expect(h.wakes[0]!.situation).toContain("生命 18/20");
  });

  it("restarts the idle clock when the player speaks and respects stay/guard stances", async () => {
    const h = harness({ autonomy: { enabled: true } });
    h.advance(50_000);
    h.scheduler.notePlayerActivity("npc-1");
    h.advance(30_000);
    await h.scheduler.tick();
    expect(h.wakes).toHaveLength(0);

    const staying = harness({ autonomy: { enabled: true }, companion: companion({ stance: "stay" }) });
    staying.advance(300_000);
    await staying.scheduler.tick();
    expect(staying.wakes).toHaveLength(0);
  });

  it("stays still after an emergency stop until the player speaks again", async () => {
    const h = harness({ autonomy: { enabled: true } });
    h.scheduler.noteEmergencyStop();
    h.advance(300_000);
    await h.scheduler.tick();
    expect(h.wakes).toHaveLength(0);
    h.scheduler.notePlayerActivity("npc-1");
    h.advance(61_000);
    await h.scheduler.tick();
    expect(h.wakes).toHaveLength(1);
  });

  it("does not wake while work is queued or running", async () => {
    const h = harness({ autonomy: { enabled: true } });
    h.tasks.push(task("t-1", "running", h.now()));
    h.advance(600_000);
    await h.scheduler.tick();
    expect(h.wakes).toHaveLength(0);
  });

  it("doubles the idle wait after a turn that started no task", async () => {
    const h = harness({ autonomy: { enabled: true } });
    h.advance(61_000);
    await h.scheduler.tick();
    expect(h.wakes).toHaveLength(1);
    h.advance(61_000);
    await h.scheduler.tick();
    expect(h.wakes).toHaveLength(1);
    h.advance(60_000);
    await h.scheduler.tick();
    expect(h.wakes).toHaveLength(2);
  });

  it("backs off after a wake error and skips companions without free-chat AI", async () => {
    const h = harness({ autonomy: { enabled: true } });
    h.failWakes();
    h.advance(61_000);
    await h.scheduler.tick();
    expect(h.wakes).toHaveLength(1);
    h.advance(40_000);
    await h.scheduler.tick();
    expect(h.wakes).toHaveLength(1);

    const noAi = harness({ autonomy: { enabled: true }, chat: { freeChatEnabled: false } });
    noAi.advance(600_000);
    await noAi.scheduler.tick();
    expect(noAi.wakes).toHaveLength(0);
  });
});

describe("autonomyPromptLinesZh", () => {
  it("frames the turn as authorized autonomy and forbids clarify", () => {
    const text = autonomyPromptLinesZh({
      reason: "idle",
      objective: "打败末影龙",
      situation: "已空闲约 90 秒",
      recentTasks: ["craft minecraft:iron_pickaxe succeeded"],
    }).join("\n");
    expect(text).toContain("不是玩家发来的消息");
    expect(text).toContain("打败末影龙");
    expect(text).toContain("不要提交 clarify");
    expect(text).toContain("不攻击玩家");
  });
});
