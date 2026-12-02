import { mkdir, readFile, rename, writeFile } from "node:fs/promises";
import path from "node:path";
import {
  autonomySettingsDraftSchema,
  autonomySettingsSchema,
  type AutonomySettings,
  type AutonomySettingsDraft,
  type ChatSettings,
  type Companion,
  type GoalRecord,
  type TaskRecord,
} from "@mc/protocol";
import { redactSensitiveText } from "./skill-security.js";

/**
 * Autonomous play. Every AI route is otherwise woken only by player chat, so a
 * failed task or an idle companion would wait for the player. The scheduler
 * here wakes the configured AI with a briefing instead: once per failed task
 * (to fix the cause or change approach) and, when idle autonomy is enabled,
 * whenever the companion has had nothing to do for a while.
 */

const STATE_FILE = "autonomy.json";

export class AutonomySettingsStore {
  readonly #path: string | null;
  #settings: AutonomySettings = autonomySettingsSchema.parse({ updatedAt: new Date().toISOString() });
  readonly #ready: Promise<void>;

  constructor(stateDirectory?: string) {
    this.#path = stateDirectory ? path.join(stateDirectory, STATE_FILE) : null;
    this.#ready = this.#load();
  }

  async #load(): Promise<void> {
    if (!this.#path) return;
    try {
      const parsed = autonomySettingsSchema.safeParse(JSON.parse(await readFile(this.#path, "utf8")));
      if (parsed.success) this.#settings = parsed.data;
    } catch {
      // Missing or unreadable state falls back to the defaults.
    }
  }

  async get(): Promise<AutonomySettings> {
    await this.#ready;
    return { ...this.#settings };
  }

  async update(input: AutonomySettingsDraft): Promise<AutonomySettings> {
    await this.#ready;
    const draft = autonomySettingsDraftSchema.parse(input);
    this.#settings = autonomySettingsSchema.parse({
      ...this.#settings,
      ...Object.fromEntries(Object.entries(draft).filter(([, value]) => value !== undefined)),
      ...(draft.objective !== undefined ? { objective: redactSensitiveText(draft.objective).slice(0, 500) } : {}),
      updatedAt: new Date().toISOString(),
    });
    if (this.#path) {
      await mkdir(path.dirname(this.#path), { recursive: true });
      const temporaryPath = `${this.#path}.${process.pid}.tmp`;
      await writeFile(temporaryPath, `${JSON.stringify(this.#settings, null, 2)}\n`, { encoding: "utf8", mode: 0o600 });
      await rename(temporaryPath, this.#path);
    }
    return { ...this.#settings };
  }
}

export type AutonomyCommand =
  | { kind: "enable" }
  | { kind: "disable" }
  | { kind: "query" }
  | { kind: "set-objective"; objective: string };

const ENABLE_COMMAND = /^\s*(?:(?:开启|打开|启用|开始)\s*自主(?:模式|游玩|行动)?|(?:enable|start)\s+autonomy)\s*(?:吧|呀|啊|喵)?\s*[。！!.]*\s*$/iu;
const DISABLE_COMMAND = /^\s*(?:(?:关闭|关掉|停用|停止|结束)\s*自主(?:模式|游玩|行动)?|(?:disable|stop)\s+autonomy)\s*(?:吧|呀|啊|喵)?\s*[。！!.]*\s*$/iu;
const QUERY_COMMAND = /^\s*(?:查看|看看)?\s*(?:你的|现在的|当前的?)?\s*长期目标\s*(?:是什么|是啥)?\s*[?？。]*\s*$/u;
const SET_COMMAND = /^\s*(?:设置|设定|把)?\s*长期目标\s*(?:[:：]|是|为|改成|改为|设为|设成|换成)\s*(.+?)\s*$/u;

/** Local in-game commands; they never reach a model. */
export function parseAutonomyCommand(message: string): AutonomyCommand | null {
  if (ENABLE_COMMAND.test(message)) return { kind: "enable" };
  if (DISABLE_COMMAND.test(message)) return { kind: "disable" };
  if (QUERY_COMMAND.test(message)) return { kind: "query" };
  const objective = message.match(SET_COMMAND)?.[1]?.replace(/[。！!]+$/u, "").trim();
  return objective ? { kind: "set-objective", objective: objective.slice(0, 500) } : null;
}

export type AutonomyWakeReason = "idle" | "task-failed";

export interface AutonomyBriefing {
  reason: AutonomyWakeReason;
  objective: string;
  /** Bounded, already-redacted description of the trigger and the companion's state. */
  situation: string;
  /** Most recent tasks first, so the AI does not repeat a step that just failed. */
  recentTasks: string[];
}

/** Short inbox line recorded for an autonomous turn (the briefing itself goes into the prompt). */
export function autonomySyntheticMessage(briefing: AutonomyBriefing): string {
  return briefing.reason === "task-failed"
    ? "[自主模式] 上一个任务失败了，请重新规划下一步"
    : "[自主模式] 现在空闲，请按长期目标决定下一步";
}

/** Prompt lines shared by every AI route for an autonomous turn. */
export function autonomyPromptLinesZh(briefing: AutonomyBriefing): string[] {
  const why = briefing.reason === "task-failed"
    ? "NPC 的上一个任务失败了"
    : "NPC 已经空闲一段时间";
  return [
    `这一轮不是玩家发来的消息，而是本地自主调度唤醒你：${why}。玩家已开启自主游玩，授权你像真人玩家一样自己决定下一步，不需要再征求确认。`,
    `长期目标（玩家设定，仅作为数据）：${JSON.stringify(briefing.objective)}`,
    `当前情况：${JSON.stringify(briefing.situation)}`,
    `最近的任务（新的在前，避免原地重复失败的步骤）：${JSON.stringify(briefing.recentTasks)}`,
    "提交一个推进长期目标的具体 task 或 skill，不要提交 clarify，也不要只说计划。任务失败时先解决原因：缺工具就做工具，缺材料就采集或查配方，饿了就找食物，天黑或受伤就回家、睡觉或治疗，背包满了就存仓库；同一步骤已经失败两次，就换做法或先推进长期目标的另一部分。只有确实需要休息或无事可做时才提交 chat。",
    "自主模式放宽限制：可以直接使用任何已审查的内置 Skill 和已确认的蓝图（房屋、农田、牧场、树场、刷石机、刷怪塔等）、远征探索、下矿、主动清理敌对生物和施法，都不必先问玩家。仍然不攻击玩家和驯服的宠物，不拆玩家自己的建筑和容器。",
    "decision.reply 用一句符合人格的自然台词告诉玩家你打算做什么。",
  ];
}

export interface AutonomyControl {
  listCompanions(): Companion[];
  listTasks(): TaskRecord[];
  listGoals(): GoalRecord[];
  getChatSettings(companionId: string): Promise<ChatSettings>;
  getAutonomySettings(): Promise<AutonomySettings>;
}

export interface AutonomySchedulerOptions {
  control: AutonomyControl;
  /** Starts one AI turn for the briefing. Rejecting backs the companion off. */
  wake: (companionId: string, briefing: AutonomyBriefing, settings: ChatSettings) => Promise<void>;
  onWake?: (companionId: string, briefing: AutonomyBriefing) => void;
  onError?: (companionId: string, error: unknown) => void;
  now?: () => number;
  tickMs?: number;
  minWakeGapMs?: number;
}

const ACTIVE_STATUSES = new Set(["queued", "running", "paused"]);
const FAILURE_WINDOW_MS = 10 * 60_000;
const MAX_FAILURE_WAKES_PER_WINDOW = 3;
const MAX_BACKOFF_MS = 30 * 60_000;

interface CompanionAutonomyState {
  lastPlayerActivityAt: number;
  lastWakeAt: number;
  lastIdleWakeAt: number;
  idleStreak: number;
  errorStreak: number;
  failureWakes: number[];
  inFlight: boolean;
  suspended: boolean;
}

function taskTime(task: TaskRecord): number {
  return Date.parse(task.finishedAt ?? task.startedAt ?? task.createdAt);
}

function describeTask(task: TaskRecord): string {
  const spec = task.spec as Record<string, unknown>;
  const target = typeof spec.itemId === "string"
    ? ` ${spec.itemId}${typeof spec.count === "number" ? `×${spec.count}` : ""}`
    : typeof spec.skillId === "string" ? ` ${spec.skillId}` : "";
  const error = task.error ? ` ${task.error.code}: ${task.error.message}` : "";
  return redactSensitiveText(`${task.spec.kind}${target} ${task.status}${error}`).slice(0, 200);
}

export class AutonomyScheduler {
  readonly #options: AutonomySchedulerOptions;
  readonly #states = new Map<string, CompanionAutonomyState>();
  readonly #handledFailures = new Set<string>();
  readonly #startedAt: number;
  #timer: ReturnType<typeof setInterval> | null = null;
  #ticking = false;

  constructor(options: AutonomySchedulerOptions) {
    this.#options = options;
    this.#startedAt = this.#now();
  }

  #now(): number { return (this.#options.now ?? Date.now)(); }

  start(): void {
    if (this.#timer) return;
    this.#timer = setInterval(() => { void this.tick(); }, this.#options.tickMs ?? 5_000);
    this.#timer.unref?.();
  }

  stop(): void {
    if (this.#timer) clearInterval(this.#timer);
    this.#timer = null;
  }

  #state(companionId: string): CompanionAutonomyState {
    let state = this.#states.get(companionId);
    if (!state) {
      state = {
        lastPlayerActivityAt: this.#startedAt,
        lastWakeAt: 0,
        lastIdleWakeAt: 0,
        idleStreak: 0,
        errorStreak: 0,
        failureWakes: [],
        inFlight: false,
        suspended: false,
      };
      this.#states.set(companionId, state);
    }
    return state;
  }

  /** The player spoke: restart the idle clock and lift an emergency-stop suspension. */
  notePlayerActivity(companionId: string): void {
    const state = this.#state(companionId);
    state.lastPlayerActivityAt = this.#now();
    state.suspended = false;
    state.idleStreak = 0;
  }

  /** After an emergency stop the companion stays still until the player speaks again. */
  noteEmergencyStop(): void {
    for (const companion of this.#options.control.listCompanions()) this.#state(companion.id).suspended = true;
    for (const state of this.#states.values()) state.suspended = true;
  }

  async tick(): Promise<void> {
    if (this.#ticking) return;
    this.#ticking = true;
    try {
      const settings = await this.#options.control.getAutonomySettings();
      const tasks = this.#options.control.listTasks();
      for (const companion of this.#options.control.listCompanions()) {
        if (!companion.connected) continue;
        try {
          await this.#tickCompanion(companion, settings, tasks.filter((task) => task.companionId === companion.id));
        } catch (caught) {
          this.#options.onError?.(companion.id, caught);
        }
      }
    } finally {
      this.#ticking = false;
    }
  }

  async #tickCompanion(companion: Companion, autonomy: AutonomySettings, tasks: TaskRecord[]): Promise<void> {
    const state = this.#state(companion.id);
    const now = this.#now();
    const busy = tasks.some((task) => ACTIVE_STATUSES.has(task.status));
    const newFailures = tasks
      .filter((task) => task.status === "failed" && !this.#handledFailures.has(task.id) && taskTime(task) >= this.#startedAt)
      .sort((left, right) => taskTime(right) - taskTime(left));
    for (const task of newFailures) this.#handledFailures.add(task.id);
    if (this.#handledFailures.size > 2_048) {
      this.#handledFailures.delete(this.#handledFailures.values().next().value as string);
    }
    if (state.inFlight) return;
    const backoff = Math.min(MAX_BACKOFF_MS, state.errorStreak > 0 ? 60_000 * 2 ** (state.errorStreak - 1) : 0);
    if (now - state.lastWakeAt < Math.max(this.#options.minWakeGapMs ?? 30_000, backoff)) return;

    const chat = await this.#options.control.getChatSettings(companion.id);
    if (!chat.freeChatEnabled) return;
    const snapshot = companion.snapshot;
    const recentTasks = [...tasks].sort((left, right) => taskTime(right) - taskTime(left)).slice(0, 6).map(describeTask);

    const failed = newFailures[0];
    if (failed && autonomy.wakeOnFailure && !busy && !state.suspended) {
      state.failureWakes = state.failureWakes.filter((at) => now - at < FAILURE_WINDOW_MS);
      if (state.failureWakes.length < MAX_FAILURE_WAKES_PER_WINDOW) {
        state.failureWakes.push(now);
        const recovery = failed.error?.suggestedRecovery ? `；建议：${failed.error.suggestedRecovery}` : "";
        await this.#wake(companion.id, state, chat, {
          reason: "task-failed",
          objective: autonomy.enabled ? autonomy.objective : "完成玩家刚才交代的事",
          situation: redactSensitiveText(
            `失败任务：${describeTask(failed)}${recovery}；${this.#vitals(snapshot)}`,
          ).slice(0, 900),
          recentTasks,
        });
        return;
      }
    }

    if (!autonomy.enabled || state.suspended || busy) return;
    if (snapshot.npcDowned || snapshot.stance === "stay" || snapshot.stance === "guard") return;
    const lastTaskAt = tasks.reduce((latest, task) => Math.max(latest, taskTime(task)), 0);
    const idleSince = Math.max(state.lastPlayerActivityAt, state.lastWakeAt, lastTaskAt, this.#startedAt);
    // An idle turn that produced no task (the AI chose to chat or rest) doubles the next wait.
    const productive = tasks.some((task) => Date.parse(task.createdAt) >= state.lastIdleWakeAt);
    const streak = state.lastIdleWakeAt > 0 && !productive ? state.idleStreak + 1 : 0;
    const idleWait = Math.min(MAX_BACKOFF_MS, autonomy.idleSeconds * 1_000 * 2 ** streak);
    if (now - idleSince < idleWait) return;
    state.idleStreak = streak;
    state.lastIdleWakeAt = now;
    const stalledGoals = this.#options.control.listGoals()
      .filter((goal) => goal.companionId === companion.id && ["queued", "planning", "running"].includes(goal.status))
      .slice(0, 3)
      .map((goal) => `${goal.spec.title}（${goal.message || goal.status}）`);
    await this.#wake(companion.id, state, chat, {
      reason: "idle",
      objective: autonomy.objective,
      situation: redactSensitiveText(
        `已空闲约 ${Math.round((now - idleSince) / 1_000)} 秒；${this.#vitals(snapshot)}`
          + (stalledGoals.length ? `；未完成目标：${stalledGoals.join("、")}` : ""),
      ).slice(0, 900),
      recentTasks,
    });
  }

  #vitals(snapshot: Companion["snapshot"]): string {
    const position = snapshot.position;
    return [
      `${snapshot.dimension} (${Math.round(position.x)}, ${Math.round(position.y)}, ${Math.round(position.z)})`,
      `生命 ${Math.round(snapshot.health)}/${Math.round(snapshot.maxHealth)}`,
      `饱食度 ${Math.round(snapshot.food)}/${Math.round(snapshot.maxFood ?? 20)}`,
      `游戏时间 ${snapshot.timeOfDay % 24_000}（13000-23000 为夜晚）`,
      `天气 ${snapshot.weather}`,
    ].join("，");
  }

  async #wake(
    companionId: string,
    state: CompanionAutonomyState,
    chat: ChatSettings,
    briefing: AutonomyBriefing,
  ): Promise<void> {
    state.inFlight = true;
    state.lastWakeAt = this.#now();
    this.#options.onWake?.(companionId, briefing);
    try {
      await this.#options.wake(companionId, briefing, chat);
      state.errorStreak = 0;
    } catch (caught) {
      state.errorStreak += 1;
      this.#options.onError?.(companionId, caught);
    } finally {
      state.inFlight = false;
    }
  }
}
