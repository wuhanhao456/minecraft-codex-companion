import { randomUUID } from "node:crypto";
import type {
  BuildImportRequest,
  BuildPlan,
  Capability,
  Companion,
  CompanionAction,
  CompanionProfile,
  CompanionProfileDraft,
  GameEvent,
  RecipeQueryInput,
  RecipeQueryResult,
  TaskProgressDetails,
  TaskRecord,
  TaskSpec,
  WorldSnapshot,
} from "@mc/protocol";
import { BackendTaskFailure, type CompanionBackend, type TaskCallbacks } from "./backend.js";
import { importBuildDraft } from "./build-importer.js";
import { BuildPlanStore } from "./build-plan-store.js";
import { CompanionProfileStore } from "./companion-profile.js";
import { ControlError } from "./errors.js";
import { CompanionEventBus } from "./event-bus.js";
import { sanitizeGameChatText } from "./game-chat-text.js";
import { RecipeQueryCache, planAcquisition, type AcquisitionPlan, type AcquisitionPlanOptions } from "./recipe-query.js";
import { redactSensitiveText } from "./security.js";
import { TaskJournal } from "./task-journal.js";

/**
 * The control program's state for ONE companion.
 *
 * A bridge (the game) registers a backend; the AI agent and the Dashboard
 * drive it through tasks, speech and NPC controls. Everything the agent should
 * react to (player chat, finished tasks, deaths, marks) is appended to an
 * ordered inbox that MCP clients long-poll with mc_wait_events.
 */

interface RuntimeCompanion {
  backend: CompanionBackend;
  activeTaskId: string | null;
  inFlightTaskIds: Set<string>;
  queue: string[];
  registeredAt: number;
}

export const MAX_TASK_WAIT_SECONDS = 50;
export const MAX_EVENT_WAIT_SECONDS = 50;

const TASK_CAPABILITIES: Partial<Record<TaskSpec["kind"], Capability>> = {
  follow: "follow",
  guard: "combat",
  move: "move",
  gather: "gather",
  craft: "craft",
  smelt: "smelt",
  farm: "farm",
  store: "storage",
  retrieve: "storage",
  "organize-storage": "storage",
  deliver: "storage",
  eat: "storage",
  "provision-food": "gather",
  ranch: "farm",
  drop: "storage",
  fish: "fish",
  sleep: "sleep",
  explore: "move",
  combat: "combat",
  build: "build",
  "inspect-machine": "machines",
  "machine-collect": "machines",
  "machine-feed": "machines",
  "me-request": "machines",
  "logistics-stock": "machines",
  "logistics-request": "machines",
  "inspect-magic": "magic",
  "cast-spell": "magic",
  "inspect-backpack": "backpacks",
  "backpack-store": "backpacks",
  "backpack-take": "backpacks",
  "inspect-equipment": "equipment",
  "equip-curio": "equipment",
  "unequip-curio": "equipment",
};

const TASK_PROGRESS_DETAIL_KEYS = [
  "currentStepIndex",
  "currentStepKind",
  "stepProgress",
  "completedCount",
  "targetCount",
  "retainedCount",
  "resolvedPlacementAnchor",
] as const satisfies ReadonlyArray<keyof TaskProgressDetails>;

function applyTaskProgressDetails(task: TaskRecord, details?: TaskProgressDetails): void {
  for (const key of TASK_PROGRESS_DETAIL_KEYS) delete task[key];
  if (!details) return;
  for (const key of TASK_PROGRESS_DETAIL_KEYS) {
    const value = details[key];
    if (value !== undefined) Object.assign(task, { [key]: value });
  }
}

export function isTerminalTask(task: TaskRecord): boolean {
  return task.status === "succeeded" || task.status === "failed" || task.status === "cancelled";
}

export type InboxKind = "chat" | "task" | "game" | "connection";

