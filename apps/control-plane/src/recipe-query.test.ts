import { describe, expect, it } from "vitest";
import {
  bridgeMessageSchema,
  recipeEntrySchema,
  type ItemSource,
  type RecipeEntry,
  type RecipeQuery,
  type RecipeQueryResult,
} from "@mc/protocol";
import { RecipeQueryCache, planAcquisition, rankRecipes } from "./recipe-query.js";

function recipe(input: Partial<RecipeEntry> & Pick<RecipeEntry, "id" | "type">): RecipeEntry {
  return recipeEntrySchema.parse({ source: "server", ...input });
}

function slot(options: string[], count = 1) {
  return { kind: "item" as const, options, truncated: false, count };
}

const RECIPES: Record<string, RecipeEntry[]> = {
  "minecraft:iron_pickaxe": [recipe({
    id: "minecraft:iron_pickaxe",
    type: "minecraft:crafting",
    executor: "npc",
    workstations: ["minecraft:crafting_table"],
    inputs: [slot(["minecraft:iron_ingot"], 3), slot(["minecraft:stick"], 2)],
    outputs: [{ kind: "item", id: "minecraft:iron_pickaxe", count: 1 }],
  })],
  "minecraft:stick": [recipe({
    id: "minecraft:stick",
    type: "minecraft:crafting",
    executor: "npc",
    workstations: ["minecraft:crafting_table"],
    inputs: [slot(["minecraft:oak_planks", "minecraft:birch_planks"], 2)],
    outputs: [{ kind: "item", id: "minecraft:stick", count: 4 }],
  })],
  "minecraft:iron_ingot": [
    recipe({
      id: "create:crushing/iron_ore",
      type: "create:crushing",
      executor: "machine",
      inputs: [slot(["minecraft:iron_ore"])],
      outputs: [{ kind: "item", id: "minecraft:iron_ingot", count: 2 }],
    }),
    recipe({
      id: "minecraft:iron_ingot_from_smelting_raw_iron",
      type: "minecraft:smelting",
      executor: "npc",
      modification: "modified",
      origin: "kubejs",
      workstations: ["minecraft:furnace"],
      inputs: [slot(["minecraft:raw_iron"])],
      outputs: [{ kind: "item", id: "minecraft:iron_ingot", count: 1 }],
    }),
    recipe({
      id: "minecraft:iron_ingot_from_nuggets",
      type: "minecraft:crafting",
      executor: "npc",
      inputs: [slot(["minecraft:iron_nugget"], 9)],
      outputs: [{ kind: "item", id: "minecraft:iron_ingot", count: 1 }],
    }),
  ],
  "minecraft:iron_nugget": [recipe({
    id: "minecraft:iron_nugget",
    type: "minecraft:crafting",
    executor: "npc",
    inputs: [slot(["minecraft:iron_ingot"])],
    outputs: [{ kind: "item", id: "minecraft:iron_nugget", count: 9 }],
  })],
};

const SOURCES: Record<string, ItemSource[]> = {
  "minecraft:raw_iron": [{ lootTable: "minecraft:blocks/iron_ore", kind: "block", sourceId: "minecraft:iron_ore" }],
};

function fakeGame(fingerprint = "fp-1") {
  const calls: RecipeQuery[] = [];
  const run = async (query: RecipeQuery): Promise<RecipeQueryResult> => {
    calls.push(query);
    switch (query.kind) {
      case "recipes": {
        const recipes = RECIPES[query.itemId] ?? [];
        return { kind: "recipes", fingerprint, itemId: query.itemId, role: query.role, total: recipes.length, recipes };
      }
      case "sources": {
        const sources = SOURCES[query.itemId] ?? [];
        return { kind: "sources", fingerprint, itemId: query.itemId, total: sources.length, sources };
      }
      case "find-item":
        return { kind: "find-item", items: [] };
      case "status":
        return {
          kind: "status",
          status: {
            fingerprint,
            gameVersion: "1.21.1",
            recipeCount: 6,
            recipeTypes: 3,
            lootTableCount: 1,
            added: 0,
            modified: 1,
            removed: 0,
            scanComplete: true,
            removedSample: [],
            kubejsLoaded: true,
            viewers: ["jei"],
          },
        };
    }
  };
  return { run, calls };
}

