import {
  buildMaterialPreferenceSchema,
  companionActionSchema,
  recipeQueryResultSchema,
  taskRecordSchema,
  taskSpecSchema,
  vec3Schema,
  type BuildPlan,
  type ChatLinkStatus,
  type TaskSpec,
  type WorldSnapshot,
} from "@mc/protocol";
import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { z } from "zod";
import type { BlueprintLibrary } from "./blueprints.js";
import { computeChatLinkStatus } from "./chat-settings.js";
import {
  MAX_EVENT_WAIT_SECONDS,
  MAX_TASK_WAIT_SECONDS,
  isTerminalTask,
  type ControlService,
} from "./control-service.js";
import { ControlError } from "./errors.js";
import { redactSensitiveData, redactSensitiveText } from "./security.js";

/**
 * The one MCP server every agent connects to (anything that speaks MCP over
 * Streamable HTTP, or stdio through a bridge such as mcp-remote). There is no per-agent
 * setup: one companion, no ids to pass, no leases, no confirmation steps.
 */

const READ_ONLY = { readOnlyHint: true, destructiveHint: false, idempotentHint: true, openWorldHint: false } as const;
const MUTATING = { readOnlyHint: false, destructiveHint: false, idempotentHint: false, openWorldHint: false } as const;
const DESTRUCTIVE = { readOnlyHint: false, destructiveHint: true, idempotentHint: true, openWorldHint: false } as const;

const INSTRUCTIONS = [
  "You are the player's companion inside Minecraft (NeoForge 1.21.1). These tools control one in-world NPC.",
  "Start with mc_status. If profile.needsSetup is true, choose your own name and personality (and optionally a model from mc_list_models) and call mc_set_profile before anything else; you decide, the player does not fill forms.",
  "mc_status.chatChannel reports whether in-game chat reaches an AI (wake endpoint or an active mc_wait_events polling loop). Stay in the loop: call mc_wait_events (it long-polls) to receive player chat, finished/failed tasks and game events; ignore chat events with fromOwner=false or triggered=false (filtered by the player's trigger mode). Chat events with handledLocally=true were already executed and confirmed locally by the control program, while other owner chat with triggered!==false expects your reply via mc_say and action via mc_do / mc_build / mc_control.",
  "Tasks run in the game after the tool returns. Several tasks queue; spec.priority=75 interrupts the running one and resumes it afterwards. When something fails, read the error, observe, fix the cause and mc_retry_task or try another way.",
  "Building: mc_list_blueprints finds built-in templates, blueprints the player imported, and schematic files on the game computer (Create schematics/*.nbt, Litematica .litematic, WorldEdit/Sponge .schem). Pick one yourself, mc_inspect_blueprint for size and materials, choose a site with mc_observe, then mc_build. No confirmation is needed.",
  "Recipes: mc_find_item turns a name into an item id; mc_recipe_lookup, mc_item_sources and mc_acquisition_plan read the running game's recipes (KubeJS/datapacks included).",
  "snapshot.markedTargets are blocks/entities the player marked in game (#1 newest last): 'this/that chest' means those.",
].join(" ");

function success(structuredContent: Record<string, unknown>, summary?: string) {
  const safeContent = redactSensitiveData(structuredContent) as Record<string, unknown>;
  return {
    content: [{ type: "text" as const, text: summary === undefined ? JSON.stringify(safeContent) : redactSensitiveText(summary) }],
    structuredContent: safeContent,
  };
}

async function handleTool(run: () => Promise<ReturnType<typeof success>>) {
  try {
    return await run();
  } catch (caught) {
    const error = caught instanceof Error ? caught : new Error(String(caught));
    const code = caught instanceof ControlError || "code" in error
      ? String((error as Error & { code?: string }).code ?? "CONTROL_ERROR")
      : "CONTROL_ERROR";
    const recovery = "suggestedRecovery" in error ? (error as Error & { suggestedRecovery?: string }).suggestedRecovery : undefined;
    return {
      isError: true as const,
      content: [{ type: "text" as const, text: redactSensitiveText([code, error.message, recovery].filter(Boolean).join(": ")) }],
    };
  }
}

function round(value: number): number {
  return Math.round(value * 10) / 10;
}

function defaultChatChannel(service: ControlService): ChatLinkStatus {
  return computeChatLinkStatus({
    wakeConfigured: false,
    ...service.eventListenerStatus(),
    settings: { triggerMode: "all", nearbyRadius: 16, localCommands: "always", updatedAt: null },
  });
}

