import { z } from "zod";

export const PROTOCOL_VERSION = 1 as const;
export const backendKindSchema = z.enum([
  "simulator",
  "neoforge-1.21.1",
]);
export type BackendKind = z.infer<typeof backendKindSchema>;

export const capabilitySchema = z.enum([
  "chat",
  "observe",
  "move",
  "follow",
  "combat",
  "gather",
  "craft",
  "smelt",
  "farm",
  "storage",
  "fish",
  "sleep",
  "build",
  "commands",
  "machines",
  "magic",
  "backpacks",
  "equipment",
]);
export type Capability = z.infer<typeof capabilitySchema>;

export const vec3Schema = z.object({
  x: z.number().finite(),
  y: z.number().finite(),
  z: z.number().finite(),
});
export type Vec3 = z.infer<typeof vec3Schema>;

/** Integer block-grid coordinates used by blueprints and protected bounds. */
export const blockVec3Schema = z.object({
  x: z.number().int(),
  y: z.number().int(),
  z: z.number().int(),
}).strict();

const buildSizeSchema = z.object({
  x: z.number().int().positive(),
  y: z.number().int().positive(),
  z: z.number().int().positive(),
}).strict();

export const inventoryItemSchema = z.object({
  id: z.string().min(1),
  displayName: z.string().min(1),
  count: z.number().int().nonnegative(),
  slot: z.number().int().nonnegative(),
  slotType: z.enum(["backpack", "main_hand", "off_hand", "head", "chest", "legs", "feet"]).optional(),
  damage: z.number().int().nonnegative().optional(),
  maxDamage: z.number().int().nonnegative().optional(),
  remainingDurability: z.number().int().nonnegative().optional(),
  customName: z.boolean().optional(),
  foil: z.boolean().optional(),
  enchantable: z.boolean().optional(),
  tags: z.array(z.string().min(1)).max(64).optional(),
  enchantments: z.array(z.object({
    id: z.string().min(1),
    level: z.number().int().positive(),
    curse: z.boolean(),
  })).optional(),
  nbtSummary: z.string().max(2048).optional(),
});
export type InventoryItem = z.infer<typeof inventoryItemSchema>;

export const itemTransactionSchema = z.object({
  sequence: z.number().int().positive(),
  gameTime: z.number().int().nonnegative(),
  taskId: z.string().max(160).optional(),
  action: z.string().min(1).max(160),
  itemId: z.string().min(1).max(160),
  delta: z.number().int().refine((value) => value !== 0, "delta must not be zero"),
  balanceAfter: z.number().int().nonnegative(),
});
export type ItemTransaction = z.infer<typeof itemTransactionSchema>;

export const mobEffectSnapshotSchema = z.object({
  id: z.string().min(1),
  amplifier: z.number().int().nonnegative(),
  duration: z.number().int(),
  ambient: z.boolean(),
});
export type MobEffectSnapshot = z.infer<typeof mobEffectSnapshotSchema>;

export const homeStateSchema = z.object({
  dimension: z.string().min(1),
  position: vec3Schema,
  temporary: z.boolean(),
  bounds: z.object({ min: vec3Schema, max: vec3Schema }).optional(),
  coreRadius: z.number().int().min(1).max(64).default(24),
  boundarySource: z.enum(["blueprint", "enclosed-scan", "manual", "radius-fallback"]).default("radius-fallback"),
  confidence: z.number().min(0).max(1).default(0),
});
export type HomeState = z.infer<typeof homeStateSchema>;

export const miningStateSchema = z.object({
  phase: z.enum(["preflight", "seek-cave", "waiting-entry", "descending", "branching", "vein", "returning"]),
  itemId: z.string().min(1),
  targetY: z.number().int(),
  staircaseStep: z.number().int().nonnegative(),
  branchIndex: z.number().int().nonnegative(),
  branchProgress: z.number().int().nonnegative(),
  regionIndex: z.number().int().nonnegative(),
  brokenBlocks: z.number().int().nonnegative(),
  placedTorches: z.number().int().nonnegative(),
  entrance: vec3Schema.optional(),
  lastSafeStand: vec3Schema.optional(),
});
export type MiningState = z.infer<typeof miningStateSchema>;

export const observedFacilitySchema = z.object({
  type: z.enum([
    "home",
    "storage",
    "workstation",
    "farm",
    "ranch",
    "mine",
    "build",
    "dragon-landing",
    "portal",
    "redstone",
    "other",
  ]),
  name: z.string().trim().min(1).max(120),
  position: vec3Schema,
  bounds: z.object({ min: vec3Schema, max: vec3Schema }).optional(),
  tags: z.array(z.string().trim().min(1).max(64)).max(32).default([]),
  owner: z.string().trim().min(1).max(64).optional(),
  properties: z.record(z.string().trim().min(1).max(64), z.unknown()).refine(
    (value) => Object.keys(value).length <= 64,
    "At most 64 metadata fields",
  ).default({}),
});
export type ObservedFacility = z.infer<typeof observedFacilitySchema>;

export const npcTaskQueueEntrySchema = z.object({
  id: z.string().min(1),
  kind: z.string().min(1),
  phase: z.enum(["active", "paused"]),
  priority: z.number().int().min(0).max(1000),
  progress: z.number().min(0).max(1),
  pauseReason: z.string().max(500).optional(),
});
export type NpcTaskQueueEntry = z.infer<typeof npcTaskQueueEntrySchema>;

export const nearbyEntitySchema = z.object({
  id: z.string().min(1),
  type: z.string().min(1),
  name: z.string().min(1),
  position: vec3Schema,
  distance: z.number().nonnegative(),
  health: z.number().nonnegative().nullable().default(null),
  disposition: z.enum(["owner", "ally", "neutral", "hostile", "unknown"]),
});
export type NearbyEntity = z.infer<typeof nearbyEntitySchema>;

export const MAX_MARKED_TARGETS = 16;

/**
 * A block or entity the player pointed at with the companion key. The client
 * keeps at most MAX_MARKED_TARGETS marks; facts are short readable lines and
 * details the structured data (container summary, block state, entity health).
 */
export const markedTargetSchema = z.object({
  id: z.string().min(1).max(32),
  index: z.number().int().min(1).max(9_999),
  kind: z.enum(["block", "entity"]),
  label: z.string().min(1).max(120),
  typeId: z.string().min(1).max(256),
  dimension: z.string().min(1).max(256),
  position: vec3Schema,
  blockPosition: z.object({ x: z.number().int(), y: z.number().int(), z: z.number().int() }).optional(),
  face: z.enum(["up", "down", "north", "south", "east", "west"]).optional(),
  entityUuid: z.string().uuid().optional(),
  distance: z.number().finite().nonnegative().optional(),
  present: z.boolean().default(true),
  markedAt: z.string().datetime(),
  facts: z.array(z.string().max(240)).max(24).default([]),
  details: z.record(z.string().max(64), z.unknown()).refine(
    (value) => Object.keys(value).length <= 48,
    "At most 48 detail fields",
  ).default({}),
  note: z.string().max(200).optional(),
});
export type MarkedTarget = z.infer<typeof markedTargetSchema>;

