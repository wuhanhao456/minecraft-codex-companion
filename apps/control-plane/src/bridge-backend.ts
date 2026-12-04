import type {
  BridgeCommand,
  BridgeMessage,
  Capability,
  Companion,
  CompanionAction,
  TaskRecord,
  TaskProgressDetails,
  WorldSnapshot,
  BuildPlan,
  RecipeQuery,
  RecipeQueryResult,
  BridgeFileEntry,
  BridgeFileKind,
} from "@mc/protocol";
import { BRIDGE_FILE_CHUNK_BYTES, MAX_BRIDGE_FILE_BYTES, bridgeMessageSchema } from "@mc/protocol";
import { randomUUID } from "node:crypto";
import WebSocket from "ws";
import { BackendTaskFailure, type CompanionBackend, type TaskCallbacks } from "./backend.js";
import { buildContentHash } from "./build-plan-store.js";
import { packBuildPlan } from "./build-transport.js";

type BridgeHello = Extract<BridgeMessage, { type: "hello" }>;
type TaskProgress = Extract<BridgeMessage, { type: "task-progress" }>;
type TaskResult = Extract<BridgeMessage, { type: "task-result" }>;

function observedProgressDetails(message: TaskProgress | TaskResult): TaskProgressDetails | undefined {
  const details: TaskProgressDetails = {
    currentStepIndex: message.currentStepIndex,
    currentStepKind: message.currentStepKind,
    stepProgress: message.stepProgress,
    completedCount: message.completedCount,
    targetCount: message.targetCount,
    retainedCount: message.retainedCount,
    resolvedPlacementAnchor: message.resolvedPlacementAnchor,
  };
  return Object.values(details).some((value) => value !== undefined) ? details : undefined;
}

interface PendingTask {
  callbacks: TaskCallbacks;
  recoveryCommand?: BridgeCommand;
  observedPhase?: "active" | "paused";
  resolve(message: string): void;
  reject(error: Error): void;
  cleanup(): void;
}

interface PendingControl {
  action: CompanionAction;
  baselineSequence: number;
  resolve(): void;
  reject(error: Error): void;
  timer: NodeJS.Timeout;
}

interface PendingChatDelivery {
  incomingChatSequence: number;
  resolve(): void;
  acceptWithoutAck(): void;
  reject(error: Error): void;
  timer: NodeJS.Timeout;
}

interface PendingFileList {
  resolve(files: BridgeFileEntry[]): void;
  reject(error: Error): void;
  timer: NodeJS.Timeout;
}

interface PendingFileRead {
  chunks: string[];
  received: number;
  resolve(bytes: Buffer): void;
  reject(error: Error): void;
  timer: NodeJS.Timeout;
}

const FILE_REQUEST_TIMEOUT_MS = 20_000;
const MAX_PENDING_FILE_REQUESTS = 16;

interface PendingRecipeQuery {
  resolve(result: RecipeQueryResult): void;
  reject(error: Error): void;
  timer: NodeJS.Timeout;
}

interface LateChatDelivery {
  incomingChatSequence: number;
  expiresAt: number;
}

export interface MinecraftBridgeConnectionReadiness {
  companionId: string;
  companionName: string;
  backend: BridgeHello["companion"]["backend"];
  bridgeVersion: string | null;
  connected: boolean;
  connectedAt: string;
  lastSeenAt: string;
  incomingChatCount: number;
  lastIncomingChatAt: string | null;
  deliveredChatCount: number;
  lastDeliveredChatAt: string | null;
  roundTripCount: number;
  lastRoundTripAt: string | null;
  tRoundTripVerified: boolean;
}

const MAX_DEFERRED_SAFETY_COMMANDS = 64;
const STALE_CONNECTION_MS = 30_000;
const CONTROL_ACK_TIMEOUT_MS = 3_000;
const CHAT_DELIVERY_ACK_TIMEOUT_MS = 8_000;
const LATE_CHAT_DELIVERY_TTL_MS = 5 * 60_000;
const MAX_LATE_CHAT_DELIVERIES = 512;
const RECALL_ACK_DISTANCE = 8;
const RECIPE_QUERY_TIMEOUT_MS = 15_000;
const MAX_PENDING_RECIPE_QUERIES = 32;