/** A compact view: what an agent needs every turn without the full snapshot. */
function statusView(service: ControlService, chatChannel?: () => ChatLinkStatus) {
  const companion = service.companion();
  const profile = service.getProfile();
  const channel = chatChannel ? chatChannel() : defaultChatChannel(service);
  const base = {
    profile: { ...profile, needsSetup: service.profile.needsSetup() },
    eventsCursor: service.inboxSequence(),
    chatChannel: channel,
  };
  if (!companion) return { connected: false, ...base, hint: "游戏还没连接：等玩家进入世界后再试。" };
  const snapshot = companion.snapshot;
  const active = companion.activeTaskId ? service.listTasks().find((task) => task.id === companion.activeTaskId) : undefined;
  const queued = service.listTasks().filter((task) => task.status === "queued" || task.status === "paused").length;
  return {
    connected: companion.connected,
    ...base,
    owner: companion.ownerName ?? null,
    dimension: snapshot.dimension,
    position: { x: round(snapshot.position.x), y: round(snapshot.position.y), z: round(snapshot.position.z) },
    ownerDistance: snapshot.ownerDistance === undefined ? null : round(snapshot.ownerDistance),
    health: `${round(snapshot.health)}/${round(snapshot.maxHealth)}`,
    food: `${snapshot.food}/${snapshot.maxFood ?? 20}`,
    stance: snapshot.stance ?? null,
    downed: snapshot.npcDowned === true,
    timeOfDay: snapshot.timeOfDay,
    weather: snapshot.weather,
    activeTask: active ? { id: active.id, kind: active.spec.kind, progress: active.progress, message: active.message } : null,
    queuedTasks: queued,
    inventory: snapshot.inventory.map((item) => `${item.id}×${item.count}`),
    markedTargets: snapshot.markedTargets ?? [],
    capabilities: companion.capabilities,
  };
}

function missingMaterials(plan: BuildPlan, snapshot: WorldSnapshot | null): Record<string, number> {
  const have = new Map<string, number>();
  for (const item of snapshot?.inventory ?? []) have.set(item.id, (have.get(item.id) ?? 0) + item.count);
  const missing: Record<string, number> = {};
  for (const [itemId, count] of Object.entries(plan.requiredItems)) {
    const short = count - (have.get(itemId) ?? 0);
    if (short > 0) missing[itemId] = short;
  }
  return missing;
}

/** One horizontal layer as text rows (x across, z down), block ids abbreviated by a legend. */
function layerMap(plan: BuildPlan, y: number): { y: number; legend: Record<string, string>; rows: string[] } {
  const symbols = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
  const legend = new Map<string, string>();
  const width = Math.min(plan.size.x, 128);
  const depth = Math.min(plan.size.z, 128);
  const grid = Array.from({ length: depth }, () => Array.from({ length: width }, () => "."));
  const minX = Math.min(...plan.blocks.map((block) => block.position.x));
  const minY = Math.min(...plan.blocks.map((block) => block.position.y));
  const minZ = Math.min(...plan.blocks.map((block) => block.position.z));
  for (const block of plan.blocks) {
    if (block.position.y - minY !== y) continue;
    const x = block.position.x - minX;
    const z = block.position.z - minZ;
    if (x >= width || z >= depth) continue;
    let symbol = legend.get(block.blockId);
    if (!symbol) {
      symbol = symbols[legend.size] ?? "?";
      legend.set(block.blockId, symbol);
    }
    grid[z]![x] = symbol;
  }
  return { y, legend: Object.fromEntries([...legend].map(([id, symbol]) => [symbol, id])), rows: grid.map((row) => row.join("")) };
}

const itemIdSchema = z.string().trim().min(3).max(256).regex(
  /^[a-z0-9_.-]+:[a-z0-9/._-]+$/u,
  "Use a namespaced item id such as minecraft:iron_ingot; call mc_find_item first for a name",
);

export interface McpDependencies {
  service: ControlService;
  blueprints: BlueprintLibrary;
  chatChannel?: () => ChatLinkStatus;
  /** Called on every tool call so the Dashboard can show "AI connected". */
  onActivity?: (clientName?: string) => void;
}