export const worldSnapshotSchema = z.object({
  sequence: z.number().int().nonnegative(),
  capturedAt: z.string().datetime(),
  worldId: z.string().min(1),
  dimension: z.string().min(1),
  position: vec3Schema,
  ownerPosition: vec3Schema.optional(),
  ownerDistance: z.number().finite().nonnegative().optional(),
  yaw: z.number().finite(),
  pitch: z.number().finite(),
  health: z.number().min(0),
  maxHealth: z.number().positive(),
  food: z.number().min(0),
  maxFood: z.number().positive().optional(),
  saturation: z.number().min(0).optional(),
  exhaustion: z.number().min(0).optional(),
  materialMode: z.enum(["survival", "creative"]).optional(),
  naturalRegenerationEnabled: z.boolean().optional(),
  canNaturalRegenerate: z.boolean().optional(),
  automaticEating: z.boolean().optional(),
  managedEating: z.boolean().optional(),
  usingItem: z.boolean().optional(),
  air: z.number().min(0),
  maxAir: z.number().positive().optional(),
  armor: z.number().min(0).optional(),
  absorption: z.number().min(0).optional(),
  gameMode: z.enum(["survival", "creative", "adventure", "spectator"]),
  timeOfDay: z.number().int().nonnegative(),
  weather: z.enum(["clear", "rain", "thunder"]),
  inventory: z.array(inventoryItemSchema),
  // Accessories the companion wears in its Curios slots (NeoForge with Curios only).
  curios: z.array(z.object({
    slot: z.string().min(1).max(64),
    index: z.number().int().nonnegative(),
    id: z.string().min(1),
    displayName: z.string().min(1),
    count: z.number().int().nonnegative(),
  })).max(64).optional(),
  recentItemTransactions: z.array(itemTransactionSchema).max(64).optional(),
  effects: z.array(mobEffectSnapshotSchema).optional(),
  nearbyEntities: z.array(nearbyEntitySchema),
  status: z.string(),
  clientUiState: z.enum(["gameplay", "chat", "pause", "death", "other"]).optional(),
  npcEntityUuid: z.string().uuid().optional(),
  npcDowned: z.boolean().optional(),
  stance: z.enum(["follow", "stay", "guard", "work"]).optional(),
  activeTaskId: z.string().optional(),
  activeTaskKind: z.string().optional(),
  activeTaskProgress: z.number().min(0).max(1).optional(),
  pausedTaskCount: z.number().int().nonnegative().optional(),
  activeTaskPriority: z.number().int().min(0).max(1000).optional(),
  taskSchedulerLifecycle: z.enum(["idle", "running", "downed"]).optional(),
  taskQueue: z.array(npcTaskQueueEntrySchema).max(128).optional(),
  miningState: miningStateSchema.optional(),
  homeState: homeStateSchema.optional(),
  observedFacilities: z.array(observedFacilitySchema).max(64).optional(),
  // Targets the player marked with the companion key; newest last. Malformed
  // marks are dropped instead of rejecting the whole snapshot.
  markedTargets: z.array(markedTargetSchema).max(MAX_MARKED_TARGETS).optional().catch(undefined),
});
export type WorldSnapshot = z.infer<typeof worldSnapshotSchema>;

export const permissionProfileSchema = z.object({
  mode: z.enum(["survival", "recovery", "convenience"]),
  allowCommands: z.boolean(),
  allowPvp: z.boolean(),
  allowBreakingContainers: z.boolean(),
  requireBuildConfirmation: z.boolean(),
});
export type PermissionProfile = z.infer<typeof permissionProfileSchema>;

const playerReferenceSchema = z.string().trim().min(1).max(64);
const resourceLocationSchema = z.string().trim().min(1).max(256).regex(
  /^[a-z0-9_.-]+:[a-z0-9/._-]+$/u,
  "Expected a namespaced Minecraft resource identifier",
);
const resourceSelectorSchema = z.string().trim().min(1).max(257).refine(
  (value) => resourceLocationSchema.safeParse(value.startsWith("#") ? value.slice(1) : value).success,
  "Expected a Minecraft resource identifier or #tag",
);

export const companionActionSchema = z.enum(["summon", "recall", "follow", "stay"]);
export type CompanionAction = z.infer<typeof companionActionSchema>;

export const buildMaterialPreferenceSchema = z.object({
  source: z.enum(["auto", "inventory", "home", "nearby"]).default("auto"),
  preferredBlockId: resourceLocationSchema.optional(),
  allowMixed: z.boolean().default(false),
});
export type BuildMaterialPreference = z.infer<typeof buildMaterialPreferenceSchema>;

export const compoundPlacementZoneSchema = z.enum(["residential", "production", "industrial"]);
export type CompoundPlacementZone = z.infer<typeof compoundPlacementZoneSchema>;

const compoundProtectedBoundsSchema = z.object({
  min: blockVec3Schema,
  max: blockVec3Schema,
}).strict().superRefine((bounds, context) => {
  for (const axis of ["x", "y", "z"] as const) {
    if (bounds.min[axis] <= bounds.max[axis]) continue;
    context.addIssue({
      code: "custom",
      message: `protected bounds min.${axis} must not exceed max.${axis}`,
      path: ["max", axis],
    });
  }
});

/**
 * A bounded home-compound placement contract shared by the control service and
 * Forge. Distances are the shortest horizontal gap between the remembered
 * house bounds and the complete blueprint bounds, never the NPC/request point.
 */
export const compoundPlacementSchema = z.object({
  zone: compoundPlacementZoneSchema,
  minDistance: z.number().int().min(0).max(128),
  maxDistance: z.number().int().min(1).max(128),
  facilityClearance: z.number().int().min(12).max(32).default(12),
  terrainPreparation: z.enum(["none", "light"]).default("light"),
  protectedBounds: z.array(compoundProtectedBoundsSchema).max(64).default([]),
}).strict().refine((value) => value.maxDistance >= value.minDistance, {
  message: "maxDistance must be greater than or equal to minDistance",
  path: ["maxDistance"],
});
export type CompoundPlacement = z.infer<typeof compoundPlacementSchema>;

const taskBase = {
  requestedBy: z.string().trim().min(1).max(64).default("user"),
  note: z.string().max(500).optional(),
  priority: z.number().int().min(0).max(1000).optional(),
};