export function positionBuildPlanForTask(
  plan: BuildPlan,
  spec: Extract<TaskRecord["spec"], { kind: "build" }>,
  snapshot: WorldSnapshot,
): BuildPlan {
  if (spec.placement !== "companion") return plan;
  const offset = spec.offset ?? { x: 0, y: 0, z: 0 };
  const anchor = spec.placementAnchor ?? snapshot.position;
  const positioned = {
    ...plan,
    origin: {
      x: Math.floor(anchor.x) + offset.x,
      // Snapshot positions are entity feet coordinates. Forge snaps companion
      // placement to the target X/Z surface; this remains the transport anchor.
      y: Math.floor(anchor.y) + offset.y,
      z: Math.floor(anchor.z) + offset.z,
    },
  };
  return {
    ...positioned,
    manifest: {
      ...positioned.manifest,
      sha256: buildContentHash({
        name: positioned.name,
        source: positioned.source,
        origin: positioned.origin,
        blocks: positioned.blocks,
      }),
    },
  };
}

function controlAcknowledged(action: CompanionAction, snapshot: WorldSnapshot): boolean {
  switch (action) {
    case "recall":
    case "summon":
      return typeof snapshot.ownerDistance === "number"
        && Number.isFinite(snapshot.ownerDistance)
        && snapshot.ownerDistance <= RECALL_ACK_DISTANCE;
    case "follow":
      return snapshot.stance === "follow";
    case "stay":
      return snapshot.stance === "stay";
  }
}

export class WebSocketBridgeBackend implements CompanionBackend {
  readonly id: string;
  readonly supportsConcurrentTasks = true;
  #socket: WebSocket;
  #base: BridgeHello["companion"];
  #features: readonly string[] | undefined;
  readonly #resolveBuildPlan: ((id: string) => import("@mc/protocol").BuildPlan) | undefined;
  readonly #pendingTasks = new Map<string, PendingTask>();
  readonly #pendingControls = new Set<PendingControl>();
  readonly #pendingChatDeliveries = new Map<string, PendingChatDelivery>();
  readonly #pendingRecipeQueries = new Map<string, PendingRecipeQuery>();
  readonly #pendingFileLists = new Map<string, PendingFileList>();
  readonly #pendingFileReads = new Map<string, PendingFileRead>();
  readonly #lateChatDeliveries = new Map<string, LateChatDelivery>();
  readonly #deferredSafetyCommands = new Map<string, BridgeCommand>();
  #snapshot: WorldSnapshot;
  #connected = true;
  #lastSeenAt = Date.now();
  #connectedAt = Date.now();
  #incomingChatCount = 0;
  #lastIncomingChatAt: number | null = null;
  #deliveredChatCount = 0;
  #lastDeliveredChatAt: number | null = null;
  #verifiedIncomingChatSequence = 0;
  #roundTripCount = 0;
  #lastRoundTripAt: number | null = null;

  constructor(
    socket: WebSocket,
    hello: BridgeHello,
    resolveBuildPlan?: (id: string) => import("@mc/protocol").BuildPlan,
  ) {
    this.#socket = socket;
    this.#base = hello.companion;
    this.#features = hello.features;
    this.id = hello.companion.id;
    this.#snapshot = hello.companion.snapshot;
    this.#resolveBuildPlan = resolveBuildPlan;
  }

  describe(): Companion {
    return {
      ...this.#base,
      connected: this.#live(),
      activeTaskId: null,
      snapshot: this.#snapshot,
    };
  }

  snapshot(): WorldSnapshot {
    return this.#snapshot;
  }

  capabilities(): readonly Capability[] {
    return this.#base.capabilities;
  }

