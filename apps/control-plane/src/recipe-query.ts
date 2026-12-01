import {
  recipeQuerySchema,
  type AcquisitionNode,
  type ItemSource,
  type RecipeEntry,
  type RecipeIngredient,
  type RecipeQuery,
  type RecipeQueryInput,
  type RecipeQueryResult,
} from "@mc/protocol";

export type RecipeQueryRunner = (query: RecipeQuery) => Promise<RecipeQueryResult>;

const DEFAULT_CACHE_ENTRIES = 512;
/**
 * Cached answers are reused only for this long. A `/reload` changes the game
 * fingerprint, but a cache hit never talks to the game, so entries must expire
 * on their own to pick up script or datapack reloads.
 */
const DEFAULT_CACHE_TTL_MS = 60_000;

/**
 * Per-companion cache for recipe queries.
 *
 * Every non-status result carries the game-side index fingerprint, which
 * changes when the server reloads recipes, tags or loot tables (for example
 * after `/reload` or a KubeJS script reload). A result with a new fingerprint
 * drops every cached entry so stale modpack data is never served.
 */
export class RecipeQueryCache {
  readonly #maxEntries: number;
  readonly #ttlMs: number;
  readonly #now: () => number;
  readonly #entries = new Map<string, { result: RecipeQueryResult; storedAt: number }>();
  readonly #pending = new Map<string, Promise<RecipeQueryResult>>();
  #fingerprint: string | undefined;
  #generation = 0;

  constructor(maxEntries = DEFAULT_CACHE_ENTRIES, ttlMs = DEFAULT_CACHE_TTL_MS, now: () => number = Date.now) {
    this.#maxEntries = Math.max(1, maxEntries);
    this.#ttlMs = Math.max(0, ttlMs);
    this.#now = now;
  }

  get fingerprint(): string | undefined {
    return this.#fingerprint;
  }

  get size(): number {
    return this.#entries.size;
  }

  clear(): void {
    this.#entries.clear();
    this.#pending.clear();
    this.#fingerprint = undefined;
    this.#generation++;
  }