export const MIN_NAVIGATION_ARRIVAL_TOLERANCE = 0.5;

/** Largest item count one task may ask for (gather, store, retrieve, deliver, drop). */
export const MAX_ITEM_COUNT = 16_384;

export const taskSpecSchema = z.discriminatedUnion("kind", [
  z.object({ ...taskBase, kind: z.literal("follow"), player: playerReferenceSchema, distance: z.number().min(1).max(32).default(3) }),
  z.object({ ...taskBase, kind: z.literal("guard"), player: playerReferenceSchema, radius: z.number().min(2).max(128).default(12) }),
  z.object({
    ...taskBase,
    kind: z.literal("move"),
    target: vec3Schema,
    // Legacy 0.1-0.49 values remain valid on the wire. Game bridges clamp
    // them to MIN_NAVIGATION_ARRIVAL_TOLERANCE while new planners emit 0.5.
    arrivalTolerance: z.number().min(0.1).max(2).optional(),
    // Relative walking is measured on X/Z so ordinary terrain height changes
    // cannot turn an exact horizontal request into an unreachable 3D target.
    arrivalMetric: z.enum(["three-dimensional", "horizontal"]).optional(),
    // Bound by the control plane when the task is accepted.  The Forge NPC
    // pauses instead of reinterpreting coordinates after a portal transfer.
    dimension: z.string().trim().min(1).max(128).optional(),
  }),
  z.object({
    ...taskBase,
    kind: z.literal("gather"),
    itemId: resourceSelectorSchema,
    count: z.number().int().min(1).max(MAX_ITEM_COUNT),
    countMode: z.enum(["acquire", "inventory-total"]).optional(),
    movement: z.enum(["auto", "walk"]).optional(),
  }),
  z.object({
    ...taskBase,
    kind: z.literal("craft"),
    itemId: resourceLocationSchema,
    count: z.number().int().min(1).max(4096),
    deliverTo: playerReferenceSchema.optional(),
    placeAtHome: z.boolean().optional(),
  }),
  z.object({ ...taskBase, kind: z.literal("smelt"), itemId: resourceLocationSchema, count: z.number().int().min(1).max(4096) }),
  z.object({
    ...taskBase,
    kind: z.literal("farm"),
    cropId: resourceLocationSchema,
    action: z.enum(["plant", "harvest", "cycle"]),
    radius: z.number().min(1).max(96).default(12),
    // Macro farm steps inherit the build anchor so a resumed task can return
    // to the recorded facility instead of searching around the NPC's owner.
    placementAnchor: vec3Schema.optional(),
    // A resolved Forge build origin is authoritative for the immediately
    // following farm step and must not be replaced by an older facility record.
    lockPlacementAnchor: z.boolean().optional(),
  }),
  z.object({ ...taskBase, kind: z.literal("store"), itemId: resourceSelectorSchema.optional(), count: z.number().int().min(1).max(MAX_ITEM_COUNT).optional() }),
  z.object({ ...taskBase, kind: z.literal("retrieve"), itemId: resourceSelectorSchema, count: z.number().int().min(1).max(MAX_ITEM_COUNT) }),
  z.object({ ...taskBase, kind: z.literal("organize-storage"), radius: z.number().int().min(8).max(96).default(24) }),
  z.object({ ...taskBase, kind: z.literal("deliver"), itemId: resourceSelectorSchema, count: z.number().int().min(1).max(MAX_ITEM_COUNT), player: playerReferenceSchema }),
  z.object({ ...taskBase, kind: z.literal("eat"), itemId: resourceSelectorSchema.optional(), count: z.number().int().min(1).max(64).default(1) }),
  z.object({
    ...taskBase,
    kind: z.literal("provision-food"),
    count: z.number().int().min(1).max(256).default(8),
    source: z.enum(["auto", "forage", "hunt"]).default("auto"),
    foodCategory: z.enum(["any", "meat", "plant"]).default("any"),
    destination: z.enum(["backpack", "player", "home-storage"]).default("backpack"),
    player: playerReferenceSchema.optional(),
    farmAnchor: vec3Schema.optional(),
  }),
  z.object({
    ...taskBase,
    kind: z.literal("ranch"),
    action: z.enum(["establish", "breed", "cull"]).default("establish"),
    animalType: z.enum(["any", "minecraft:pig", "minecraft:cow", "minecraft:sheep"]).default("any"),
    count: z.number().int().min(2).max(24).default(2),
    radius: z.number().int().min(16).max(512).default(128),
    // A remembered pen is authoritative across task/process restarts. Forge
    // searches for the real gate around this anchor and still validates the
    // closed fence before moving any animal.
    penAnchor: vec3Schema.optional(),
    fixtureTag: z.string().regex(/^[A-Za-z][A-Za-z0-9_]{0,47}$/).optional(),
  }),
  z.object({ ...taskBase, kind: z.literal("drop"), itemId: resourceSelectorSchema, count: z.number().int().min(1).max(MAX_ITEM_COUNT), player: playerReferenceSchema.optional() }),
  z.object({ ...taskBase, kind: z.literal("fish"), count: z.number().int().min(1).max(256).default(1), radius: z.number().int().min(4).max(96).default(24) }),
  z.object({ ...taskBase, kind: z.literal("sleep"), radius: z.number().int().min(4).max(96).default(32) }),
  z.object({ ...taskBase, kind: z.literal("explore"), radius: z.number().min(8).max(8192), direction: z.enum(["north", "south", "east", "west", "any"]).default("any") }),
  z.object({
    ...taskBase,
    kind: z.literal("combat"),
    targetType: z.union([z.literal("hostile"), resourceLocationSchema]),
    maxDistance: z.number().min(2).max(64).default(24),
    // Iron's Spells / Ars Nouveau: "full" (default when the NPC carries spell books) casts
    // heals, buffs and attack spells; "support" only heals and buffs; "off" fights with melee only.
    useSpells: z.enum(["off", "support", "full"]).optional(),
    // Single-use scrolls are spent in combat only when this is true.
    useScrolls: z.boolean().optional(),
  }),
  z.object({
    ...taskBase,
    kind: z.literal("inspect-machine"),
    position: vec3Schema.optional(),
    radius: z.number().int().min(1).max(16).default(8),
  }),
  z.object({
    ...taskBase,
    kind: z.literal("machine-collect"),
    position: vec3Schema.optional(),
    radius: z.number().int().min(1).max(16).default(8),
    itemId: resourceSelectorSchema.optional(),
    count: z.number().int().min(1).max(4096).default(64),
    waitSeconds: z.number().int().min(0).max(300).default(0),
    includeDrops: z.boolean().default(true),
  }),
  z.object({
    ...taskBase,
    kind: z.literal("machine-feed"),
    position: vec3Schema.optional(),
    radius: z.number().int().min(1).max(16).default(8),
    itemId: resourceSelectorSchema,
    count: z.number().int().min(1).max(4096).default(64),
  }),
  z.object({
    ...taskBase,
    kind: z.literal("me-request"),
    position: vec3Schema.optional(),
    radius: z.number().int().min(1).max(16).default(8),
    itemId: resourceSelectorSchema,
    count: z.number().int().min(1).max(4096),
    craft: z.boolean().default(true),
    waitSeconds: z.number().int().min(0).max(300).default(300),
  }),
  // Create 6 logistics: read what a Stock Ticker's network holds (optionally one item).
  z.object({
    ...taskBase,
    kind: z.literal("logistics-stock"),
    position: vec3Schema.optional(),
    radius: z.number().int().min(1).max(16).default(8),
    itemId: resourceSelectorSchema.optional(),
  }),
  // Create 6 logistics: order through a Stock Ticker like a player at a Stock Keeper and open the
  // packages that arrive. address defaults to the last address typed at that ticker.
  z.object({
    ...taskBase,
    kind: z.literal("logistics-request"),
    position: vec3Schema.optional(),
    radius: z.number().int().min(1).max(16).default(8),
    itemId: resourceSelectorSchema,
    count: z.number().int().min(1).max(4096),
    address: z.string().trim().min(1).max(64).optional(),
    waitSeconds: z.number().int().min(0).max(300).default(300),
  }),
  z.object({ ...taskBase, kind: z.literal("inspect-magic") }),
  z.object({
    ...taskBase,
    kind: z.literal("cast-spell"),
    // A spell id ("irons_spellbooks:fireball"), its display name, or an Ars Nouveau book slot ("ars_nouveau:slot2").
    spellId: z.string().trim().min(1).max(256),
    mod: z.string().trim().min(1).max(64).optional(),
    targetEntityId: z.string().uuid().optional(),
    position: vec3Schema.optional(),
    target: z.enum(["self", "hostile"]).optional(),
    maxDistance: z.number().min(4).max(64).default(24),
    repeat: z.number().int().min(1).max(10).default(1),
  }),
  z.object({ ...taskBase, kind: z.literal("inspect-backpack"), owner: z.boolean().default(false) }),
  z.object({
    ...taskBase,
    kind: z.literal("backpack-store"),
    itemId: resourceSelectorSchema.optional(),
    count: z.number().int().min(1).max(4096).optional(),
    backpackSlot: z.number().int().min(0).max(63).optional(),
  }),
  z.object({
    ...taskBase,
    kind: z.literal("backpack-take"),
    itemId: resourceSelectorSchema,
    count: z.number().int().min(1).max(4096).default(64),
    backpackSlot: z.number().int().min(0).max(63).optional(),
  }),
  z.object({ ...taskBase, kind: z.literal("inspect-equipment") }),
  z.object({
    ...taskBase,
    kind: z.literal("equip-curio"),
    itemId: resourceSelectorSchema,
    // Curios slot id such as "ring", "necklace", "belt"; any slot that accepts the item when omitted.
    slot: z.string().trim().min(1).max(64).optional(),
  }),
  z.object({
    ...taskBase,
    kind: z.literal("unequip-curio"),
    itemId: resourceSelectorSchema.optional(),
    slot: z.string().trim().min(1).max(64).optional(),
    index: z.number().int().min(0).max(63).optional(),
  }),
  z.object({
    ...taskBase,
    kind: z.literal("build"),
    planId: z.string().trim().min(1).max(128),
    placement: z.enum(["plan-origin", "companion"]).optional(),
    offset: vec3Schema.optional(),
    placementAnchor: vec3Schema.optional(),
    homeBounds: z.object({ min: vec3Schema, max: vec3Schema }).optional(),
    sitePolicy: z.enum(["default", "outdoor", "home-compound"]).optional(),
    compoundPlacement: compoundPlacementSchema.optional(),
    materialPreference: buildMaterialPreferenceSchema.optional(),
  }),
]);
export type TaskSpec = z.infer<typeof taskSpecSchema>;