describe("recipe query protocol", () => {
  it("accepts a recipe-query-result bridge message", () => {
    const parsed = bridgeMessageSchema.parse({
      type: "recipe-query-result",
      companionId: "npc",
      requestId: "8f0a2a4e-8f7b-4b8e-9e6b-1d2f3a4b5c6d",
      ok: true,
      result: {
        kind: "recipes",
        fingerprint: "fp",
        itemId: "minecraft:stick",
        role: "output",
        total: 1,
        recipes: RECIPES["minecraft:stick"],
      },
    });
    expect(parsed.type).toBe("recipe-query-result");
  });
});

describe("RecipeQueryCache", () => {
  it("shares an outstanding game query and retries after a failure", async () => {
    const cache = new RecipeQueryCache();
    const game = fakeGame();
    const query = { kind: "recipes", itemId: "minecraft:stick" } as const;
    const run = async (input: RecipeQuery) => game.run(input);
    const results = await Promise.all(Array.from({ length: 8 }, () => cache.query(query, run)));
    expect(game.calls).toHaveLength(1);
    expect(results.every((result) => result === results[0])).toBe(true);

    cache.clear();
    let failures = 0;
    const fail = async () => {
      failures++;
      throw new Error("bridge disconnected");
    };
    const failed = await Promise.allSettled([cache.query(query, fail), cache.query(query, fail)]);
    expect(failed.map((result) => result.status)).toEqual(["rejected", "rejected"]);
    expect(failures).toBe(1);
    await expect(cache.query(query, run)).resolves.toMatchObject({ kind: "recipes" });
    expect(game.calls).toHaveLength(2);
  });

  it("keeps a late response from a previous connection out of the new cache", async () => {
    const cache = new RecipeQueryCache();
    const query = { kind: "recipes", itemId: "minecraft:stick" } as const;
    let finishOld!: (result: RecipeQueryResult) => void;
    const old = cache.query(query, () => new Promise((resolve) => { finishOld = resolve; }));
    cache.clear();
    const currentGame = fakeGame("current-index");
    await cache.query(query, currentGame.run);
    finishOld(await fakeGame("old-index").run({ ...query, role: "output", limit: 20, offset: 0, includeViewer: true }));
    await old;
    const cached = await cache.query(query, currentGame.run);
    expect(cached).toMatchObject({ fingerprint: "current-index" });
    expect(currentGame.calls).toHaveLength(1);
  });

  it("serves repeated queries from cache and clears on a new fingerprint", async () => {
    let fingerprint = "fp-1";
    let runs = 0;
    const cache = new RecipeQueryCache();
    const run = async (query: RecipeQuery) => {
      runs += 1;
      return fakeGame(fingerprint).run(query);
    };
    await cache.query({ kind: "recipes", itemId: "minecraft:stick" }, run);
    await cache.query({ kind: "recipes", itemId: "minecraft:stick" }, run);
    expect(runs).toBe(1);
    expect(cache.fingerprint).toBe("fp-1");

    fingerprint = "fp-2";
    await cache.query({ kind: "status" }, run);
    expect(cache.size).toBe(0);
    await cache.query({ kind: "recipes", itemId: "minecraft:stick" }, run);
    expect(runs).toBe(3);
  });

  it("expires entries so a /reload is noticed without a status query", async () => {
    let now = 0;
    let fingerprint = "fp-1";
    const cache = new RecipeQueryCache(16, 1_000, () => now);
    let runs = 0;
    const run = async (query: RecipeQuery) => {
      runs += 1;
      return fakeGame(fingerprint).run(query);
    };
    await cache.query({ kind: "recipes", itemId: "minecraft:stick" }, run);
    now = 500;
    await cache.query({ kind: "recipes", itemId: "minecraft:stick" }, run);
    expect(runs).toBe(1);
    now = 1_500;
    fingerprint = "fp-2";
    const fresh = await cache.query({ kind: "recipes", itemId: "minecraft:stick" }, run);
    expect(runs).toBe(2);
    expect(fresh.kind === "recipes" ? fresh.fingerprint : undefined).toBe("fp-2");
  });

  it("evicts the least recently used entry", async () => {
    const cache = new RecipeQueryCache(2);
    const { run, calls } = fakeGame();
    await cache.query({ kind: "recipes", itemId: "minecraft:stick" }, run);
    await cache.query({ kind: "recipes", itemId: "minecraft:iron_ingot" }, run);
    await cache.query({ kind: "recipes", itemId: "minecraft:stick" }, run);
    await cache.query({ kind: "recipes", itemId: "minecraft:iron_nugget" }, run);
    await cache.query({ kind: "recipes", itemId: "minecraft:stick" }, run);
    expect(calls.filter((call) => call.kind === "recipes" && call.itemId === "minecraft:stick")).toHaveLength(1);
    expect(cache.size).toBe(2);
  });
});