  reconnect(socket: WebSocket, hello: BridgeHello): void {
    if (hello.companion.id !== this.id) throw new Error("Bridge companion identity changed during reconnect");
    const previous = this.#socket;
    this.#rejectPendingControls(new Error("Minecraft bridge reconnected before NPC control acknowledgement"));
    this.#rejectPendingChatDeliveries(new Error("Minecraft bridge reconnected before chat delivery acknowledgement"));
    this.#socket = socket;
    this.#base = hello.companion;
    this.#features = hello.features;
    this.#snapshot = hello.companion.snapshot;
    this.#reconcileSnapshotTaskPhases(this.#snapshot);
    this.#connected = true;
    this.#resetConnectionReadiness();
    if (previous !== socket && previous.readyState === WebSocket.OPEN) {
      previous.close(1000, "replaced by reconnect");
    }
    if (this.#snapshot.taskQueue) {
      setTimeout(() => {
        if (this.#socket !== socket || !this.#connected) return;
        const activeTaskIds = new Set(this.#snapshot.taskQueue?.map((entry) => entry.id));
        for (const [taskId, pending] of this.#pendingTasks) {
          if (activeTaskIds.has(taskId) || !pending.recoveryCommand) continue;
          void this.sendBridgeCommand(pending.recoveryCommand).catch((error) => {
            const current = this.#pendingTasks.get(taskId);
            if (current !== pending) return;
            this.#pendingTasks.delete(taskId);
            pending.reject(error instanceof Error ? error : new Error(String(error)));
          });
        }
      }, 250);
    }
    void this.#flushDeferredSafetyCommands();
  }

  isCurrentConnection(socket: WebSocket): boolean {
    return this.#socket === socket && this.#connected;
  }

  recordIncomingChat(): void {
    if (!this.#live()) return;
    this.#incomingChatCount += 1;
    this.#lastIncomingChatAt = Date.now();
  }

  bridgeReadiness(): MinecraftBridgeConnectionReadiness {
    return {
      companionId: this.id,
      companionName: this.#base.name,
      backend: this.#base.backend,
      bridgeVersion: this.#base.bridgeVersion ?? null,
      connected: this.#live(),
      connectedAt: new Date(this.#connectedAt).toISOString(),
      lastSeenAt: new Date(this.#lastSeenAt).toISOString(),
      incomingChatCount: this.#incomingChatCount,
      lastIncomingChatAt: this.#isoOrNull(this.#lastIncomingChatAt),
      deliveredChatCount: this.#deliveredChatCount,
      lastDeliveredChatAt: this.#isoOrNull(this.#lastDeliveredChatAt),
      roundTripCount: this.#roundTripCount,
      lastRoundTripAt: this.#isoOrNull(this.#lastRoundTripAt),
      tRoundTripVerified: this.#roundTripCount > 0,
    };
  }

  async runTask(task: TaskRecord, callbacks: TaskCallbacks, signal: AbortSignal): Promise<string> {
    if (!this.#live()) throw new Error("Minecraft 客户端桥接已断开或心跳超时");
    const command = this.#taskCommand(task);
    return this.#trackTask(task, callbacks, signal, command);
  }

  #taskCommand(task: TaskRecord): Extract<BridgeCommand, { type: "run-task" }> {
    const unresolvedBuildPlan = task.spec.kind === "build" ? this.#resolveBuildPlan?.(task.spec.planId) : undefined;
    const buildPlan = task.spec.kind === "build" && unresolvedBuildPlan
      ? positionBuildPlanForTask(unresolvedBuildPlan, task.spec, this.#snapshot)
      : undefined;
    // Newer bridges take blocks packed, so large blueprints fit in one bridge message.
    const transported = buildPlan && this.#features?.includes("packed-builds") ? packBuildPlan(buildPlan) : buildPlan;
    return {
      type: "run-task",
      task,
      ...(transported ? { buildPlan: transported } : {}),
    };
  }

  async resumeTask(task: TaskRecord, callbacks: TaskCallbacks, signal: AbortSignal): Promise<string> {
    if (!this.#live()) throw new Error("Minecraft 客户端桥接已断开或心跳超时");
    if (this.#snapshot.taskQueue && !this.#snapshot.taskQueue.some((entry) => entry.id === task.id)) {
      return this.#trackTask(task, callbacks, signal, this.#taskCommand(task));
    }
    return this.#trackTask(task, callbacks, signal, undefined, true);
  }

  #trackTask(
    task: TaskRecord,
    callbacks: TaskCallbacks,
    signal: AbortSignal,
    command?: BridgeCommand,
    verifyExisting = false,
  ): Promise<string> {
    return new Promise<string>((resolve, reject) => {
      if (this.#pendingTasks.has(task.id)) {
        reject(new Error(`Task ${task.id} is already being tracked`));
        return;
      }
      let verificationTimer: NodeJS.Timeout | undefined;
      const abort = () => {
        this.#pendingTasks.delete(task.id);
        cleanup();
        this.#sendOrDeferSafetyCommand(`cancel:${task.id}`, {
          type: "cancel-task",
          taskId: task.id,
          reason: signal.reason instanceof Error ? signal.reason.message : "任务已取消",
        });
        reject(signal.reason instanceof Error ? signal.reason : new Error("任务已取消"));
      };
      const cleanup = () => {
        signal.removeEventListener("abort", abort);
        if (verificationTimer) clearTimeout(verificationTimer);
      };
      this.#pendingTasks.set(task.id, {
        callbacks,
        ...(command?.type === "run-task" ? { recoveryCommand: command } : {}),
        resolve: (message) => {
          cleanup();
          resolve(message);
        },
        reject: (error) => {
          cleanup();
          reject(error);
        },
        cleanup,
      });
      signal.addEventListener("abort", abort, { once: true });
      if (verifyExisting && this.#snapshot.taskQueue) {
        verificationTimer = setTimeout(() => {
          const pending = this.#pendingTasks.get(task.id);
          if (!pending || this.#snapshot.taskQueue?.some((entry) => entry.id === task.id)) return;
          this.#pendingTasks.delete(task.id);
          cleanup();
          reject(new Error("RECOVERED_TASK_NOT_ACTIVE"));
        }, 2_000);
      }
      if (!command) return;
      this.sendBridgeCommand(command).catch((error) => {
        this.#pendingTasks.delete(task.id);
        cleanup();
        reject(error instanceof Error ? error : new Error(String(error)));
      });
    });
  }

  async sendChat(message: string): Promise<void> {
    if (this.#base.backend !== "neoforge-1.21.1") {
      await this.sendBridgeCommand({ type: "chat", message });
      return;
    }
    const deliveryId = randomUUID();
    const incomingChatSequence = this.#incomingChatCount;
    await new Promise<void>((resolve, reject) => {
      const pending: PendingChatDelivery = {
        incomingChatSequence,
        resolve: () => {
          clearTimeout(pending.timer);
          this.#pendingChatDeliveries.delete(deliveryId);
          this.#recordChatDelivery(pending.incomingChatSequence);
          resolve();
        },
        acceptWithoutAck: () => {
          clearTimeout(pending.timer);
          this.#pendingChatDeliveries.delete(deliveryId);
          this.#rememberLateChatDelivery(deliveryId, pending.incomingChatSequence);
          // The WebSocket command itself was accepted. Do not turn a delayed
          // main-thread acknowledgement into a contradictory player-facing
          // failure; a late ACK still reconciles readiness telemetry below.
          resolve();
        },
        reject: (error) => {
          clearTimeout(pending.timer);
          this.#pendingChatDeliveries.delete(deliveryId);
          reject(error);
        },
        timer: setTimeout(() => {
          pending.acceptWithoutAck();
        }, CHAT_DELIVERY_ACK_TIMEOUT_MS),
      };
      this.#pendingChatDeliveries.set(deliveryId, pending);
      this.sendBridgeCommand({ type: "chat", message, deliveryId }).catch((error) => {
        pending.reject(error instanceof Error ? error : new Error(String(error)));
      });
    });
  }

  async stop(disconnect: boolean): Promise<void> {
    await this.sendBridgeCommand({ type: "emergency-stop", disconnect });
  }

  async control(action: CompanionAction): Promise<void> {
    const baselineSequence = this.#snapshot.sequence;
    await this.sendBridgeCommand({ type: "npc-control", action });
    if (this.#base.backend !== "neoforge-1.21.1") return;
    await new Promise<void>((resolve, reject) => {
      const pending: PendingControl = {
        action,
        baselineSequence,
        resolve: () => {
          clearTimeout(pending.timer);
          this.#pendingControls.delete(pending);
          resolve();
        },
        reject: (error) => {
          clearTimeout(pending.timer);
          this.#pendingControls.delete(pending);
          reject(error);
        },
        timer: setTimeout(() => {
          pending.reject(new BackendTaskFailure(
            "NPC_CONTROL_ACK_TIMEOUT",
            `NPC ${action} command was sent but Minecraft did not confirm the physical state`,
            true,
          ));
        }, CONTROL_ACK_TIMEOUT_MS),
      };
      this.#pendingControls.add(pending);
      this.#resolvePendingControls(this.#snapshot);
    });
  }

  /**
   * Ask the game for recipe / item-source data. The Minecraft side answers from
   * the server RecipeManager and loot tables, enriched by JEI or EMI when the
   * client has them installed.
   */
  async queryRecipes(query: RecipeQuery): Promise<RecipeQueryResult> {
    if (this.#pendingRecipeQueries.size >= MAX_PENDING_RECIPE_QUERIES) {
      throw new BackendTaskFailure("RECIPE_QUERY_BUSY", "配方查询过多，请稍后再试", true);
    }
    const requestId = randomUUID();
    const pendingResult = new Promise<RecipeQueryResult>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.#pendingRecipeQueries.delete(requestId);
        reject(new BackendTaskFailure("RECIPE_QUERY_TIMEOUT", "Minecraft 没有在限定时间内返回配方查询结果", true));
      }, RECIPE_QUERY_TIMEOUT_MS);
      this.#pendingRecipeQueries.set(requestId, {
        timer,
        resolve: (result) => {
          clearTimeout(timer);
          this.#pendingRecipeQueries.delete(requestId);
          resolve(result);
        },
        reject: (error) => {
          clearTimeout(timer);
          this.#pendingRecipeQueries.delete(requestId);
          reject(error);
        },
      });
    });
    try {
      await this.sendBridgeCommand({ type: "recipe-query", requestId, query });
    } catch (error) {
      this.#pendingRecipeQueries.get(requestId)?.reject(error instanceof Error ? error : new Error(String(error)));
    }
    return pendingResult;
  }

  /** True when the game client announced it can list and read files for the control program. */
  supportsFiles(): boolean {
    return this.#features?.includes("files") ?? false;
  }

  /** Lists blueprint or model files on the game computer. */
  async listFiles(kind: BridgeFileKind): Promise<BridgeFileEntry[]> {
    if (!this.supportsFiles()) throw new BackendTaskFailure("FILES_UNSUPPORTED", "游戏端模组版本太旧，不能读取游戏电脑上的文件", false);
    if (this.#pendingFileLists.size + this.#pendingFileReads.size >= MAX_PENDING_FILE_REQUESTS) {
      throw new BackendTaskFailure("FILES_BUSY", "文件请求过多，请稍后再试", true);
    }
    const requestId = randomUUID();
    const result = new Promise<BridgeFileEntry[]>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.#pendingFileLists.delete(requestId);
        reject(new BackendTaskFailure("FILES_TIMEOUT", "游戏没有在限定时间内返回文件列表", true));
      }, FILE_REQUEST_TIMEOUT_MS);
      this.#pendingFileLists.set(requestId, {
        timer,
        resolve: (files) => { clearTimeout(timer); this.#pendingFileLists.delete(requestId); resolve(files); },
        reject: (error) => { clearTimeout(timer); this.#pendingFileLists.delete(requestId); reject(error); },
      });
    });
    await this.sendBridgeCommand({ type: "list-files", requestId, kind })
      .catch((error: unknown) => this.#pendingFileLists.get(requestId)?.reject(error instanceof Error ? error : new Error(String(error))));
    return result;
  }

  /** Reads one file (by the relative path from listFiles) from the game computer. */
  async readFile(kind: BridgeFileKind, filePath: string): Promise<Buffer> {
    if (!this.supportsFiles()) throw new BackendTaskFailure("FILES_UNSUPPORTED", "游戏端模组版本太旧，不能读取游戏电脑上的文件", false);
    if (this.#pendingFileLists.size + this.#pendingFileReads.size >= MAX_PENDING_FILE_REQUESTS) {
      throw new BackendTaskFailure("FILES_BUSY", "文件请求过多，请稍后再试", true);
    }
    const requestId = randomUUID();
    const result = new Promise<Buffer>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.#pendingFileReads.delete(requestId);
        reject(new BackendTaskFailure("FILES_TIMEOUT", "游戏没有在限定时间内发回文件", true));
      }, FILE_REQUEST_TIMEOUT_MS);
      this.#pendingFileReads.set(requestId, {
        chunks: [],
        received: 0,
        timer,
        resolve: (bytes) => { clearTimeout(timer); this.#pendingFileReads.delete(requestId); resolve(bytes); },
        reject: (error) => { clearTimeout(timer); this.#pendingFileReads.delete(requestId); reject(error); },
      });
    });
    await this.sendBridgeCommand({ type: "read-file", requestId, kind, path: filePath })
      .catch((error: unknown) => this.#pendingFileReads.get(requestId)?.reject(error instanceof Error ? error : new Error(String(error))));
    return result;
  }

  #handleFileChunk(message: Extract<BridgeMessage, { type: "file-chunk" }>): void {
    const pending = this.#pendingFileReads.get(message.requestId);
    if (!pending) return;
    if (!message.ok) {
      pending.reject(new BackendTaskFailure("FILE_READ_FAILED", message.message ?? "游戏端读取文件失败", false));
      return;
    }
    if (message.total > Math.ceil(MAX_BRIDGE_FILE_BYTES / BRIDGE_FILE_CHUNK_BYTES) + 1 || message.index >= message.total) {
      pending.reject(new BackendTaskFailure("FILE_READ_FAILED", "游戏端发回的文件分片无效", false));
      return;
    }
    // Refresh the timeout while chunks keep arriving.
    pending.timer.refresh();
    if (pending.chunks[message.index] === undefined) pending.received += 1;
    pending.chunks[message.index] = message.data ?? "";
    if (pending.received < message.total) return;
    const bytes = Buffer.concat(pending.chunks.map((chunk) => Buffer.from(chunk, "base64")));
    if (bytes.length > MAX_BRIDGE_FILE_BYTES) {
      pending.reject(new BackendTaskFailure("FILE_TOO_LARGE", "文件超过 8 MB", false));
      return;
    }
    pending.resolve(bytes);
  }

  async sendBridgeCommand(command: BridgeCommand): Promise<void> {
    if (!this.#live()) {
      throw new Error("Minecraft 客户端桥接不可用或心跳超时");
    }
    await new Promise<void>((resolve, reject) => {
      this.#socket.send(JSON.stringify(command), (error) => error ? reject(error) : resolve());
    });
  }

  handle(message: BridgeMessage): void {
    if (message.type === "hello") return;
    if (message.companionId !== this.id) return;
    this.#lastSeenAt = Date.now();
    switch (message.type) {
      case "snapshot":
        if (message.snapshot.sequence >= this.#snapshot.sequence) {
          this.#snapshot = message.snapshot;
          this.#resolvePendingControls(message.snapshot);
          this.#reconcileSnapshotTaskPhases(message.snapshot);
        }
        break;
      case "task-progress":
        this.#handleProgress(message);
        break;
      case "task-result":
        this.#handleResult(message);
        break;
      case "chat-delivered":
        if (this.#pendingChatDeliveries.has(message.deliveryId)) {
          this.#pendingChatDeliveries.get(message.deliveryId)?.resolve();
        } else {
          this.#recordLateChatDelivery(message.deliveryId);
        }
        break;
      case "recipe-query-result": {
        const pending = this.#pendingRecipeQueries.get(message.requestId);
        if (!pending) break;
        if (message.ok && message.result) pending.resolve(message.result);
        else {
          pending.reject(new BackendTaskFailure(
            message.code ?? "RECIPE_QUERY_FAILED",
            message.message ?? "Minecraft 配方查询失败",
            message.code !== "RECIPE_QUERY_UNSUPPORTED",
          ));
        }
        break;
      }
      case "file-list-result": {
        const pending = this.#pendingFileLists.get(message.requestId);
        if (!pending) break;
        if (message.ok) pending.resolve(message.files);
        else pending.reject(new BackendTaskFailure("FILE_LIST_FAILED", message.message ?? "游戏端列出文件失败", true));
        break;
      }
      case "file-chunk":
        this.#handleFileChunk(message);
        break;
      case "heartbeat":
      case "chat":
      case "settings-request":
      case "mark-event":
        break;
    }
  }

  disconnect(source: WebSocket, reason = "Minecraft 客户端桥接已断开"): boolean {
    if (this.#socket !== source || !this.#connected) return false;
    this.#connected = false;
    this.#rejectPendingControls(new Error(reason));
    this.#rejectPendingChatDeliveries(new Error(reason));
    for (const pending of [...this.#pendingRecipeQueries.values()]) pending.reject(new Error(reason));
    for (const pending of [...this.#pendingFileLists.values()]) pending.reject(new Error(reason));
    for (const pending of [...this.#pendingFileReads.values()]) pending.reject(new Error(reason));
    return true;
  }

  #resolvePendingControls(snapshot: WorldSnapshot): void {
    for (const pending of [...this.#pendingControls]) {
      if (snapshot.sequence <= pending.baselineSequence) continue;
      if (controlAcknowledged(pending.action, snapshot)) pending.resolve();
    }
  }

  #rejectPendingControls(error: Error): void {
    for (const pending of [...this.#pendingControls]) pending.reject(error);
  }

  #rejectPendingChatDeliveries(error: Error): void {
    for (const pending of [...this.#pendingChatDeliveries.values()]) pending.reject(error);
  }

  #recordChatDelivery(incomingChatSequence: number): void {
    const now = Date.now();
    this.#deliveredChatCount += 1;
    this.#lastDeliveredChatAt = now;
    if (incomingChatSequence <= this.#verifiedIncomingChatSequence) return;
    this.#verifiedIncomingChatSequence = incomingChatSequence;
    this.#roundTripCount += 1;
    this.#lastRoundTripAt = now;
  }

  #reconcileSnapshotTaskPhases(snapshot: WorldSnapshot): void {
    for (const entry of snapshot.taskQueue ?? []) {
      const pending = this.#pendingTasks.get(entry.id);
      if (!pending || pending.observedPhase === entry.phase) continue;
      pending.observedPhase = entry.phase;
      pending.callbacks.onProgress(
        entry.progress,
        entry.pauseReason ?? snapshot.status,
        entry.phase,
      );
    }
  }

  #rememberLateChatDelivery(deliveryId: string, incomingChatSequence: number): void {
    const now = Date.now();
    this.#pruneLateChatDeliveries(now);
    this.#lateChatDeliveries.set(deliveryId, {
      incomingChatSequence,
      expiresAt: now + LATE_CHAT_DELIVERY_TTL_MS,
    });
    while (this.#lateChatDeliveries.size > MAX_LATE_CHAT_DELIVERIES) {
      const oldest = this.#lateChatDeliveries.keys().next().value as string | undefined;
      if (!oldest) break;
      this.#lateChatDeliveries.delete(oldest);
    }
  }

  #recordLateChatDelivery(deliveryId: string): void {
    const now = Date.now();
    this.#pruneLateChatDeliveries(now);
    const late = this.#lateChatDeliveries.get(deliveryId);
    if (!late) return;
    this.#lateChatDeliveries.delete(deliveryId);
    this.#recordChatDelivery(late.incomingChatSequence);
  }

  #pruneLateChatDeliveries(now: number): void {
    for (const [deliveryId, delivery] of this.#lateChatDeliveries) {
      if (delivery.expiresAt <= now) this.#lateChatDeliveries.delete(deliveryId);
    }
  }

  #resetConnectionReadiness(): void {
    const now = Date.now();
    this.#connectedAt = now;
    this.#lastSeenAt = now;
    this.#incomingChatCount = 0;
    this.#lastIncomingChatAt = null;
    this.#deliveredChatCount = 0;
    this.#lastDeliveredChatAt = null;
    this.#verifiedIncomingChatSequence = 0;
    this.#roundTripCount = 0;
    this.#lastRoundTripAt = null;
  }

  #isoOrNull(value: number | null): string | null {
    return value === null ? null : new Date(value).toISOString();
  }

  #live(): boolean {
    return this.#connected
      && this.#socket.readyState === WebSocket.OPEN
      && Date.now() - this.#lastSeenAt <= STALE_CONNECTION_MS;
  }

  static parseMessage(data: WebSocket.RawData): BridgeMessage {
    const text = typeof data === "string" ? data : data.toString("utf8");
    return bridgeMessageSchema.parse(JSON.parse(text));
  }

  #handleProgress(message: TaskProgress): void {
    const pending = this.#pendingTasks.get(message.taskId);
    if (message.phase && pending) pending.observedPhase = message.phase;
    pending?.callbacks.onProgress(
      message.progress,
      message.message,
      message.phase,
      observedProgressDetails(message),
    );
  }

  #handleResult(message: TaskResult): void {
    const pending = this.#pendingTasks.get(message.taskId);
    if (!pending) return;
    const details = observedProgressDetails(message);
    if (message.ok && details) {
      pending.callbacks.onProgress(1, message.message, "active", details);
    }
    this.#pendingTasks.delete(message.taskId);
    if (message.ok) pending.resolve(message.message);
    else pending.reject(message.code
      ? new BackendTaskFailure(message.code, message.message)
      : new Error(message.message));
  }

  #sendOrDeferSafetyCommand(key: string, command: BridgeCommand): void {
    if (!this.#connected || this.#socket.readyState !== WebSocket.OPEN) {
      this.#rememberSafetyCommand(key, command);
      return;
    }
    this.sendBridgeCommand(command).catch(() => this.#rememberSafetyCommand(key, command));
  }

  #rememberSafetyCommand(key: string, command: BridgeCommand): void {
    this.#deferredSafetyCommands.delete(key);
    this.#deferredSafetyCommands.set(key, command);
    while (this.#deferredSafetyCommands.size > MAX_DEFERRED_SAFETY_COMMANDS) {
      const oldest = this.#deferredSafetyCommands.keys().next().value as string | undefined;
      if (oldest === undefined) break;
      this.#deferredSafetyCommands.delete(oldest);
    }
  }

  async #flushDeferredSafetyCommands(): Promise<void> {
    for (const [key, command] of [...this.#deferredSafetyCommands]) {
      if (!this.#connected || this.#socket.readyState !== WebSocket.OPEN) return;
      try {
        await this.sendBridgeCommand(command);
        if (this.#deferredSafetyCommands.get(key) === command) this.#deferredSafetyCommands.delete(key);
      } catch {
        return;
      }
    }
  }
}