/** One thing that happened that the agent may want to react to. */
export interface InboxItem {
  sequence: number;
  at: string;
  kind: InboxKind;
  text: string;
  /** chat: who spoke; owner = the player this companion belongs to. */
  from?: string;
  fromOwner?: boolean;
  /** chat: whether the player addressed the companion by name/@mention. */
  addressed?: boolean;
  /** chat: whether the message passed the configured chat trigger mode. */
  triggered?: boolean;
  /** chat: true when the built-in local chat command router handled it immediately. */
  handledLocally?: boolean;
  /** chat: concise description of the local action taken, if any. */
  localAction?: string;
  taskId?: string;
  taskStatus?: TaskRecord["status"];
}

export interface IncomingChatInput {
  companionId: string;
  from: string;
  fromOwner: boolean;
  text: string;
}

export interface IncomingChatDecision {
  metadata?: Pick<InboxItem, "addressed" | "triggered" | "handledLocally" | "localAction">;
  run?: (item: InboxItem) => Promise<void> | void;
}

const MAX_INBOX = 500;

export interface AgentActivity {
  lastSeenAt: string | null;
  client: string | null;
}

export class ControlService {
  readonly events = new CompanionEventBus();
  readonly buildPlans = new BuildPlanStore();
  readonly profile: CompanionProfileStore;
  readonly #companions = new Map<string, RuntimeCompanion>();
  readonly #recipeCaches = new Map<string, RecipeQueryCache>();
  readonly #tasks = new Map<string, TaskRecord>();
  readonly #taskOwners = new Map<string, string>();
  readonly #controllers = new Map<string, AbortController>();
  readonly #taskJournal: TaskJournal;
  readonly #inbox: InboxItem[] = [];
  readonly #playerMessageListeners = new Set<(item: InboxItem) => void>();
  #incomingChatHandler: ((input: IncomingChatInput) => IncomingChatDecision | void) | null = null;
  #activeEventWaiters = 0;
  #lastEventPollAt: number | null = null;
  /**
   * Starts at the wall clock (ms) so every restart begins above any cursor an
   * agent kept from the previous process; otherwise it would wait for events
   * the new process numbers below its old cursor.
   */
  #inboxSequence = Date.now();
  #agentSpeechCount = 0;
  #agent: AgentActivity = { lastSeenAt: null, client: null };

  constructor(options: { stateDirectory?: string; profile?: CompanionProfileStore } = {}) {
    this.profile = options.profile ?? new CompanionProfileStore(options.stateDirectory);
    this.#taskJournal = new TaskJournal(options.stateDirectory);
    for (const { task, owner } of this.#taskJournal.load()) {
      // Tasks of kinds this version no longer runs (macros, dragons) are dropped.
      if (!(task.spec.kind in TASK_CAPABILITIES)) continue;
      this.#tasks.set(task.id, task);
      this.#taskOwners.set(task.id, owner);
    }
  }

  // ---------------------------------------------------------------------------
  // Connection
  // ---------------------------------------------------------------------------

  registerBackend(backend: CompanionBackend): void {
    this.#recipeCaches.get(backend.id)?.clear();
    const existing = this.#companions.get(backend.id);
    if (existing) {
      existing.backend = backend;
      existing.registeredAt = Date.now();
    } else {
      const runtime: RuntimeCompanion = {
        backend,
        activeTaskId: null,
        inFlightTaskIds: new Set(),
        queue: [],
        registeredAt: Date.now(),
      };
      this.#companions.set(backend.id, runtime);
      const unfinished = [...this.#tasks.values()]
        .filter((task) => task.companionId === backend.id && !isTerminalTask(task))
        .sort((left, right) => left.createdAt.localeCompare(right.createdAt));
      for (const task of unfinished) {
        if (task.status === "queued") runtime.queue.push(task.id);
        else if (backend.resumeTask) void this.#executeTask(runtime, task, true);
        else this.#finishTask(task, "failed", "控制程序重启后无法恢复该任务", "TASK_RECOVERY_UNSUPPORTED");
      }
      this.#persistTasks();
      void this.#pump(runtime);
    }
    this.#pushProfile(backend);
    const name = backend.describe().name;
    this.events.publish({ type: "connection", companionId: backend.id, message: `${name} 已连接（${backend.describe().backend}）` });
    this.#pushInbox({ kind: "connection", text: `游戏已连接，伙伴 ${name} 在线` });
  }

  /** Called by the bridge manager when a bridge socket closes. */
  noteDisconnected(companionId: string): void {
    const runtime = this.#companions.get(companionId);
    if (!runtime) return;
    this.#pushInbox({ kind: "connection", text: "游戏已断开" });
  }

  /** The one companion: the most recently connected live bridge, or the last known one. */
  #current(): RuntimeCompanion | null {
    const all = [...this.#companions.values()].sort((left, right) => right.registeredAt - left.registeredAt);
    return all.find((runtime) => runtime.backend.describe().connected) ?? all[0] ?? null;
  }

  #require(): RuntimeCompanion {
    const runtime = this.#current();
    if (!runtime) {
      throw new ControlError({
        code: "GAME_NOT_CONNECTED",
        message: "游戏还没有连接到控制程序",
        statusCode: 409,
        retryable: true,
        suggestedRecovery: "进入 Minecraft 世界并确认模组已连接；连接后伙伴会自动出现。",
      });
    }
    return runtime;
  }