export const skillSourceSchema = z.object({
  kind: z.enum(["built-in", "learned", "external"]).default("learned"),
  author: z.string().trim().min(1).max(120).optional(),
  license: z.string().trim().min(1).max(80).optional(),
  url: z.string().url().max(2_048).optional(),
}).superRefine((source, context) => {
  if (source.kind === "external" && (!source.author || !source.license || !source.url)) {
    context.addIssue({
      code: "custom",
      message: "External skills require author, license, and source URL",
    });
  }
});
export type SkillSource = z.infer<typeof skillSourceSchema>;

export const taskStatusSchema = z.enum([
  "queued",
  "running",
  "paused",
  "succeeded",
  "failed",
  "cancelled",
]);
export type TaskStatus = z.infer<typeof taskStatusSchema>;

/**
 * Optional, source-backed progress facts for a task.
 *
 * `progress` on a macro is the progress of the whole macro. These fields keep
 * the current child step separate so consumers never multiply the parent
 * percentage by an item target and present that estimate as an observed count.
 * Count fields are deliberately optional: producers must omit facts they did
 * not directly observe.
 */
export const taskProgressDetailsSchema = z.object({
  currentStepIndex: z.number().int().nonnegative().optional(),
  currentStepKind: z.enum([
    "follow",
    "guard",
    "move",
    "gather",
    "craft",
    "smelt",
    "farm",
    "store",
    "retrieve",
    "organize-storage",
    "deliver",
    "eat",
    "provision-food",
    "ranch",
    "drop",
    "fish",
    "sleep",
    "explore",
    "combat",
    "build",
    "inspect-machine",
    "machine-collect",
    "machine-feed",
    "me-request",
    "logistics-stock",
    "logistics-request",
    "inspect-magic",
    "cast-spell",
    "inspect-backpack",
    "backpack-store",
    "backpack-take",
    "inspect-equipment",
    "equip-curio",
    "unequip-curio",
  ]).optional(),
  stepProgress: z.number().min(0).max(1).optional(),
  completedCount: z.number().int().nonnegative().optional(),
  targetCount: z.number().int().positive().optional(),
  retainedCount: z.number().int().nonnegative().optional(),
  // Forge may move a companion-relative blueprint to a safe outdoor site.
  // Reporting the actual origin keeps later macro steps on that same facility.
  resolvedPlacementAnchor: vec3Schema.optional(),
});
export type TaskProgressDetails = z.infer<typeof taskProgressDetailsSchema>;