describe("rankRecipes", () => {
  it("prefers NPC-executable recipes and drops self-consuming loops", () => {
    const ranked = rankRecipes(RECIPES["minecraft:iron_ingot"] ?? [], "minecraft:iron_ingot");
    expect(ranked[0]?.id).toBe("minecraft:iron_ingot_from_smelting_raw_iron");
    expect(ranked.at(-1)?.id).toBe("create:crushing/iron_ore");
  });

  it("prefers recipes whose inputs are already in inventory", () => {
    const inventory = new Map([["minecraft:iron_nugget", 9]]);
    const ranked = rankRecipes(RECIPES["minecraft:iron_ingot"] ?? [], "minecraft:iron_ingot", inventory);
    expect(ranked[0]?.id).toBe("minecraft:iron_ingot_from_nuggets");
  });
});

describe("planAcquisition", () => {
  it("expands an iron pickaxe down to loot sources and inventory", async () => {
    const { run } = fakeGame();
    const plan = await planAcquisition("minecraft:iron_pickaxe", 1, run, {
      inventory: { "minecraft:oak_planks": 2 },
    });
    expect(plan.root.method).toBe("recipe");
    expect(plan.root.recipe?.id).toBe("minecraft:iron_pickaxe");
    expect(plan.workstations).toEqual(["minecraft:crafting_table", "minecraft:furnace"]);
    expect(plan.rawMaterials).toEqual([
      expect.objectContaining({ itemId: "minecraft:raw_iron", count: 3, method: "loot" }),
    ]);
    const stick = plan.root.children.find((child) => child.itemId === "minecraft:stick");
    expect(stick?.crafts).toBe(1);
    expect(stick?.children[0]?.method).toBe("inventory");
    expect(plan.nonNpcSteps).toEqual([]);
    expect(plan.fingerprint).toBe("fp-1");
  });

  it("splits one ingredient slot across different accepted items in inventory", async () => {
    const { run } = fakeGame();
    const plan = await planAcquisition("minecraft:stick", 4, run, {
      inventory: { "minecraft:oak_planks": 1, "minecraft:birch_planks": 1 },
    });
    expect(plan.rawMaterials).toEqual([]);
    expect(plan.root.children.map((child) => [child.itemId, child.count, child.method])).toEqual([
      ["minecraft:oak_planks", 1, "inventory"],
      ["minecraft:birch_planks", 1, "inventory"],
    ]);
  });

  it("reuses surplus output from one branch in later branches", async () => {
    const { run: base } = fakeGame();
    const extra: Record<string, RecipeEntry> = {
      "mod:widget": recipe({
        id: "mod:widget",
        type: "minecraft:crafting",
        executor: "npc",
        inputs: [slot(["minecraft:stick"]), slot(["mod:handle"])],
        outputs: [{ kind: "item", id: "mod:widget", count: 1 }],
      }),
      "mod:handle": recipe({
        id: "mod:handle",
        type: "minecraft:crafting",
        executor: "npc",
        inputs: [slot(["minecraft:stick"])],
        outputs: [{ kind: "item", id: "mod:handle", count: 1 }],
      }),
    };
    const run = async (query: RecipeQuery): Promise<RecipeQueryResult> => {
      const own = query.kind === "recipes" ? extra[query.itemId] : undefined;
      if (own && query.kind === "recipes") {
        return { kind: "recipes", fingerprint: "fp-1", itemId: query.itemId, role: query.role, total: 1, recipes: [own] };
      }
      return base(query);
    };
    const plan = await planAcquisition("mod:widget", 1, run, { inventory: { "minecraft:oak_planks": 2 } });
    expect(plan.rawMaterials).toEqual([]);
    const handle = plan.root.children.find((child) => child.itemId === "mod:handle");
    expect(handle?.children[0]).toEqual(expect.objectContaining({ itemId: "minecraft:stick", method: "inventory" }));
  });

  it("falls back to loot sources when the best recipe cycles back to the item", async () => {
    const block = recipe({
      id: "minecraft:diamond_block",
      type: "minecraft:crafting",
      executor: "npc",
      inputs: [slot(["minecraft:diamond"], 9)],
      outputs: [{ kind: "item", id: "minecraft:diamond_block", count: 1 }],
    });
    const fromBlock = recipe({
      id: "minecraft:diamond",
      type: "minecraft:crafting",
      executor: "npc",
      inputs: [slot(["minecraft:diamond_block"])],
      outputs: [{ kind: "item", id: "minecraft:diamond", count: 9 }],
    });
    const run = async (query: RecipeQuery): Promise<RecipeQueryResult> => {
      if (query.kind === "recipes") {
        const recipes = query.itemId === "minecraft:diamond" ? [fromBlock] : query.itemId === "minecraft:diamond_block" ? [block] : [];
        return { kind: "recipes", fingerprint: "fp", itemId: query.itemId, role: "output", total: recipes.length, recipes };
      }
      if (query.kind === "sources") {
        const sources: ItemSource[] = query.itemId === "minecraft:diamond"
          ? [{ lootTable: "minecraft:blocks/diamond_ore", kind: "block", sourceId: "minecraft:diamond_ore" }]
          : [];
        return { kind: "sources", fingerprint: "fp", itemId: query.itemId, total: sources.length, sources };
      }
      throw new Error("unexpected query");
    };
    const plan = await planAcquisition("minecraft:diamond", 1, run);
    expect(plan.root.method).toBe("loot");
    expect(plan.rawMaterials).toEqual([expect.objectContaining({ itemId: "minecraft:diamond", count: 1, method: "loot" })]);
    expect(plan.workstations).toEqual([]);
  });

  it("requires one set of a reusable input instead of one per craft", async () => {
    const press = recipe({
      id: "mod:plate",
      type: "mod:pressing",
      executor: "machine",
      inputs: [slot(["minecraft:iron_ingot"]), { ...slot(["mod:plate_mold"]), chance: 0 }],
      outputs: [{ kind: "item", id: "mod:plate", count: 1 }],
    });
    const run = async (query: RecipeQuery): Promise<RecipeQueryResult> => {
      if (query.kind === "recipes") {
        const recipes = query.itemId === "mod:plate" ? [press] : [];
        return { kind: "recipes", fingerprint: "fp", itemId: query.itemId, role: "output", total: recipes.length, recipes };
      }
      return { kind: "sources", fingerprint: "fp", itemId: query.kind === "sources" ? query.itemId : "", total: 0, sources: [] };
    };
    const plan = await planAcquisition("mod:plate", 4, run, { inventory: { "minecraft:iron_ingot": 4 } });
    expect(plan.rawMaterials).toEqual([expect.objectContaining({ itemId: "mod:plate_mold", count: 1, method: "unknown" })]);
  });

  it("stops at the query budget and reports truncation", async () => {
    const { run } = fakeGame();
    const plan = await planAcquisition("minecraft:iron_pickaxe", 1, run, { maxQueries: 1 });
    expect(plan.truncated).toBe(true);
    expect(plan.queriesUsed).toBe(1);
  });

  it("marks recipe cycles instead of recursing forever", async () => {
    const run = async (query: RecipeQuery): Promise<RecipeQueryResult> => {
      if (query.kind === "recipes") {
        const loop = query.itemId === "mod:a"
          ? recipe({ id: "mod:a", type: "mod:press", executor: "machine", inputs: [slot(["mod:b"])], outputs: [{ kind: "item", id: "mod:a", count: 1 }] })
          : recipe({ id: "mod:b", type: "mod:press", executor: "machine", inputs: [slot(["mod:a"])], outputs: [{ kind: "item", id: "mod:b", count: 1 }] });
        return { kind: "recipes", fingerprint: "fp", itemId: query.itemId, role: "output", total: 1, recipes: [loop] };
      }
      return { kind: "sources", fingerprint: "fp", itemId: query.kind === "sources" ? query.itemId : "", total: 0, sources: [] };
    };
    const plan = await planAcquisition("mod:a", 1, run);
    expect(plan.rawMaterials).toEqual([expect.objectContaining({ itemId: "mod:a", method: "cycle" })]);
    expect(plan.nonNpcSteps.map((step) => step.recipeId).sort()).toEqual(["mod:a", "mod:b"]);
  });
});