  /** The companion, or null when no game has connected yet. */
  companion(): Companion | null {
    const runtime = this.#current();
    return runtime ? this.#describe(runtime) : null;
  }

  requireCompanion(): Companion {
    return this.#describe(this.#require());
  }

  /** The backend of the current companion (for file access); null when none. */
  backend(): CompanionBackend | null {
    return this.#current()?.backend ?? null;
  }

  snapshot(): WorldSnapshot {
    return this.#require().backend.snapshot();
  }

  #describe(runtime: RuntimeCompanion): Companion {
    const base = runtime.backend.describe();
    return {
      ...base,
      name: this.profile.needsSetup() ? base.name : this.profile.get().name,
      activeTaskId: runtime.activeTaskId,
      snapshot: runtime.backend.snapshot(),
    };
  }

  // ---------------------------------------------------------------------------
  // Agent bookkeeping
  // ---------------------------------------------------------------------------

  noteAgentActivity(client?: string): void {
    this.#agent = { lastSeenAt: new Date().toISOString(), client: client?.slice(0, 80) || this.#agent.client };
  }

  agentActivity(): AgentActivity {
    return { ...this.#agent };
  }

  /** How many times an agent spoke in game (used to avoid double replies). */
  agentSpeechCount(): number {
    return this.#agentSpeechCount;
  }

  // ---------------------------------------------------------------------------
  // Profile (name / persona / model chosen by the agent)
  // ---------------------------------------------------------------------------

  getProfile(): CompanionProfile {
    return this.profile.get();
  }

  setProfile(draft: CompanionProfileDraft, setBy: CompanionProfile["setBy"] = "agent"): CompanionProfile {
    const profile = this.profile.update(draft, setBy);
    const backend = this.#current()?.backend;
    if (backend) this.#pushProfile(backend);
    this.events.publish({
      type: "system",
      companionId: backend?.id ?? null,
      message: `伙伴设定已更新：${profile.name}${profile.model ? `（模型 ${profile.model}）` : ""}`,
      data: { profile: true },
    });
    return profile;
  }

  resetProfile(): CompanionProfile {
    const profile = this.profile.reset();
    this.events.publish({ type: "system", companionId: null, message: "已请 AI 重新设定伙伴", data: { profile: true } });
    return profile;
  }

  #pushProfile(backend: CompanionBackend): void {
    if (this.profile.needsSetup() || !backend.sendBridgeCommand) return;
    const profile = this.profile.get();
    void backend.sendBridgeCommand({ type: "set-profile", name: profile.name, model: profile.model }).catch(() => undefined);
  }

  // ---------------------------------------------------------------------------
  // Inbox for agents (chat, task results, game events)
  // ---------------------------------------------------------------------------

  onPlayerMessage(listener: (item: InboxItem) => void): () => void {
    this.#playerMessageListeners.add(listener);
    return () => this.#playerMessageListeners.delete(listener);
  }

  setIncomingChatHandler(handler: ((input: IncomingChatInput) => IncomingChatDecision | void) | null): void {
    this.#incomingChatHandler = handler;
  }

  recordIncomingChat(input: { companionId: string; sender: string; message: string; at?: string }): InboxItem {
    const owner = this.#companions.get(input.companionId)?.backend.describe().ownerName;
    const from = input.sender.trim().slice(0, 64);
    const fromOwner = !owner || owner.trim().toLocaleLowerCase("en-US") === from.toLocaleLowerCase("en-US");
    const text = redactSensitiveText(input.message.trim()).slice(0, 256);
    const prepared = this.#incomingChatHandler?.({
      companionId: input.companionId,
      from,
      fromOwner,
      text,
    });
    const shouldEnqueue = !(fromOwner && prepared?.metadata?.triggered === false);
    const payload = {
      kind: "chat" as const,
      from,
      fromOwner,
      text,
      ...(prepared?.metadata?.addressed !== undefined ? { addressed: prepared.metadata.addressed } : {}),
      ...(prepared?.metadata?.triggered !== undefined ? { triggered: prepared.metadata.triggered } : {}),
      ...(prepared?.metadata?.handledLocally !== undefined ? { handledLocally: prepared.metadata.handledLocally } : {}),
      ...(prepared?.metadata?.localAction !== undefined ? { localAction: prepared.metadata.localAction } : {}),
      ...(input.at ? { at: input.at } : {}),
    };
    const item: InboxItem = shouldEnqueue
      ? this.#pushInbox(payload)
      : { ...payload, sequence: this.#inboxSequence, at: payload.at ?? new Date().toISOString() };
    for (const listener of this.#playerMessageListeners) listener(item);
    if (prepared?.run) {
      const reportError = (caught: unknown) => {
        this.events.publish({
          type: "warning",
          companionId: input.companionId,
          message: `本地聊天指令处理失败：${caught instanceof Error ? caught.message : String(caught)}`,
        });
      };
      try {
        void Promise.resolve(prepared.run(item)).catch(reportError);
      } catch (caught) {
        reportError(caught);
      }
    }
    return item;
  }

  recordGameEvent(event: GameEvent): InboxItem {
    return this.#pushInbox({ kind: "game", from: event.playerName, text: event.message.slice(0, 300) });
  }

  /** Items after `afterSequence`; waits up to `waitSeconds` for the first new one. */
  async waitEvents(afterSequence: number, waitSeconds: number, signal?: AbortSignal): Promise<InboxItem[]> {
    const pick = () => this.#inbox.filter((item) => item.sequence > afterSequence).slice(0, 100).map((item) => ({ ...item }));
    const ready = pick();
    if (ready.length > 0 || waitSeconds <= 0) {
      if (waitSeconds > 0 && !signal?.aborted) this.#lastEventPollAt = Date.now();
      return ready;
    }
    if (signal?.aborted) return [];
    this.#activeEventWaiters += 1;
    return new Promise<InboxItem[]>((resolve) => {
      let settled = false;
      const finish = (aborted: boolean) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        unsubscribe();
        signal?.removeEventListener("abort", onAbort);
        this.#activeEventWaiters = Math.max(0, this.#activeEventWaiters - 1);
        if (!aborted) this.#lastEventPollAt = Date.now();
        resolve(pick());
      };
      const onWake = () => finish(false);
      const onAbort = () => finish(true);
      const timer = setTimeout(onWake, Math.min(waitSeconds, MAX_EVENT_WAIT_SECONDS) * 1_000);
      const unsubscribe = this.#onInbox(onWake);
      signal?.addEventListener("abort", onAbort, { once: true });
    });
  }

  eventListenerStatus(graceMs = 15_000): { polling: boolean; activeWaiters: number; lastPollAt: string | null } {
    const recentlyPolled = this.#lastEventPollAt !== null && Date.now() - this.#lastEventPollAt <= graceMs;
    return {
      polling: this.#activeEventWaiters > 0 || recentlyPolled,
      activeWaiters: this.#activeEventWaiters,
      lastPollAt: this.#lastEventPollAt === null ? null : new Date(this.#lastEventPollAt).toISOString(),
    };
  }

  inboxSequence(): number {
    return this.#inboxSequence;
  }

  readonly #inboxListeners = new Set<() => void>();

  #onInbox(listener: () => void): () => void {
    this.#inboxListeners.add(listener);
    return () => this.#inboxListeners.delete(listener);
  }

  #pushInbox(input: Omit<InboxItem, "sequence" | "at"> & { at?: string }): InboxItem {
    const item: InboxItem = { ...input, sequence: ++this.#inboxSequence, at: input.at ?? new Date().toISOString() };
    this.#inbox.push(item);
    if (this.#inbox.length > MAX_INBOX) this.#inbox.splice(0, this.#inbox.length - MAX_INBOX);
    for (const listener of [...this.#inboxListeners]) listener();
    return item;
  }

  // ---------------------------------------------------------------------------
  // Speech and NPC controls
  // ---------------------------------------------------------------------------

  async say(message: string, by = "agent"): Promise<void> {
    const runtime = this.#require();
    const safeMessage = sanitizeGameChatText(message);
    await runtime.backend.sendChat(safeMessage);
    if (by === "agent") this.#agentSpeechCount += 1;
    this.events.publish({
      type: "chat",
      companionId: runtime.backend.id,
      message: `${this.#describe(runtime).name}: ${safeMessage}`,
      data: { message: safeMessage, owner: by },
    });
  }

  async controlCompanion(action: CompanionAction): Promise<Companion> {
    const runtime = this.#require();
    if (!runtime.backend.control) {
      throw new ControlError({ code: "NPC_CONTROL_UNSUPPORTED", message: "当前连接不支持召回/跟随/等待", statusCode: 422 });
    }
    await runtime.backend.control(action);
    this.events.publish({ type: "system", companionId: runtime.backend.id, message: `伙伴：${{ recall: "召回", summon: "召唤", follow: "跟随", stay: "原地等待" }[action] ?? action}` });
    return this.#describe(runtime);
  }

  // ---------------------------------------------------------------------------
  // Recipes
  // ---------------------------------------------------------------------------

  async queryRecipes(query: RecipeQueryInput): Promise<RecipeQueryResult> {
    const runtime = this.#require();
    const backend = runtime.backend;
    if (!backend.queryRecipes) {
      throw new ControlError({ code: "RECIPE_QUERY_UNSUPPORTED", message: "当前连接不支持配方查询", statusCode: 409 });
    }
    let cache = this.#recipeCaches.get(backend.id);
    if (!cache) {
      cache = new RecipeQueryCache();
      this.#recipeCaches.set(backend.id, cache);
    }
    return cache.query(query, (parsed) => backend.queryRecipes!(parsed));
  }

  async planAcquisition(
    itemId: string,
    count: number,
    options: Omit<AcquisitionPlanOptions, "inventory"> & { useInventory?: boolean } = {},
  ): Promise<AcquisitionPlan> {
    const inventory = new Map<string, number>();
    if (options.useInventory !== false) {
      for (const item of this.snapshot().inventory) inventory.set(item.id, (inventory.get(item.id) ?? 0) + item.count);
    }
    return planAcquisition(itemId, count, (query) => this.queryRecipes(query), {
      inventory,
      ...(options.maxDepth !== undefined ? { maxDepth: options.maxDepth } : {}),
      ...(options.maxQueries !== undefined ? { maxQueries: options.maxQueries } : {}),
    });
  }

  // ---------------------------------------------------------------------------
  // Build plans
  // ---------------------------------------------------------------------------

  listBuildPlans(): BuildPlan[] {
    return this.buildPlans.list();
  }

  getBuildPlan(id: string): BuildPlan {
    return this.buildPlans.get(id);
  }

  async importBuild(request: BuildImportRequest): Promise<BuildPlan> {
    try {
      const plan = this.buildPlans.preview(await importBuildDraft(request), { confirmed: true });
      this.events.publish({ type: "system", companionId: null, message: `已导入蓝图：${plan.name}（${plan.blocks.length} 方块）`, data: { planId: plan.id } });
      return plan;
    } catch (caught) {
      throw new ControlError({
        code: "BUILD_IMPORT_FAILED",
        message: caught instanceof Error ? caught.message : String(caught),
        statusCode: 400,
      });
    }
  }

  // ---------------------------------------------------------------------------
  // Tasks
  // ---------------------------------------------------------------------------

  listTasks(): TaskRecord[] {
    return [...this.#tasks.values()].sort((a, b) => b.createdAt.localeCompare(a.createdAt));
  }

  getTask(id: string): TaskRecord {
    const task = this.#tasks.get(id);
    if (!task) throw new ControlError({ code: "TASK_NOT_FOUND", message: `找不到任务 ${id}`, statusCode: 404 });
    return task;
  }

  assignTask(spec: TaskSpec, owner = "agent"): TaskRecord {
    const runtime = this.#require();
    const needed = TASK_CAPABILITIES[spec.kind];
    if (needed && !runtime.backend.capabilities().includes(needed)) {
      throw new ControlError({
        code: "UNSUPPORTED_CAPABILITY",
        message: `当前连接不支持 ${needed}`,
        statusCode: 422,
        suggestedRecovery: "换一种更基础的任务，或确认装了对应的模组。",
      });
    }
    const resolved: TaskSpec = spec.kind === "move" && !spec.dimension
      ? { ...spec, dimension: runtime.backend.snapshot().dimension }
      : spec;
    if (resolved.kind === "build") this.buildPlans.get(resolved.planId);
    const now = new Date().toISOString();
    const task: TaskRecord = {
      id: randomUUID(),
      companionId: runtime.backend.id,
      spec: resolved,
      status: "queued",
      progress: 0,
      message: "等待执行",
      createdAt: now,
      startedAt: null,
      finishedAt: null,
      error: null,
    };
    this.#tasks.set(task.id, task);
    this.#taskOwners.set(task.id, owner);
    runtime.queue.push(task.id);
    this.#persistTasks();
    this.events.publish({ type: "task", companionId: task.companionId, message: `任务已加入队列：${resolved.kind}`, data: { taskId: task.id } });
    void this.#pump(runtime);
    return task;
  }

  /**
   * Requeues a failed task under the same id. The game keeps checkpoints per
   * task id (for example how far a build got), so the retry continues instead
   * of starting over.
   */
  retryTask(taskId: string): TaskRecord {
    const task = this.getTask(taskId);
    if (task.status === "queued" || task.status === "running" || task.status === "paused") return task;
    if (task.status !== "failed") {
      throw new ControlError({ code: "TASK_NOT_RETRYABLE", message: "只能重试失败的任务", statusCode: 409 });
    }
    const runtime = this.#require();
    task.companionId = runtime.backend.id;
    task.status = "queued";
    task.message = `从失败处重新开始（已完成 ${Math.round(task.progress * 100)}%）`;
    task.startedAt = null;
    task.finishedAt = null;
    task.error = null;
    runtime.queue = runtime.queue.filter((id) => id !== task.id);
    runtime.queue.push(task.id);
    this.#persistTasks();
    this.events.publish({ type: "task", companionId: task.companionId, message: task.message, data: { taskId: task.id, resumed: true } });
    void this.#pump(runtime);
    return task;
  }

  async waitForTask(id: string, waitSeconds: number, signal?: AbortSignal): Promise<TaskRecord> {
    const task = this.getTask(id);
    if (waitSeconds <= 0 || isTerminalTask(task)) return task;
    return new Promise<TaskRecord>((resolve) => {
      const finish = () => {
        clearTimeout(timeout);
        unsubscribe();
        signal?.removeEventListener("abort", finish);
        resolve(task);
      };
      const unsubscribe = this.events.subscribe((event) => {
        if (isTerminalTask(task) && event.data?.taskId === task.id) finish();
      });
      const timeout = setTimeout(finish, Math.min(waitSeconds, MAX_TASK_WAIT_SECONDS) * 1_000);
      signal?.addEventListener("abort", finish, { once: true });
    });
  }

  cancelTask(taskId: string, reason = "已取消"): TaskRecord {
    const task = this.getTask(taskId);
    if (isTerminalTask(task)) return task;
    const runtime = this.#companions.get(task.companionId);
    const wasInFlight = runtime?.inFlightTaskIds.has(taskId) ?? false;
    this.#controllers.get(taskId)?.abort(new Error(reason));
    if (runtime) {
      runtime.queue = runtime.queue.filter((id) => id !== taskId);
      runtime.inFlightTaskIds.delete(taskId);
      if (runtime.activeTaskId === taskId) runtime.activeTaskId = runtime.inFlightTaskIds.values().next().value ?? null;
    }
    if (!wasInFlight) this.#finishTask(task, "cancelled", reason);
    else {
      task.status = "cancelled";
      task.message = reason;
      task.finishedAt = new Date().toISOString();
    }
    this.#persistTasks();
    if (runtime) void this.#pump(runtime);
    return task;
  }

  cancelAllTasks(reason = "已取消"): TaskRecord[] {
    const current = this.#current();
    const targetIds = new Set<string>(
      current
        ? [current.backend.id]
        : [...this.#companions.keys()],
    );
    const nonTerminal = [...this.#tasks.values()].filter((task) => !isTerminalTask(task)
      && (targetIds.size === 0 || targetIds.has(task.companionId)));
    if (nonTerminal.length === 0) return [];

    const cancelled: TaskRecord[] = [];
    // Drain queued tasks first so aborting an in-flight task does not pump a queued one.
    for (const task of nonTerminal) {
      if (task.status !== "queued") continue;
      const runtime = this.#companions.get(task.companionId);
      if (runtime) runtime.queue = runtime.queue.filter((id) => id !== task.id);
      this.#finishTask(task, "cancelled", reason);
      cancelled.push(task);
    }
    const touchedRuntimes = new Set<RuntimeCompanion>();
    for (const task of nonTerminal) {
      if (task.status !== "running" && task.status !== "paused") continue;
      const runtime = this.#companions.get(task.companionId);
      const wasInFlight = runtime?.inFlightTaskIds.has(task.id) ?? false;
      this.#controllers.get(task.id)?.abort(new Error(reason));
      if (runtime) {
        runtime.inFlightTaskIds.delete(task.id);
        if (runtime.activeTaskId === task.id) runtime.activeTaskId = runtime.inFlightTaskIds.values().next().value ?? null;
        touchedRuntimes.add(runtime);
      }
      if (!wasInFlight) this.#finishTask(task, "cancelled", reason);
      else {
        task.status = "cancelled";
        task.message = reason;
        task.finishedAt = new Date().toISOString();
      }
      cancelled.push(task);
    }
    this.#persistTasks();
    for (const runtime of touchedRuntimes) void this.#pump(runtime);
    return cancelled;
  }

  async emergencyStop(disconnect = false): Promise<void> {
    for (const controller of this.#controllers.values()) controller.abort(new Error("紧急停止"));
    this.#controllers.clear();
    for (const task of this.#tasks.values()) {
      if (!isTerminalTask(task)) this.#finishTask(task, "cancelled", "紧急停止");
    }
    await Promise.allSettled([...this.#companions.values()].map(async (runtime) => {
      runtime.queue = [];
      runtime.activeTaskId = null;
      runtime.inFlightTaskIds.clear();
      if (runtime.backend.describe().connected) await runtime.backend.stop(disconnect);
    }));
    this.#persistTasks();
    this.events.publish({ type: "warning", companionId: null, message: "已急停", data: { emergencyStop: true } });
  }

  async #pump(runtime: RuntimeCompanion): Promise<void> {
    const concurrent = runtime.backend.supportsConcurrentTasks === true;
    if (!concurrent && runtime.inFlightTaskIds.size > 0) return;
    const taskId = runtime.queue.shift();
    if (!taskId) return;
    const task = this.#tasks.get(taskId);
    if (!task || task.status !== "queued") {
      void this.#pump(runtime);
      return;
    }
    await this.#executeTask(runtime, task, false);
  }

  async #executeTask(runtime: RuntimeCompanion, task: TaskRecord, recovered: boolean): Promise<void> {
    const taskId = task.id;
    if (runtime.inFlightTaskIds.has(taskId)) return;
    runtime.inFlightTaskIds.add(taskId);
    if (!recovered) {
      task.status = "running";
      task.startedAt = new Date().toISOString();
      task.message = "正在执行";
    }
    if (task.status === "running") runtime.activeTaskId = taskId;
    const controller = new AbortController();
    this.#controllers.set(taskId, controller);
    this.#persistTasks();
    this.events.publish({
      type: "task",
      companionId: task.companionId,
      message: recovered ? `继续监听任务：${task.spec.kind}` : `开始任务：${task.spec.kind}`,
      data: { taskId, recovered },
    });
    const callbacks: TaskCallbacks = {
      onProgress: (progress, progressMessage, phase, details) => {
        if (isTerminalTask(task)) return;
        task.status = phase === "paused" ? "paused" : "running";
        if (phase === "paused" && runtime.activeTaskId === taskId) {
          runtime.activeTaskId = [...runtime.inFlightTaskIds]
            .find((candidate) => candidate !== taskId && this.#tasks.get(candidate)?.status === "running") ?? null;
        } else if (phase !== "paused") {
          runtime.activeTaskId = taskId;
        }
        task.progress = progress;
        task.message = progressMessage;
        applyTaskProgressDetails(task, details);
        this.#persistTasks();
        this.events.publish({ type: "task", companionId: task.companionId, message: progressMessage, data: { taskId, progress, ...details } });
      },
    };
    try {
      const completion = recovered
        ? runtime.backend.resumeTask!(task, callbacks, controller.signal)
        : runtime.backend.runTask(task, callbacks, controller.signal);
      if (runtime.backend.supportsConcurrentTasks === true) void this.#pump(runtime);
      const message = await completion;
      if (task.status === "running" || task.status === "paused") {
        task.progress = 1;
        this.#finishTask(task, "succeeded", message);
      }
    } catch (error) {
      if (controller.signal.aborted) {
        if (task.finishedAt === null) this.#finishTask(task, "cancelled", error instanceof Error ? error.message : "任务已取消");
        else this.#announceTerminal(task);
      } else {
        const recoveryLost = recovered && error instanceof Error && error.message === "RECOVERED_TASK_NOT_ACTIVE";
        const failure = error instanceof BackendTaskFailure ? error : null;
        this.#finishTask(
          task,
          "failed",
          recoveryLost ? "控制程序重启后在游戏里找不到这个任务" : error instanceof Error ? error.message : String(error),
          recoveryLost ? "TASK_RECOVERY_LOST" : failure?.code ?? "BACKEND_FAILURE",
          failure?.retryable ?? true,
        );
      }
    } finally {
      this.#controllers.delete(taskId);
      runtime.inFlightTaskIds.delete(taskId);
      if (runtime.activeTaskId === taskId) runtime.activeTaskId = runtime.inFlightTaskIds.values().next().value ?? null;
      this.#persistTasks();
      void this.#pump(runtime);
    }
  }

  #finishTask(
    task: TaskRecord,
    status: "succeeded" | "failed" | "cancelled",
    message: string,
    code?: string,
    retryable = true,
  ): void {
    task.status = status;
    task.message = message;
    task.finishedAt = new Date().toISOString();
    if (status === "failed") {
      task.error = { code: code ?? "BACKEND_FAILURE", message, retryable, suggestedRecovery: "重新观察环境后换个办法再试。" };
    }
    this.#announceTerminal(task);
  }

  #announceTerminal(task: TaskRecord): void {
    const label = { succeeded: "任务完成", failed: "任务失败", cancelled: "任务已取消" }[task.status as "succeeded" | "failed" | "cancelled"];
    if (!label) return;
    this.events.publish({
      type: task.status === "failed" ? "warning" : "task",
      companionId: task.companionId,
      message: `${label}：${task.message}`,
      data: { taskId: task.id, status: task.status },
    });
    this.#pushInbox({ kind: "task", text: `${label}（${task.spec.kind}）：${task.message}`.slice(0, 300), taskId: task.id, taskStatus: task.status });
  }

  #persistTasks(): void {
    this.#taskJournal.save(this.#tasks.values(), this.#taskOwners);
  }
}