export const taskRecordSchema = z.object({
  id: z.string().uuid(),
  companionId: z.string().min(1),
  spec: taskSpecSchema,
  status: taskStatusSchema,
  progress: z.number().min(0).max(1),
  message: z.string(),
  createdAt: z.string().datetime(),
  startedAt: z.string().datetime().nullable(),
  finishedAt: z.string().datetime().nullable(),
  error: z.object({
    code: z.string(),
    message: z.string(),
    retryable: z.boolean(),
    suggestedRecovery: z.string().optional(),
  }).nullable(),
}).extend(taskProgressDetailsSchema.shape);
export type TaskRecord = z.infer<typeof taskRecordSchema>;

export const companionSchema = z.object({
  id: z.string().min(1),
  name: z.string().min(1),
  backend: backendKindSchema,
  gameVersion: z.string().min(1),
  loader: z.string().min(1),
  bridgeVersion: z.string().min(1).max(64).optional(),
  connected: z.boolean(),
  capabilities: z.array(capabilitySchema),
  activeTaskId: z.string().uuid().nullable(),
  snapshot: worldSnapshotSchema,
  embodiment: z.enum(["simulation", "in-world-npc"]).optional(),
  ownerName: z.string().min(1).nullable().optional(),
  entityUuid: z.string().uuid().nullable().optional(),
});
export type Companion = z.infer<typeof companionSchema>;

// ---------------------------------------------------------------------------
// The one companion's identity. The connected AI agent chooses it (name,
// personality, look) through mc_set_profile; the player does not fill forms.
// ---------------------------------------------------------------------------

export const companionProfileSchema = z.object({
  name: z.string().trim().min(1).max(32),
  /** Who the companion is and how it talks, written by the agent. */
  persona: z.string().trim().max(4_000).default(""),
  /** Model folder name under config/wayfellow/models; empty = default look. */
  model: z.string().trim().max(128).default(""),
  /** "agent" once an AI agent set it; "default" before that. */
  setBy: z.enum(["default", "agent", "dashboard"]).default("default"),
  updatedAt: z.string().datetime(),
});
export type CompanionProfile = z.infer<typeof companionProfileSchema>;

export const companionProfileDraftSchema = z.object({
  name: z.string().trim().min(1).max(32).optional(),
  persona: z.string().trim().max(4_000).optional(),
  model: z.string().trim().max(128).optional(),
});
export type CompanionProfileDraft = z.infer<typeof companionProfileDraftSchema>;

/**
 * Optional "wake" endpoint: an OpenAI-compatible chat completions URL that is
 * called when the player talks in game, so an agent that is not already
 * looping on mc_wait_events still answers. Works with Hermes' API server and
 * any other OpenAI-compatible agent gateway. The key never leaves the server.
 */
export const wakeSettingsSchema = z.object({
  enabled: z.boolean(),
  url: z.string().max(512),
  model: z.string().max(128),
  hasApiKey: z.boolean(),
  updatedAt: z.string().datetime().nullable(),
});
export type WakeSettings = z.infer<typeof wakeSettingsSchema>;

export const wakeSettingsDraftSchema = z.object({
  enabled: z.boolean().optional(),
  url: z.string().trim().max(512).optional(),
  model: z.string().trim().max(128).optional(),
  /** Omit to keep the stored key; empty string removes it. */
  apiKey: z.string().max(4_096).optional(),
});
export type WakeSettingsDraft = z.infer<typeof wakeSettingsDraftSchema>;

export const chatTriggerModeSchema = z.enum(["all", "mention", "prefix", "nearby"]);
export type ChatTriggerMode = z.infer<typeof chatTriggerModeSchema>;

export const chatLocalCommandsModeSchema = z.enum(["always", "offline-only", "off"]);
export type ChatLocalCommandsMode = z.infer<typeof chatLocalCommandsModeSchema>;

export const chatControlSettingsSchema = z.object({
  triggerMode: chatTriggerModeSchema.default("all"),
  nearbyRadius: z.number().int().min(2).max(128).default(16),
  localCommands: chatLocalCommandsModeSchema.default("always"),
  updatedAt: z.string().datetime().nullable().default(null),
});
export type ChatControlSettings = z.infer<typeof chatControlSettingsSchema>;

export const chatControlSettingsDraftSchema = z.object({
  triggerMode: chatTriggerModeSchema.optional(),
  nearbyRadius: z.number().int().min(2).max(128).optional(),
  localCommands: chatLocalCommandsModeSchema.optional(),
});
export type ChatControlSettingsDraft = z.infer<typeof chatControlSettingsDraftSchema>;

export const chatLinkModeSchema = z.enum(["ai-both", "ai-wake", "ai-polling", "local-only", "disconnected"]);
export type ChatLinkMode = z.infer<typeof chatLinkModeSchema>;

export const chatLinkStatusSchema = z.object({
  mode: chatLinkModeSchema,
  aiConnected: z.boolean(),
  wakeConfigured: z.boolean(),
  eventPolling: z.boolean(),
  activeEventWaiters: z.number().int().nonnegative(),
  lastEventPollAt: z.string().datetime().nullable(),
  localCommands: chatLocalCommandsModeSchema,
  triggerMode: chatTriggerModeSchema,
  warning: z.string().nullable(),
});
export type ChatLinkStatus = z.infer<typeof chatLinkStatusSchema>;

const buildPropertiesSchema = z.record(
  z.string().trim().min(1).max(64),
  z.string().max(256),
).refine((properties) => Object.keys(properties).length <= 32, "A block may have at most 32 properties");

export const buildBlockSchema = z.object({
  position: blockVec3Schema,
  blockId: resourceLocationSchema,
  properties: buildPropertiesSchema.default({}),
});
export type BuildBlock = z.infer<typeof buildBlockSchema>;

export const buildSourceSchema = z.enum([
  "json",
  "schem",
  "litematic",
  "nbt",
  "pixel-art",
  "reference-image",
  "demo",
]);
export type BuildSource = z.infer<typeof buildSourceSchema>;

export const buildPlanDraftSchema = z.object({
  name: z.string().min(1).max(120),
  source: buildSourceSchema,
  origin: blockVec3Schema,
  blocks: z.array(buildBlockSchema).min(1).max(250_000),
});
export type BuildPlanDraft = z.infer<typeof buildPlanDraftSchema>;

export const buildImportSourceSchema = z.enum([
  "json",
  "schem",
  "litematic",
  "nbt",
  "pixel-art",
  "reference-image",
]);
export type BuildImportSource = z.infer<typeof buildImportSourceSchema>;

