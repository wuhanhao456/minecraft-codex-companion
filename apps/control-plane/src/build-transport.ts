import { gzipSync } from "node:zlib";
import type { BuildPlan, PackedBuildPlan } from "@mc/protocol";

/**
 * Packs a build plan's blocks for the bridge: one palette entry per distinct
 * block state and four big-endian int32 values per block, gzip-compressed.
 * A 100k-block schematic shrinks from ~10 MB of JSON to a few hundred KB.
 */
export function packBuildPlan(plan: BuildPlan): PackedBuildPlan {
  const palette: PackedBuildPlan["packedBlocks"]["palette"] = [];
  const index = new Map<string, number>();
  const cells = Buffer.alloc(plan.blocks.length * 16);
  plan.blocks.forEach((block, position) => {
    const properties = Object.fromEntries(Object.entries(block.properties ?? {}).sort(([left], [right]) => left.localeCompare(right)));
    const key = `${block.blockId}${JSON.stringify(properties)}`;
    let state = index.get(key);
    if (state === undefined) {
      state = palette.length;
      index.set(key, state);
      palette.push({ blockId: block.blockId, properties });
    }
    const offset = position * 16;
    cells.writeInt32BE(block.position.x, offset);
    cells.writeInt32BE(block.position.y, offset + 4);
    cells.writeInt32BE(block.position.z, offset + 8);
    cells.writeInt32BE(state, offset + 12);
  });
  const { blocks: _blocks, ...rest } = plan;
  return {
    ...rest,
    packedBlocks: { palette, count: plan.blocks.length, data: gzipSync(cells, { level: 6 }).toString("base64") },
  };
}