  async query(input: RecipeQueryInput, run: RecipeQueryRunner): Promise<RecipeQueryResult> {
    const query = recipeQuerySchema.parse(input);
    const key = JSON.stringify(query);
    const cached = this.#entries.get(key);
    if (cached && this.#now() - cached.storedAt < this.#ttlMs) {
      // Refresh recency for LRU eviction.
      this.#entries.delete(key);
      this.#entries.set(key, cached);
      return cached.result;
    }
    if (cached) this.#entries.delete(key);
    const pending = this.#pending.get(key);
    if (pending) return pending;
    const request = this.#fetch(query, key, run, this.#generation);
    this.#pending.set(key, request);
    try {
      return await request;
    } finally {
      if (this.#pending.get(key) === request) this.#pending.delete(key);
    }
  }

  async #fetch(query: RecipeQuery, key: string, run: RecipeQueryRunner, generation: number): Promise<RecipeQueryResult> {
    const result = await run(query);
    // A reply from a departed world or a previous recipe index cannot seed the new cache.
    if (this.#generation !== generation) return result;
    const fingerprint = result.kind === "status" ? result.status.fingerprint
      : "fingerprint" in result ? result.fingerprint : undefined;
    if (fingerprint) {
      if (this.#fingerprint !== undefined && this.#fingerprint !== fingerprint) this.clear();
      this.#fingerprint = fingerprint;
    }
    if (query.kind === "status") return result;
    this.#entries.set(key, { result, storedAt: this.#now() });
    while (this.#entries.size > this.#maxEntries) {
      const oldest = this.#entries.keys().next().value;
      if (oldest === undefined) break;
      this.#entries.delete(oldest);
    }
    return result;
  }
}

export interface AcquisitionPlanOptions {
  /** Item ids and counts already available (NPC inventory, chests the caller trusts). */
  inventory?: ReadonlyMap<string, number> | Record<string, number>;
  /** Maximum recipe tree depth below the requested item. */
  maxDepth?: number;
  /** Upper bound on game queries one plan may issue. */
  maxQueries?: number;
}

export interface AcquisitionRequirement {
  itemId: string;
  count: number;
  method: AcquisitionNode["method"];
  sources?: ItemSource[];
}

export interface AcquisitionPlan {
  itemId: string;
  count: number;
  fingerprint?: string;
  root: AcquisitionNode;
  /** Leaves that must be gathered, looted or resolved by the player. */
  rawMaterials: AcquisitionRequirement[];
  /** Workstations / machines the chosen recipes need. */
  workstations: string[];
  /** Recipe steps the NPC executor cannot run yet (mod machines or manual steps). */
  nonNpcSteps: { recipeId: string; type: string; executor: RecipeEntry["executor"] }[];
  queriesUsed: number;
  truncated: boolean;
}

const EXECUTOR_RANK: Record<RecipeEntry["executor"], number> = {
  npc: 0,
  machine: 1,
  manual: 2,
  unknown: 3,
};

function outputPerCraft(recipe: RecipeEntry, itemId: string): number {
  let total = 0;
  for (const output of recipe.outputs) {
    if (output.id !== itemId) continue;
    total += output.count * (output.chance ?? 1);
  }
  return total;
}

function addDemand(
  demand: Map<string, { kind: RecipeIngredient["kind"]; count: number }>,
  kind: RecipeIngredient["kind"],
  option: string,
  count: number,
): void {
  const key = `${kind}:${option}`;
  const entry = demand.get(key);
  if (entry) entry.count += count;
  else demand.set(key, { kind, count });
}

function pickIngredientOption(slot: RecipeIngredient, inventory: Map<string, number>): string | undefined {
  for (const option of slot.options) {
    if ((inventory.get(option) ?? 0) > 0) return option;
  }
  return slot.options[0];
}

/**
 * Orders candidate recipes for an item: recipes the NPC can execute first, then
 * recipes whose inputs are already in inventory, then simpler recipes. Recipes
 * that consume the item they produce (repair/dye loops) or produce nothing
 * useful are dropped.
 */
export function rankRecipes(
  recipes: readonly RecipeEntry[],
  itemId: string,
  inventory: ReadonlyMap<string, number> = new Map(),
): RecipeEntry[] {
  const scored = recipes
    .filter((recipe) => outputPerCraft(recipe, itemId) > 0)
    .filter((recipe) => !recipe.inputs.some((slot) => slot.options.length === 1 && slot.options[0] === itemId))
    .map((recipe, index) => {
      const missingSlots = recipe.inputs.filter(
        (slot) => slot.chance === undefined
          && !slot.options.some((option) => (inventory.get(option) ?? 0) > 0),
      ).length;
      return {
        recipe,
        index,
        score: [
          EXECUTOR_RANK[recipe.executor],
          recipe.hiddenInViewer ? 1 : 0,
          missingSlots,
          recipe.source === "server" ? 0 : 1,
          recipe.inputs.length,
        ],
      };
    });
  scored.sort((left, right) => {
    for (let i = 0; i < left.score.length; i += 1) {
      const delta = (left.score[i] ?? 0) - (right.score[i] ?? 0);
      if (delta !== 0) return delta;
    }
    return left.index - right.index;
  });
  return scored.map((entry) => entry.recipe);
}

const MAX_RECIPE_ATTEMPTS = 3;

/**
 * Expands one item into a bounded acquisition tree using live game queries:
 * inventory first, then the best recipe, then loot-table sources. The plan is
 * advisory; the game-side executor still validates every step it runs.
 */
export async function planAcquisition(
  itemId: string,
  count: number,
  run: RecipeQueryRunner,
  options: AcquisitionPlanOptions = {},
): Promise<AcquisitionPlan> {
  const maxDepth = Math.max(0, Math.min(8, options.maxDepth ?? 5));
  const maxQueries = Math.max(1, Math.min(200, options.maxQueries ?? 40));
  const inventory = new Map<string, number>(
    options.inventory instanceof Map ? options.inventory : Object.entries(options.inventory ?? {}),
  );
  let queriesUsed = 0;
  let truncated = false;
  let fingerprint: string | undefined;
  const rawMaterials = new Map<string, AcquisitionRequirement>();
  const workstations = new Set<string>();
  const nonNpcSteps = new Map<string, AcquisitionPlan["nonNpcSteps"][number]>();
  const recipeCache = new Map<string, RecipeEntry[]>();
  const sourceCache = new Map<string, ItemSource[]>();

  async function limitedQuery(query: RecipeQuery): Promise<RecipeQueryResult | undefined> {
    if (queriesUsed >= maxQueries) {
      truncated = true;
      return undefined;
    }
    queriesUsed += 1;
    const result = await run(query);
    if ("fingerprint" in result && result.fingerprint) fingerprint = result.fingerprint;
    return result;
  }

  async function recipesFor(id: string): Promise<RecipeEntry[] | undefined> {
    const cached = recipeCache.get(id);
    if (cached) return cached;
    const result = await limitedQuery({
      kind: "recipes",
      itemId: id,
      role: "output",
      limit: 20,
      offset: 0,
      includeViewer: true,
    });
    if (!result) return undefined;
    const recipes = result.kind === "recipes" ? result.recipes : [];
    recipeCache.set(id, recipes);
    return recipes;
  }

  async function sourcesFor(id: string): Promise<ItemSource[] | undefined> {
    const cached = sourceCache.get(id);
    if (cached) return cached;
    const result = await limitedQuery({ kind: "sources", itemId: id, limit: 10 });
    if (!result) return undefined;
    const sources = result.kind === "sources" ? result.sources : [];
    sourceCache.set(id, sources);
    return sources;
  }

  function addRaw(requirement: AcquisitionRequirement): void {
    const key = `${requirement.method}:${requirement.itemId}`;
    const existing = rawMaterials.get(key);
    if (existing) existing.count += requirement.count;
    else rawMaterials.set(key, { ...requirement });
  }

  // Items a subtree had to mark as cycles. A recipe whose subtree cycles back to
  // the item it makes is abandoned for the next recipe or the item's sources.
  const cyclesOf = new WeakMap<AcquisitionNode, ReadonlySet<string>>();

  function snapshot() {
    return {
      inventory: new Map(inventory),
      rawMaterials: new Map([...rawMaterials].map(([key, value]) => [key, { ...value }] as const)),
      workstations: new Set(workstations),
      nonNpcSteps: new Map(nonNpcSteps),
    };
  }

  function restore(state: ReturnType<typeof snapshot>): void {
    inventory.clear();
    for (const [key, value] of state.inventory) inventory.set(key, value);
    rawMaterials.clear();
    for (const [key, value] of state.rawMaterials) rawMaterials.set(key, { ...value });
    workstations.clear();
    for (const value of state.workstations) workstations.add(value);
    nonNpcSteps.clear();
    for (const [key, value] of state.nonNpcSteps) nonNpcSteps.set(key, value);
  }

  function withCycles(node: AcquisitionNode, cycles: ReadonlySet<string>): AcquisitionNode {
    if (cycles.size > 0) cyclesOf.set(node, cycles);
    return node;
  }

  async function expandRecipe(
    recipe: RecipeEntry,
    id: string,
    needed: number,
    remaining: number,
    prefix: AcquisitionNode[],
    depth: number,
    path: readonly string[],
  ): Promise<{ node: AcquisitionNode; cycles: Set<string> }> {
    const children = [...prefix];
    const cycles = new Set<string>();
    const perCraft = outputPerCraft(recipe, id);
    const crafts = Math.ceil(remaining / perCraft);
    for (const station of recipe.workstations) workstations.add(station);
    if (recipe.executor !== "npc") {
      nonNpcSteps.set(recipe.id, { recipeId: recipe.id, type: recipe.type, executor: recipe.executor });
    }
    // Split each slot's demand across the accepted options the inventory
    // already holds, so "any planks" can use one oak and one birch plank.
    const demand = new Map<string, { kind: RecipeIngredient["kind"]; count: number }>();
    const available = new Map(inventory);
    for (const slot of recipe.inputs) {
      if (slot.options.length === 0) continue;
      // A zero-chance input is reusable (a mold, a tool, a catalyst): it is not
      // consumed per craft, but one set must still be on hand.
      const reusable = slot.chance !== undefined && slot.chance <= 0;
      let remainingForSlot = Math.ceil(reusable ? slot.count : slot.count * crafts);
      for (const option of slot.options) {
        if (remainingForSlot <= 0) break;
        const held = available.get(option) ?? 0;
        if (held <= 0) continue;
        const take = Math.min(held, remainingForSlot);
        available.set(option, held - take);
        remainingForSlot -= take;
        addDemand(demand, slot.kind, option, take);
      }
      if (remainingForSlot > 0) {
        addDemand(demand, slot.kind, pickIngredientOption(slot, available) ?? slot.options[0]!, remainingForSlot);
      }
    }
    for (const [key, { kind, count: total }] of demand) {
      const option = key.slice(key.indexOf(":") + 1);
      if (kind !== "item") {
        addRaw({ itemId: option, count: total, method: "unknown" });
        children.push({
          itemId: option,
          count: total,
          method: "unknown",
          children: [],
          note: kind === "fluid" ? "流体输入" : "非物品输入",
        });
        continue;
      }
      const child = await expand(option, total, depth + 1, [...path, id]);
      for (const target of cyclesOf.get(child) ?? []) cycles.add(target);
      children.push(child);
    }
    // Leftover output (e.g. 4 planks per log when 2 were needed) goes back to the
    // shared inventory so later branches reuse it instead of crafting again.
    const surplus = Math.floor(crafts * perCraft - remaining);
    if (surplus > 0) inventory.set(id, (inventory.get(id) ?? 0) + surplus);
    const node: AcquisitionNode = {
      itemId: id,
      count: needed,
      method: "recipe",
      crafts,
      recipe: {
        id: recipe.id,
        type: recipe.type,
        source: recipe.source,
        executor: recipe.executor,
        workstations: recipe.workstations,
        modification: recipe.modification,
        origin: recipe.origin,
      },
      children,
    };
    return { node, cycles };
  }

  async function expand(id: string, needed: number, depth: number, path: readonly string[]): Promise<AcquisitionNode> {
    const have = inventory.get(id) ?? 0;
    const used = Math.min(have, needed);
    if (used > 0) inventory.set(id, have - used);
    const remaining = needed - used;
    if (remaining <= 0) return { itemId: id, count: needed, method: "inventory", children: [] };

    const prefix: AcquisitionNode[] = [];
    if (used > 0) prefix.push({ itemId: id, count: used, method: "inventory", children: [] });

    if (path.includes(id)) {
      addRaw({ itemId: id, count: remaining, method: "cycle" });
      return withCycles(
        { itemId: id, count: needed, method: "cycle", children: prefix, note: "配方循环，需要先获得一份" },
        new Set([id]),
      );
    }
    if (depth >= maxDepth) {
      addRaw({ itemId: id, count: remaining, method: "depth-limit" });
      return { itemId: id, count: needed, method: "depth-limit", children: prefix, note: "超过展开深度" };
    }

    const recipes = await recipesFor(id);
    const ranked = recipes ? rankRecipes(recipes, id, inventory) : [];
    // A recipe whose subtree needs this same item again (diamond <- diamond block
    // <- diamond) is set aside; the next recipe or a loot source is tried first.
    let cyclic: { node: AcquisitionNode; cycles: Set<string>; state: ReturnType<typeof snapshot> } | undefined;
    for (const recipe of ranked.slice(0, MAX_RECIPE_ATTEMPTS)) {
      const before = snapshot();
      const { node, cycles } = await expandRecipe(recipe, id, needed, remaining, prefix, depth, path);
      if (!cycles.has(id)) return withCycles(node, cycles);
      cycles.delete(id);
      cyclic ??= { node, cycles, state: snapshot() };
      restore(before);
    }

    const sources = await sourcesFor(id);
    if (sources && sources.length > 0) {
      addRaw({ itemId: id, count: remaining, method: "loot", sources: sources.slice(0, 5) });
      return { itemId: id, count: needed, method: "loot", sources: sources.slice(0, 5), children: prefix };
    }
    if (cyclic) {
      restore(cyclic.state);
      return withCycles(cyclic.node, cyclic.cycles);
    }
    addRaw({ itemId: id, count: remaining, method: "unknown" });
    return {
      itemId: id,
      count: needed,
      method: "unknown",
      children: prefix,
      note: recipes === undefined || sources === undefined ? "查询次数已用完" : "没有找到配方或掉落来源",
    };
  }

  const root = await expand(itemId, count, 0, []);
  return {
    itemId,
    count,
    ...(fingerprint ? { fingerprint } : {}),
    root,
    rawMaterials: [...rawMaterials.values()],
    workstations: [...workstations].sort(),
    nonNpcSteps: [...nonNpcSteps.values()],
    queriesUsed,
    truncated,
  };
}