export const buildImageOptionsSchema = z.object({
  plane: z.enum(["xy", "xz"]).default("xy"),
  maxWidth: z.number().int().min(1).max(512).default(128),
  maxHeight: z.number().int().min(1).max(512).default(128),
  alphaThreshold: z.number().int().min(0).max(255).default(16),
  palette: z.record(z.string().min(1), z.string().regex(/^#[0-9a-fA-F]{6}$/)).optional(),
});
export type BuildImageOptions = z.infer<typeof buildImageOptionsSchema>;

export const buildImportRequestSchema = z.object({
  name: z.string().trim().min(1).max(120),
  source: buildImportSourceSchema,
  origin: blockVec3Schema,
  fileName: z.string().trim().min(1).max(260).optional(),
  filePath: z.string().trim().min(1).max(4096).optional(),
  dataBase64: z.string().min(1).max(64 * 1024 * 1024).optional(),
  includeAir: z.boolean().default(false),
  image: buildImageOptionsSchema.default({
    plane: "xy",
    maxWidth: 128,
    maxHeight: 128,
    alphaThreshold: 16,
  }),
});
export type BuildImportRequest = z.infer<typeof buildImportRequestSchema>;

/** Provenance and the complete privilege inventory for a data-only build plan. */
export const buildContentManifestSchema = z.object({
  version: z.string().trim().regex(/^\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?$/),
  source: skillSourceSchema,
  permissions: z.object({
    network: z.literal("none"),
    fileAccess: z.literal("none"),
    systemCommands: z.literal(false),
    commandBlocks: z.literal(false),
    blockEntityNbt: z.literal(false),
  }),
  sha256: z.string().regex(/^[0-9a-f]{64}$/),
});
export type BuildContentManifest = z.infer<typeof buildContentManifestSchema>;

export const buildPlanSchema = z.object({
  id: z.string().uuid(),
  name: z.string().min(1),
  source: buildSourceSchema,
  origin: blockVec3Schema,
  size: buildSizeSchema,
  blocks: z.array(buildBlockSchema).max(250_000),
  requiredItems: z.record(z.string(), z.number().int().nonnegative()),
  confirmed: z.boolean(),
  builtIn: z.boolean().default(false),
  manifest: buildContentManifestSchema,
  createdAt: z.string().datetime(),
});
export type BuildPlan = z.infer<typeof buildPlanSchema>;

export const eventSchema = z.object({
  id: z.string().uuid(),
  type: z.enum(["system", "chat", "task", "connection", "warning"]),
  at: z.string().datetime(),
  companionId: z.string().nullable(),
  message: z.string(),
  data: z.record(z.string(), z.unknown()).optional(),
});
export type CompanionEvent = z.infer<typeof eventSchema>;

export const chatMessageSchema = z.object({
  sequence: z.number().int().positive(),
  at: z.string().datetime(),
  companionId: z.string().min(1),
  sender: z.string().min(1).max(64),
  message: z.string().min(1).max(256),
});
export type ChatMessage = z.infer<typeof chatMessageSchema>;

export const gameEventSchema = z.object({
  type: z.literal("game-event"),
  companionId: z.string().min(1).max(128),
  messageId: z.string().uuid(),
  /** mark = the player marked a block or entity and asked to tell the AI right away. */
  kind: z.enum(["death", "advancement", "respawn", "mark"]),
  playerName: z.string().trim().min(1).max(64),
  message: z.string().trim().min(1).max(512),
  translationKey: z.string().max(160).optional(),
  at: z.string().datetime(),
});
export type GameEvent = z.infer<typeof gameEventSchema>;

// ---------------------------------------------------------------------------
// Recipe and item-acquisition queries.
//
// The game side answers from the server RecipeManager (authoritative: it
// already contains datapack and KubeJS changes), server loot tables, and, when
// installed on the client, the JEI or EMI recipe viewer. Results are bounded so
// a large modpack can never produce an unbounded bridge message.
// ---------------------------------------------------------------------------

export const RECIPE_QUERY_MAX_LIMIT = 100;

export const recipeQuerySchema = z.discriminatedUnion("kind", [
  z.object({ kind: z.literal("status") }).strict(),
  z.object({
    kind: z.literal("find-item"),
    query: z.string().trim().min(1).max(64),
    limit: z.number().int().min(1).max(RECIPE_QUERY_MAX_LIMIT).default(20),
  }).strict(),
  z.object({
    kind: z.literal("recipes"),
    itemId: resourceLocationSchema,
    /** output = how to make the item; input = what the item is used for. */
    role: z.enum(["output", "input"]).default("output"),
    limit: z.number().int().min(1).max(RECIPE_QUERY_MAX_LIMIT).default(20),
    offset: z.number().int().min(0).max(100_000).default(0),
    /** Also ask JEI/EMI on the client for categories outside the RecipeManager. */
    includeViewer: z.boolean().default(true),
  }).strict(),
  z.object({
    kind: z.literal("sources"),
    itemId: resourceLocationSchema,
    limit: z.number().int().min(1).max(RECIPE_QUERY_MAX_LIMIT).default(30),
  }).strict(),
]);
export type RecipeQuery = z.infer<typeof recipeQuerySchema>;
export type RecipeQueryInput = z.input<typeof recipeQuerySchema>;

export const recipeStackKindSchema = z.enum(["item", "fluid", "chemical", "other"]);

export const recipeIngredientSchema = z.object({
  kind: recipeStackKindSchema.default("item"),
  /** Accepted ids for this slot, most common first (bounded). */
  options: z.array(z.string().min(1).max(256)).max(16).default([]),
  /** True when the slot accepts more ids than listed in options. */
  truncated: z.boolean().default(false),
  tag: z.string().max(257).optional(),
  count: z.number().min(0).max(1_000_000_000).default(1),
  chance: z.number().min(0).max(1).optional(),
});
export type RecipeIngredient = z.infer<typeof recipeIngredientSchema>;

export const recipeOutputSchema = z.object({
  kind: recipeStackKindSchema.default("item"),
  id: z.string().min(1).max(256),
  count: z.number().min(0).max(1_000_000_000).default(1),
  chance: z.number().min(0).max(1).optional(),
});
export type RecipeOutput = z.infer<typeof recipeOutputSchema>;

export const recipeModificationSchema = z.enum([
  /** Same as the recipe JSON shipped by the mod/vanilla data pack. */
  "unchanged",
  /** A recipe JSON exists for this id but the loaded recipe differs (KubeJS replaceInput/Output, overriding datapack). */
  "modified",
  /** No recipe JSON exists for this id: added by a script (KubeJS) or by code. */
  "added",
  "unknown",
]);
export type RecipeModification = z.infer<typeof recipeModificationSchema>;

export const recipeEntrySchema = z.object({
  /** Recipe id; viewer-only entries without an id use viewer:<category>/<index>. */
  id: z.string().min(1).max(320),
  /** RecipeManager type id, or the JEI/EMI category id for viewer-only entries. */
  type: z.string().min(1).max(256),
  source: z.enum(["server", "jei", "emi"]),
  workstations: z.array(z.string().min(1).max(256)).max(16).default([]),
  inputs: z.array(recipeIngredientSchema).max(64).default([]),
  outputs: z.array(recipeOutputSchema).max(32).default([]),
  /** npc = the NPC executor can run it today; machine = needs a mod machine adapter; manual = a player must do it. */
  executor: z.enum(["npc", "machine", "manual", "unknown"]).default("unknown"),
  modification: recipeModificationSchema.default("unknown"),
  /** kubejs when the id namespace or a KubeJS virtual pack identifies the change. */
  origin: z.enum(["kubejs", "datapack", "mod", "unknown"]).default("unknown"),
  /** True when the client recipe viewer hides the recipe (still craftable on the server). */
  hiddenInViewer: z.boolean().optional(),
});
export type RecipeEntry = z.infer<typeof recipeEntrySchema>;

export const recipeItemSchema = z.object({
  id: z.string().min(1).max(256),
  name: z.string().max(256),
  namespace: z.string().max(128),
});
export type RecipeItem = z.infer<typeof recipeItemSchema>;

export const itemSourceSchema = z.object({
  lootTable: z.string().min(1).max(320),
  kind: z.enum(["block", "entity", "chest", "fishing", "archaeology", "gameplay", "other"]),
  /** Block or entity id when the loot table belongs to one. */
  sourceId: z.string().max(256).optional(),
  /** Set when the item is matched through an item tag entry. */
  viaTag: z.string().max(257).optional(),
});
export type ItemSource = z.infer<typeof itemSourceSchema>;

export const recipeViewerSchema = z.enum(["jei", "emi", "rei"]);

export const recipeIndexStatusSchema = z.object({
  /** Changes whenever the server reloads recipes or loot tables. */
  fingerprint: z.string().min(1).max(128),
  gameVersion: z.string().max(32),
  recipeCount: z.number().int().min(0),
  recipeTypes: z.number().int().min(0),
  lootTableCount: z.number().int().min(0),
  added: z.number().int().min(0),
  modified: z.number().int().min(0),
  /** Recipe files with no loaded recipe: removed by KubeJS/datapacks, or disabled by mod load conditions. */
  removed: z.number().int().min(0),
  /** False when the modification count stopped early on a very large modpack. */
  scanComplete: z.boolean().default(true),
  removedSample: z.array(z.string().max(320)).max(20).default([]),
  kubejsLoaded: z.boolean(),
  viewers: z.array(recipeViewerSchema).max(3).default([]),
});
export type RecipeIndexStatus = z.infer<typeof recipeIndexStatusSchema>;

export const recipeQueryResultSchema = z.discriminatedUnion("kind", [
  z.object({ kind: z.literal("status"), status: recipeIndexStatusSchema }),
  z.object({
    kind: z.literal("find-item"),
    fingerprint: z.string().max(128).optional(),
    items: z.array(recipeItemSchema).max(RECIPE_QUERY_MAX_LIMIT),
  }),
  z.object({
    kind: z.literal("recipes"),
    fingerprint: z.string().max(128),
    itemId: z.string().max(256),
    role: z.enum(["output", "input"]),
    total: z.number().int().min(0),
    recipes: z.array(recipeEntrySchema).max(RECIPE_QUERY_MAX_LIMIT * 2),
    viewer: recipeViewerSchema.optional(),
  }),
  z.object({
    kind: z.literal("sources"),
    fingerprint: z.string().max(128),
    itemId: z.string().max(256),
    total: z.number().int().min(0),
    sources: z.array(itemSourceSchema).max(RECIPE_QUERY_MAX_LIMIT),
  }),
]);
export type RecipeQueryResult = z.infer<typeof recipeQueryResultSchema>;

export const recipeQueryResultMessageSchema = z.object({
  type: z.literal("recipe-query-result"),
  companionId: z.string(),
  requestId: z.string().uuid(),
  ok: z.boolean(),
  code: z.string().max(64).optional(),
  message: z.string().max(500).optional(),
  result: recipeQueryResultSchema.optional(),
});

/** One node of an acquisition plan produced by the control plane. */
export type AcquisitionNode = {
  itemId: string;
  count: number;
  method: "inventory" | "recipe" | "loot" | "unknown" | "cycle" | "depth-limit";
  recipe?: Pick<RecipeEntry, "id" | "type" | "source" | "executor" | "workstations" | "modification" | "origin">;
  crafts?: number;
  sources?: ItemSource[];
  children: AcquisitionNode[];
  note?: string;
};

// ---------------------------------------------------------------------------
// In-game settings screen and marks.
//
// The mod's settings screen (Alt + companion key) reads and edits the control
// program's AI, chat and autonomy settings through the bridge. The control
// program describes its own fields, so new fields appear in game without a
// mod update. Values only, never API keys.
// ---------------------------------------------------------------------------

export const settingsFieldTypeSchema = z.enum(["bool", "int", "enum", "string", "text", "list", "secret"]);
export type SettingsFieldType = z.infer<typeof settingsFieldTypeSchema>;

export const settingsFieldSchema = z.object({
  key: z.string().min(1).max(64),
  label: z.string().min(1).max(80),
  description: z.string().max(600).default(""),
  type: settingsFieldTypeSchema,
  value: z.unknown(),
  defaultValue: z.unknown().optional(),
  options: z.array(z.object({ value: z.string().max(128), label: z.string().max(80) })).max(64).optional(),
  min: z.number().optional(),
  max: z.number().optional(),
  maxLength: z.number().int().positive().max(4_000).optional(),
  readOnly: z.boolean().optional(),
  readOnlyReason: z.string().max(200).optional(),
  badges: z.array(z.string().max(24)).max(4).optional(),
});
export type SettingsField = z.infer<typeof settingsFieldSchema>;

export const settingsSectionSchema = z.object({
  id: z.string().min(1).max(64),
  title: z.string().min(1).max(40),
  description: z.string().max(600).default(""),
  fields: z.array(settingsFieldSchema).max(64),
});
export type SettingsSection = z.infer<typeof settingsSectionSchema>;

export const settingsDescriptorSchema = z.object({
  source: z.string().min(1).max(32),
  editable: z.boolean(),
  note: z.string().max(400).optional(),
  sections: z.array(settingsSectionSchema).max(16),
});
export type SettingsDescriptor = z.infer<typeof settingsDescriptorSchema>;

const settingsPatchValueSchema = z.union([
  z.string().max(4_000),
  z.number().finite(),
  z.boolean(),
  z.array(z.string().max(256)).max(128),
]);
export const settingsPatchSchema = z.record(z.string().min(1).max(64), settingsPatchValueSchema).refine(
  (value) => Object.keys(value).length <= 64,
  "At most 64 changed fields",
);
export type SettingsPatch = z.infer<typeof settingsPatchSchema>;

export const settingsRequestMessageSchema = z.object({
  type: z.literal("settings-request"),
  companionId: z.string(),
  requestId: z.string().min(1).max(64),
  action: z.enum(["get", "set"]),
  patch: settingsPatchSchema.optional(),
});

export const markEventMessageSchema = z.object({
  type: z.literal("mark-event"),
  companionId: z.string(),
  messageId: z.string().uuid(),
  action: z.enum(["add", "remove", "clear"]),
  playerName: z.string().trim().min(1).max(64),
  /** The player asked to tell the AI right away (otherwise marks only ride along in snapshots and prompts). */
  notify: z.boolean().default(false),
  target: markedTargetSchema.optional(),
  remaining: z.number().int().min(0).max(MAX_MARKED_TARGETS).default(0),
  at: z.string().datetime(),
});
export type MarkEvent = z.infer<typeof markEventMessageSchema>;

/** Features the control program announces right after a bridge registers. */
export const BRIDGE_FEATURES = ["settings", "marks", "files", "packed-builds"] as const;

/**
 * A build plan's blocks in transport form: palette + gzip(int32 x, y, z,
 * palette index) as base64. Bridges announcing "packed-builds" receive this
 * instead of the plain block list, so large blueprints fit in one message.
 */
export interface PackedBuildBlocks {
  palette: Array<{ blockId: string; properties: Record<string, string> }>;
  count: number;
  data: string;
}
export type PackedBuildPlan = Omit<BuildPlan, "blocks"> & { packedBlocks: PackedBuildBlocks };

// ---------------------------------------------------------------------------
// Files on the game computer. In remote mode the control program runs on
// another machine, so blueprint files (Create / Litematica / WorldEdit
// schematics) and companion models are listed and read through the bridge.
// Paths are relative to the folder the client scanned and never absolute.
// ---------------------------------------------------------------------------

export const bridgeFileKindSchema = z.enum(["blueprints", "models"]);
export type BridgeFileKind = z.infer<typeof bridgeFileKindSchema>;
/** Largest file the client sends; larger schematics are listed but refused. */
export const MAX_BRIDGE_FILE_BYTES = 8 * 1024 * 1024;
/** Raw bytes per chunk (before base64), well below the bridge message limits. */
export const BRIDGE_FILE_CHUNK_BYTES = 256 * 1024;

export const bridgeFileEntrySchema = z.object({
  /** Relative path with forward slashes, e.g. "create/windmill.nbt". */
  path: z.string().min(1).max(512),
  /** Which game folder it came from: "schematics", "worldedit" or "models". */
  root: z.string().min(1).max(32),
  size: z.number().int().nonnegative(),
  modifiedAt: z.string().datetime().optional(),
});
export type BridgeFileEntry = z.infer<typeof bridgeFileEntrySchema>;

export const fileListResultMessageSchema = z.object({
  type: z.literal("file-list-result"),
  companionId: z.string(),
  requestId: z.string().min(1).max(64),
  ok: z.boolean(),
  files: z.array(bridgeFileEntrySchema).max(2_000).default([]),
  message: z.string().max(500).optional(),
});

export const fileChunkMessageSchema = z.object({
  type: z.literal("file-chunk"),
  companionId: z.string(),
  requestId: z.string().min(1).max(64),
  ok: z.boolean(),
  index: z.number().int().min(0).default(0),
  total: z.number().int().min(0).default(0),
  size: z.number().int().nonnegative().optional(),
  data: z.string().max(BRIDGE_FILE_CHUNK_BYTES * 2).optional(),
  message: z.string().max(500).optional(),
});

export const bridgeHelloSchema = z.object({
  type: z.literal("hello"),
  protocolVersion: z.literal(PROTOCOL_VERSION),
  token: z.string().min(16),
  /** Optional features the bridge understands; the control program answers with the ones it supports. */
  features: z.array(z.string().max(32)).max(16).optional(),
  companion: companionSchema.omit({ connected: true, activeTaskId: true }),
});

export const bridgeMessageSchema = z.discriminatedUnion("type", [
  bridgeHelloSchema,
  gameEventSchema,
  z.object({ type: z.literal("snapshot"), companionId: z.string(), snapshot: worldSnapshotSchema }),
  z.object({
    type: z.literal("chat-delivered"),
    companionId: z.string(),
    deliveryId: z.string().uuid(),
  }),
  z.object({
    type: z.literal("chat"),
    companionId: z.string(),
    messageId: z.string().uuid().optional(),
    sender: z.string(),
    message: z.string(),
    at: z.string().datetime(),
  }),
  z.object({
    type: z.literal("task-progress"),
    companionId: z.string(),
    taskId: z.string().uuid(),
    progress: z.number().min(0).max(1),
    message: z.string(),
    phase: z.enum(["active", "paused"]).optional(),
  }).extend(taskProgressDetailsSchema.shape),
  z.object({
    type: z.literal("task-result"),
    companionId: z.string(),
    taskId: z.string().uuid(),
    ok: z.boolean(),
    message: z.string(),
    code: z.string().optional(),
  }).extend(taskProgressDetailsSchema.shape),
  z.object({ type: z.literal("heartbeat"), companionId: z.string(), at: z.string().datetime() }),
  recipeQueryResultMessageSchema,
  settingsRequestMessageSchema,
  markEventMessageSchema,
  fileListResultMessageSchema,
  fileChunkMessageSchema,
]);
export type BridgeMessage = z.infer<typeof bridgeMessageSchema>;

export type BridgeCommand =
  | { type: "run-task"; task: TaskRecord; buildPlan?: BuildPlan | PackedBuildPlan }
  | { type: "cancel-task"; taskId: string; reason: string }
  | { type: "chat"; message: string; deliveryId?: string }
  | { type: "npc-control"; action: CompanionAction }
  | { type: "emergency-stop"; disconnect: boolean }
  | { type: "recipe-query"; requestId: string; query: RecipeQuery }
  | { type: "bridge-features"; features: string[] }
  | {
    type: "settings-response";
    requestId: string;
    ok: boolean;
    descriptor?: SettingsDescriptor;
    message?: string;
    errors?: Record<string, string>;
  }
  | { type: "set-profile"; name?: string; model?: string }
  | { type: "list-files"; requestId: string; kind: BridgeFileKind }
  | { type: "read-file"; requestId: string; kind: BridgeFileKind; path: string };

export function assertNever(value: never): never {
  throw new Error(`Unhandled value: ${JSON.stringify(value)}`);
}
