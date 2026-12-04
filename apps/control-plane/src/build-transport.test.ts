import { gunzipSync } from "node:zlib";
import { describe, expect, it } from "vitest";
import { BuildPlanStore } from "./build-plan-store.js";
import { BUILTIN_BUILD_IDS } from "./builtin-content.js";
import { packBuildPlan } from "./build-transport.js";

describe("packBuildPlan", () => {
  it("round-trips every block through the palette and int32 cells", () => {
    const plan = new BuildPlanStore().get(BUILTIN_BUILD_IDS.basicShelter);
    const packed = packBuildPlan(plan);
    expect(packed).not.toHaveProperty("blocks");
    expect(packed.packedBlocks.count).toBe(plan.blocks.length);
    const cells = gunzipSync(Buffer.from(packed.packedBlocks.data, "base64"));
    expect(cells.length).toBe(plan.blocks.length * 16);
    const decoded = plan.blocks.map((_, index) => {
      const offset = index * 16;
      const entry = packed.packedBlocks.palette[cells.readInt32BE(offset + 12)]!;
      return {
        position: { x: cells.readInt32BE(offset), y: cells.readInt32BE(offset + 4), z: cells.readInt32BE(offset + 8) },
        blockId: entry.blockId,
        properties: entry.properties,
      };
    });
    expect(decoded).toEqual(plan.blocks.map((block) => ({ ...block, properties: block.properties ?? {} })));
    expect(packed.packedBlocks.palette.length).toBeLessThan(plan.blocks.length);
  });

  it("keeps a large plan small enough for one bridge message", () => {
    const blocks = Array.from({ length: 100_000 }, (_, index) => ({
      position: { x: index % 100, y: Math.floor(index / 10_000), z: Math.floor(index / 100) % 100 },
      blockId: index % 7 === 0 ? "minecraft:glass" : "minecraft:stone_bricks",
      properties: {},
    }));
    const plan = new BuildPlanStore().preview({ name: "big", source: "json", origin: { x: 0, y: 0, z: 0 }, blocks });
    const message = JSON.stringify(packBuildPlan(plan));
    expect(message.length).toBeLessThan(1024 * 1024);
  });
});
