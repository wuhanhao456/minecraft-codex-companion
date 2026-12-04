import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import type { BridgeFileEntry } from "@mc/protocol";
import { afterEach, describe, expect, it } from "vitest";
import { BlueprintLibrary, type GameFileAccess } from "./blueprints.js";
import { BuildPlanStore } from "./build-plan-store.js";

const directories: string[] = [];

afterEach(async () => {
  await Promise.all(directories.splice(0).map((directory) => rm(directory, { recursive: true, force: true })));
});

function jsonBlueprint(name: string, height = 2): Buffer {
  return Buffer.from(JSON.stringify({
    name,
    blocks: Array.from({ length: height }, (_, y) => ({ position: { x: 0, y, z: 0 }, blockId: "minecraft:stone" })),
  }));
}

class FakeGame implements GameFileAccess {
  reads = 0;
  constructor(readonly files: Map<string, Buffer>) {}

  async listFiles(): Promise<BridgeFileEntry[]> {
    return [...this.files].map(([file, bytes]) => {
      const [root, ...rest] = file.split("/");
      return { root: root!, path: rest.join("/"), size: bytes.length, modifiedAt: "2026-01-01T00:00:00.000Z" };
    });
  }

  async readFile(_kind: "blueprints", file: string): Promise<Buffer> {
    this.reads += 1;
    const bytes = this.files.get(file);
    if (!bytes) throw new Error("missing");
    return bytes;
  }
}

describe("BlueprintLibrary", () => {
  it("lists built-ins, game files and local files with stable ids", async () => {
    const directory = await mkdtemp(path.join(os.tmpdir(), "mc-bp-"));
    directories.push(directory);
    await mkdir(path.join(directory, "towers"));
    await writeFile(path.join(directory, "towers", "tall_tower.json"), jsonBlueprint("tall", 5));
    await writeFile(path.join(directory, "notes.txt"), "not a blueprint");
    const game = new FakeGame(new Map([["schematics/small_hut.json", jsonBlueprint("hut")]]));
    const library = new BlueprintLibrary({ plans: new BuildPlanStore(), localDirectories: [directory], game: () => game });

    const { blueprints, warnings } = await library.list();
    expect(warnings).toEqual([]);
    expect(blueprints.some((entry) => entry.origin === "built-in")).toBe(true);
    expect(blueprints).toContainEqual(expect.objectContaining({ id: "game:schematics/small_hut.json", name: "small hut", origin: "game", format: "json" }));
    expect(blueprints).toContainEqual(expect.objectContaining({ id: "local:0/towers/tall_tower.json", origin: "local" }));
    expect(blueprints.some((entry) => entry.path?.endsWith("notes.txt"))).toBe(false);
    expect((await library.list("tower")).blueprints.map((entry) => entry.id)).toEqual(["local:0/towers/tall_tower.json"]);
  });

  it("parses a game file once and reports its size afterwards", async () => {
    const game = new FakeGame(new Map([["schematics/small_hut.json", jsonBlueprint("hut", 3)]]));
    const library = new BlueprintLibrary({ plans: new BuildPlanStore(), game: () => game });
    const plan = await library.load("game:schematics/small_hut.json");
    expect(plan.blocks).toHaveLength(3);
    expect(plan.confirmed).toBe(true);
    await library.load("game:schematics/small_hut.json");
    expect(game.reads).toBe(1);
    const entry = (await library.list()).blueprints.find((item) => item.origin === "game");
    expect(entry).toMatchObject({ blockCount: 3, size: { x: 1, y: 3, z: 1 } });
  });

  it("keeps parsed blueprint copies out of the imported list", async () => {
    const plans = new BuildPlanStore();
    const game = new FakeGame(new Map([["schematics/hut.json", jsonBlueprint("hut")]]));
    const library = new BlueprintLibrary({ plans, game: () => game });
    await library.load("game:schematics/hut.json");
    expect((await library.list()).blueprints.filter((entry) => entry.origin === "imported")).toEqual([]);
  });

  it("refuses paths outside a local folder and unknown ids", async () => {
    const directory = await mkdtemp(path.join(os.tmpdir(), "mc-bp-"));
    directories.push(directory);
    const library = new BlueprintLibrary({ plans: new BuildPlanStore(), localDirectories: [directory], game: () => null });
    await expect(library.load("local:0/../secret.json")).rejects.toMatchObject({ code: "BLUEPRINT_NOT_FOUND" });
    await expect(library.load("local:5/a.json")).rejects.toMatchObject({ code: "BLUEPRINT_NOT_FOUND" });
    await expect(library.load("whatever")).rejects.toMatchObject({ code: "BLUEPRINT_NOT_FOUND" });
    await expect(library.load("game:schematics/a.nbt")).rejects.toMatchObject({ code: "GAME_NOT_CONNECTED" });
    expect((await library.list()).warnings[0]).toMatch(/没有连接/u);
  });

  it("explains a broken file instead of crashing", async () => {
    const game = new FakeGame(new Map([["schematics/broken.nbt", Buffer.from("not nbt")]]));
    const library = new BlueprintLibrary({ plans: new BuildPlanStore(), game: () => game });
    await expect(library.load("game:schematics/broken.nbt")).rejects.toMatchObject({ code: "BLUEPRINT_PARSE_FAILED" });
  });
});