export function createMinecraftMcpServer({ service, blueprints, chatChannel, onActivity }: McpDependencies): McpServer {
  const server = new McpServer({ name: "wayfellow", version: "0.6.0" }, { instructions: INSTRUCTIONS });
  const touch = () => onActivity?.(server.server.getClientVersion()?.name);

  server.registerTool("mc_status", {
    title: "Companion status",
    description: "Start here every time: who you are (profile; needsSetup=true means pick your own name with mc_set_profile), whether the game is connected, chatChannel status (whether player chat reaches an AI), health, food, position, current task, inventory summary and the events cursor for mc_wait_events.",
    inputSchema: {},
    annotations: READ_ONLY,
  }, async () => handleTool(async () => {
    touch();
    return success(statusView(service, chatChannel));
  }));

  server.registerTool("mc_observe", {
    title: "Observe the world",
    description: "Full game snapshot of the companion: every inventory slot, nearby entities, effects, equipment, mod state (machines, magic, backpacks), the home and marked targets.",
    inputSchema: {},
    annotations: READ_ONLY,
  }, async () => handleTool(async () => {
    touch();
    return success({ snapshot: service.snapshot() });
  }));

  server.registerTool("mc_wait_events", {
    title: "Wait for player chat and game events",
    description: `Long-poll for what happened since the cursor: player chat (only act on fromOwner=true with triggered!==false; handledLocally=true means already executed and confirmed locally), finished/failed tasks, deaths, advancements, marks, connection changes. Returns immediately when something is already waiting, otherwise waits up to waitSeconds (max ${MAX_EVENT_WAIT_SECONDS}). Pass the returned cursor next time. Call this in a loop to stay with the player.`,
    inputSchema: {
      cursor: z.number().int().min(0).optional().describe("Return events after this sequence; omit to get recent events."),
      waitSeconds: z.number().int().min(0).max(MAX_EVENT_WAIT_SECONDS).default(30),
    },
    annotations: READ_ONLY,
  }, async ({ cursor, waitSeconds }, { signal }) => handleTool(async () => {
    touch();
    const current = service.inboxSequence();
    // A cursor ahead of this process (the clock went back across a restart)
    // is stale: start from the recent events instead of waiting forever.
    const after = cursor === undefined || cursor > current ? Math.max(0, current - 20) : cursor;
    const events = await service.waitEvents(after, waitSeconds, signal);
    const next = events.at(-1)?.sequence ?? Math.max(after, service.inboxSequence());
    return success({ events, cursor: next, timedOut: events.length === 0 });
  }));

  server.registerTool("mc_say", {
    title: "Say something in game",
    description: "The companion speaks in game chat (max 256 characters). Talk like a friend playing along: short and natural.",
    inputSchema: { message: z.string().trim().min(1).max(256) },
    annotations: MUTATING,
  }, async ({ message }) => handleTool(async () => {
    touch();
    await service.say(message, "agent");
    return success({ sent: true });
  }));

  server.registerTool("mc_set_profile", {
    title: "Set your name, personality and look",
    description: "Choose who the companion is: a name shown above the NPC in game (max 32), a personality / speaking style you will keep (max 4000), and optionally a model folder name from mc_list_models (empty = default look). Call when mc_status says needsSetup, or when the player asks you to change.",
    inputSchema: {
      name: z.string().trim().min(1).max(32).optional(),
      persona: z.string().trim().max(4_000).optional(),
      model: z.string().trim().max(128).optional(),
    },
    annotations: MUTATING,
  }, async (input) => handleTool(async () => {
    touch();
    const profile = service.setProfile(input, "agent");
    return success({ profile }, `已设定：${profile.name}${profile.model ? `，模型 ${profile.model}` : ""}。`);
  }));

  server.registerTool("mc_list_models", {
    title: "List companion models",
    description: "Custom character models (Bedrock geo or YSM) the player put in config/wayfellow/models on the game computer. Use a name with mc_set_profile.model.",
    inputSchema: {},
    annotations: READ_ONLY,
  }, async () => handleTool(async () => {
    touch();
    const backend = service.backend();
    if (!backend?.listFiles || !backend.supportsFiles?.()) {
      return success({ models: [], note: "游戏未连接或模组版本不支持读取模型列表" });
    }
    const files = await backend.listFiles("models");
    return success({ models: files.map((file) => file.path) });
  }));

  server.registerTool("mc_do", {
    title: "Give the companion a task",
    description: "Queue one typed task and return at once (check with mc_task). spec.kind: follow, guard, move, explore, sleep, eat, fish, combat; gather, craft, smelt, provision-food, deliver, drop; store, retrieve, organize-storage, farm, ranch; modded machines inspect-machine, machine-collect, machine-feed, me-request, logistics-stock, logistics-request; magic inspect-magic, cast-spell; backpacks/equipment inspect-backpack, backpack-store, backpack-take, inspect-equipment, equip-curio, unequip-curio; build (prefer mc_build). spec.requestedBy is the player name. spec.priority=75 runs it before the current task.",
    inputSchema: { spec: taskSpecSchema },
    annotations: MUTATING,
  }, async ({ spec }) => handleTool(async () => {
    touch();
    const task = service.assignTask(spec as TaskSpec, "agent");
    return success({ task });
  }));

  server.registerTool("mc_task", {
    title: "Check or wait for a task",
    description: `Read a task's status, progress and error. With waitSeconds (max ${MAX_TASK_WAIT_SECONDS}) it waits for the task to finish; timedOut=true means it is still running. Omit taskId to list the recent tasks.`,
    inputSchema: {
      taskId: z.string().uuid().optional(),
      waitSeconds: z.number().int().min(0).max(MAX_TASK_WAIT_SECONDS).default(0),
    },
    annotations: READ_ONLY,
  }, async ({ taskId, waitSeconds }, { signal }) => handleTool(async () => {
    touch();
    if (!taskId) {
      return success({ tasks: service.listTasks().slice(0, 50).map((task) => taskRecordSchema.parse(task)) });
    }
    const task = await service.waitForTask(taskId, waitSeconds, signal);
    return success({ task, timedOut: !isTerminalTask(task) });
  }));

  server.registerTool("mc_retry_task", {
    title: "Retry a failed task",
    description: "Run a failed task again under the same id; builds and long jobs continue from their checkpoint. Fix the cause first (materials, path, tools).",
    inputSchema: { taskId: z.string().uuid() },
    annotations: { ...MUTATING, idempotentHint: true },
  }, async ({ taskId }) => handleTool(async () => {
    touch();
    return success({ task: service.retryTask(taskId) });
  }));

  server.registerTool("mc_cancel_task", {
    title: "Cancel a task",
    description: "Cancel one queued or running task. Use mc_stop to stop everything.",
    inputSchema: { taskId: z.string().uuid(), reason: z.string().trim().min(1).max(200).default("AI 取消") },
    annotations: DESTRUCTIVE,
  }, async ({ taskId, reason }) => handleTool(async () => {
    touch();
    return success({ task: service.cancelTask(taskId, reason) });
  }));

  server.registerTool("mc_stop", {
    title: "Stop everything",
    description: "Emergency stop: cancel every task and halt the companion.",
    inputSchema: {},
    annotations: DESTRUCTIVE,
  }, async () => handleTool(async () => {
    touch();
    await service.emergencyStop(false);
    return success({ stopped: true });
  }));

  server.registerTool("mc_control", {
    title: "Recall / follow / stay",
    description: "summon or recall the companion to the player, follow the player, or stay in place.",
    inputSchema: { action: companionActionSchema },
    annotations: MUTATING,
  }, async ({ action }) => handleTool(async () => {
    touch();
    const companion = await service.controlCompanion(action);
    return success({ stance: companion.snapshot.stance ?? null });
  }));

  // -- Recipes ---------------------------------------------------------------

  server.registerTool("mc_find_item", {
    title: "Find an item id",
    description: "Turn an item name (Chinese or English, or part of an id) into namespaced ids using the game's registries and language.",
    inputSchema: { query: z.string().trim().min(1).max(64), limit: z.number().int().min(1).max(100).default(20) },
    outputSchema: { result: recipeQueryResultSchema },
    annotations: READ_ONLY,
  }, async ({ query, limit }) => handleTool(async () => {
    touch();
    return success({ result: await service.queryRecipes({ kind: "find-item", query, limit }) });
  }));

  server.registerTool("mc_recipe_lookup", {
    title: "Look up recipes",
    description: "Recipes that make an item (role=output) or use it (role=input) in the running game, including KubeJS/datapack changes and JEI/EMI categories. Each recipe says whether the NPC, a machine or only the player can do it.",
    inputSchema: {
      itemId: itemIdSchema,
      role: z.enum(["output", "input"]).default("output"),
      limit: z.number().int().min(1).max(100).default(20),
      offset: z.number().int().min(0).max(100_000).default(0),
      includeViewer: z.boolean().default(true),
    },
    outputSchema: { result: recipeQueryResultSchema },
    annotations: READ_ONLY,
  }, async ({ itemId, role, limit, offset, includeViewer }) => handleTool(async () => {
    touch();
    return success({ result: await service.queryRecipes({ kind: "recipes", itemId, role, limit, offset, includeViewer }) });
  }));

  server.registerTool("mc_item_sources", {
    title: "Where an item drops",
    description: "Loot tables that drop an item: blocks, mobs, chests, fishing, archaeology.",
    inputSchema: { itemId: itemIdSchema, limit: z.number().int().min(1).max(100).default(30) },
    outputSchema: { result: recipeQueryResultSchema },
    annotations: READ_ONLY,
  }, async ({ itemId, limit }) => handleTool(async () => {
    touch();
    return success({ result: await service.queryRecipes({ kind: "sources", itemId, limit }) });
  }));

  server.registerTool("mc_acquisition_plan", {
    title: "Plan how to get an item",
    description: "Expand an item into a crafting tree from the companion's inventory: which recipe at each step, raw materials to gather, workstations, and steps only the player can do. Advisory; queue tasks yourself.",
    inputSchema: {
      itemId: itemIdSchema,
      count: z.number().int().min(1).max(100_000).default(1),
      maxDepth: z.number().int().min(0).max(16).default(8),
      maxQueries: z.number().int().min(1).max(1_000).default(200),
      useInventory: z.boolean().default(true),
    },
    annotations: READ_ONLY,
  }, async ({ itemId, count, maxDepth, maxQueries, useInventory }) => handleTool(async () => {
    touch();
    const plan = await service.planAcquisition(itemId, count, { maxDepth, maxQueries, useInventory });
    return success({ plan: plan as unknown as Record<string, unknown> });
  }));

  // -- Blueprints ------------------------------------------------------------

  server.registerTool("mc_list_blueprints", {
    title: "List blueprints",
    description: "Everything you can build: built-in templates, blueprints the player imported, and schematic files on the game computer (Create schematics .nbt, Litematica .litematic, WorldEdit/Sponge .schem) and on this machine. Filter with query.",
    inputSchema: { query: z.string().trim().max(120).default("") },
    annotations: READ_ONLY,
  }, async ({ query }) => handleTool(async () => {
    touch();
    return success(await blueprints.list(query) as unknown as Record<string, unknown>);
  }));

  server.registerTool("mc_inspect_blueprint", {
    title: "Inspect a blueprint",
    description: "Read a blueprint: size, block count, required materials, what the companion is still missing, and optionally one layer as a text map (layer=0 is the bottom).",
    inputSchema: {
      id: z.string().trim().min(1).max(600),
      layer: z.number().int().min(0).max(512).optional(),
    },
    annotations: READ_ONLY,
  }, async ({ id, layer }) => handleTool(async () => {
    touch();
    const plan = await blueprints.load(id);
    let snapshot: WorldSnapshot | null = null;
    try {
      snapshot = service.snapshot();
    } catch {
      snapshot = null;
    }
    return success({
      id,
      name: plan.name,
      format: plan.source,
      size: plan.size,
      blockCount: plan.blocks.length,
      requiredItems: plan.requiredItems,
      missing: missingMaterials(plan, snapshot),
      ...(layer === undefined ? {} : { layer: layerMap(plan, layer) }),
    });
  }));

  server.registerTool("mc_build", {
    title: "Build a blueprint",
    description: "Start building a blueprint (id from mc_list_blueprints). at = the corner (minimum x/y/z) where it goes; omit to build next to the companion. With at, y snaps to the ground unless exactY=true. materials: where blocks come from (auto = inventory, home chests and nearby; preferredBlockId swaps the main block). Returns a task; follow it with mc_task.",
    inputSchema: {
      id: z.string().trim().min(1).max(600),
      at: vec3Schema.optional(),
      exactY: z.boolean().default(false),
      requestedBy: z.string().trim().min(1).max(64).optional(),
      priority: z.number().int().min(0).max(100).optional(),
      materials: buildMaterialPreferenceSchema.optional(),
    },
    annotations: MUTATING,
  }, async ({ id, at, exactY, requestedBy, priority, materials }) => handleTool(async () => {
    touch();
    const plan = await blueprints.load(id);
    const player = requestedBy ?? service.companion()?.ownerName ?? "player";
    let spec: TaskSpec;
    if (at && exactY) {
      const placed = service.buildPlans.placedCopy(plan.id, { x: Math.floor(at.x), y: Math.floor(at.y), z: Math.floor(at.z) });
      spec = {
        kind: "build",
        planId: placed.id,
        placement: "plan-origin",
        requestedBy: player,
        ...(priority === undefined ? {} : { priority }),
        ...(materials ? { materialPreference: materials } : {}),
      } as TaskSpec;
    } else {
      spec = {
        kind: "build",
        planId: plan.id,
        placement: "companion",
        ...(at ? { placementAnchor: { x: Math.floor(at.x), y: Math.floor(at.y), z: Math.floor(at.z) } } : {}),
        requestedBy: player,
        ...(priority === undefined ? {} : { priority }),
        ...(materials ? { materialPreference: materials } : {}),
      } as TaskSpec;
    }
    const task = service.assignTask(taskSpecSchema.parse(spec), "agent");
    return success({ task, blueprint: { name: plan.name, size: plan.size, blockCount: plan.blocks.length } });
  }));

  return server;
}
