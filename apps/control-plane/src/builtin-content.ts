import type { BuildBlock, BuildPlanDraft } from "@mc/protocol";

export const BUILTIN_CONTENT_AUTHOR = "wu's Wayfellow contributors";
export const BUILTIN_CONTENT_LICENSE = "CC0-1.0";
export const BUILTIN_CONTENT_VERSION = "1.0.0";

export const BUILTIN_BUILD_IDS = {
  cobblestoneGenerator: "00000000-0000-4000-8000-000000000101",
  basicShelter: "00000000-0000-4000-8000-000000000102",
  cropFarm: "00000000-0000-4000-8000-000000000103",
  storageRoom: "00000000-0000-4000-8000-000000000104",
  stoneCottage: "00000000-0000-4000-8000-000000000105",
  animalPen: "00000000-0000-4000-8000-000000000106",
  watchtower: "00000000-0000-4000-8000-000000000107",
  mobFarm: "00000000-0000-4000-8000-000000000108",
  treeFarm: "00000000-0000-4000-8000-000000000109",
} as const;

export interface BuiltInBuildTemplate {
  id: string;
  name: string;
  draft: BuildPlanDraft;
}

function block(x: number, y: number, z: number, blockId: string, properties: Record<string, string> = {}): BuildBlock {
  return { position: { x, y, z }, blockId, properties };
}

function rectangularFloor(width: number, depth: number, blockId: string): BuildBlock[] {
  const blocks: BuildBlock[] = [];
  for (let z = 0; z < depth; z += 1) {
    for (let x = 0; x < width; x += 1) blocks.push(block(x, 0, z, blockId));
  }
  return blocks;
}

function basicShelterBlocks(): BuildBlock[] {
  const blocks = rectangularFloor(7, 7, "minecraft:oak_planks");
  for (let y = 1; y <= 3; y += 1) {
    for (let x = 0; x < 7; x += 1) {
      if (!(x === 3 && y <= 2)) blocks.push(block(x, y, 0, "minecraft:oak_planks"));
      blocks.push(block(x, y, 6, "minecraft:oak_planks"));
    }
    for (let z = 1; z < 6; z += 1) {
      blocks.push(block(0, y, z, "minecraft:oak_planks"));
      blocks.push(block(6, y, z, "minecraft:oak_planks"));
    }
  }
  // Windows are data-only block states; no block-entity NBT is accepted.
  for (const [x, z] of [[0, 3], [6, 3], [3, 6]] as const) {
    const index = blocks.findIndex((entry) => entry.position.x === x && entry.position.y === 2 && entry.position.z === z);
    if (index >= 0) blocks[index] = block(x, 2, z, "minecraft:glass");
  }
  for (let z = 0; z < 7; z += 1) {
    for (let x = 0; x < 7; x += 1) blocks.push(block(x, 4, z, "minecraft:oak_slab", { type: "bottom", waterlogged: "false" }));
  }
  return blocks;
}

function cropFarmBlocks(): BuildBlock[] {
  const blocks: BuildBlock[] = [];
  for (let z = 0; z < 9; z += 1) {
    for (let x = 0; x < 9; x += 1) {
      const border = x === 0 || x === 8 || z === 0 || z === 8;
      blocks.push(block(x, 0, z, border ? "minecraft:oak_planks" : "minecraft:dirt"));
    }
  }
  // A safe dry irrigation channel. Fluid placement remains an explicit in-game action.
  for (let z = 1; z < 8; z += 1) {
    const index = blocks.findIndex((entry) => entry.position.x === 4 && entry.position.z === z);
    if (index >= 0) blocks[index] = block(4, 0, z, "minecraft:oak_slab", { type: "bottom", waterlogged: "false" });
  }
  return blocks;
}

function storageRoomBlocks(): BuildBlock[] {
  const blocks = rectangularFloor(7, 5, "minecraft:cobblestone");
  for (let y = 1; y <= 3; y += 1) {
    for (let x = 0; x < 7; x += 1) {
      if (!(x === 3 && y <= 2)) blocks.push(block(x, y, 0, "minecraft:oak_planks"));
      blocks.push(block(x, y, 4, "minecraft:oak_planks"));
    }
    for (let z = 1; z < 4; z += 1) {
      blocks.push(block(0, y, z, "minecraft:oak_planks"));
      blocks.push(block(6, y, z, "minecraft:oak_planks"));
    }
  }
  for (let z = 0; z < 5; z += 1) {
    for (let x = 0; x < 7; x += 1) blocks.push(block(x, 4, z, "minecraft:oak_slab", { type: "bottom", waterlogged: "false" }));
  }
  for (const [x, z] of [[1, 1], [1, 2], [1, 3], [5, 1], [5, 2], [5, 3]] as const) {
    blocks.push(block(x, 1, z, "minecraft:barrel", { facing: "up", open: "false" }));
  }
  return blocks;
}

function cobblestoneGeneratorBlocks(): BuildBlock[] {
  // Water drops into x=2 instead of spreading toward the lava. The lava then
  // flows from x=4 into x=3 and forms a mineable cobblestone block there.
  return [
    ...rectangularFloor(7, 3, "minecraft:cobblestone"),
    ...Array.from({ length: 7 }, (_, x) => block(x, 1, 0, "minecraft:cobblestone")),
    ...Array.from({ length: 7 }, (_, x) => block(x, 1, 2, "minecraft:cobblestone")),
    ...[0, 1, 4, 5, 6].map((x) => block(x, 1, 1, "minecraft:cobblestone")),
    // A replaceable cobblestone backstop keeps the generator survival-safe;
    // requiring obsidian here made the built-in skill impossible to complete
    // from its documented bucket-only special prerequisites.
    block(3, 1, 1, "minecraft:cobblestone"),
    ...Array.from({ length: 7 }, (_, x) => block(x, 2, 0, "minecraft:cobblestone")),
    ...Array.from({ length: 7 }, (_, x) => block(x, 2, 2, "minecraft:cobblestone")),
    block(0, 2, 1, "minecraft:cobblestone"),
    block(6, 2, 1, "minecraft:cobblestone"),
    block(1, 2, 1, "minecraft:water", { level: "0" }),
    block(4, 2, 1, "minecraft:lava", { level: "0" }),
  ];
}

function stoneCottageBlocks(): BuildBlock[] {
  const blocks = rectangularFloor(7, 7, "minecraft:stone_bricks");
  for (let y = 1; y <= 3; y += 1) {
    for (let x = 0; x < 7; x += 1) {
      if (!(x === 3 && y <= 2)) {
        const window = x === 3 && y === 2;
        blocks.push(block(x, y, 0, window ? "minecraft:glass" : "minecraft:stone_bricks"));
      }
      blocks.push(block(x, y, 6, x === 3 && y === 2 ? "minecraft:glass" : "minecraft:stone_bricks"));
    }
    for (let z = 1; z < 6; z += 1) {
      const window = z === 3 && y === 2;
      blocks.push(block(0, y, z, window ? "minecraft:glass" : "minecraft:stone_bricks"));
      blocks.push(block(6, y, z, window ? "minecraft:glass" : "minecraft:stone_bricks"));
    }
  }
  for (let z = 0; z < 7; z += 1) {
    for (let x = 0; x < 7; x += 1) {
      blocks.push(block(x, 4, z, "minecraft:stone_brick_slab", { type: "bottom", waterlogged: "false" }));
    }
  }
  return blocks;
}

function animalPenBlocks(): BuildBlock[] {
  const blocks: BuildBlock[] = [];
  for (let x = 0; x < 9; x += 1) {
    if (x === 4) {
      blocks.push(block(x, 0, 0, "minecraft:oak_fence_gate", {
        facing: "south", in_wall: "false", open: "false",
      }));
    } else {
      blocks.push(block(x, 0, 0, "minecraft:oak_fence"));
    }
    blocks.push(block(x, 0, 8, "minecraft:oak_fence"));
  }
  for (let z = 1; z < 8; z += 1) {
    blocks.push(block(0, 0, z, "minecraft:oak_fence"));
    blocks.push(block(8, 0, z, "minecraft:oak_fence"));
  }
  return blocks;
}

function watchtowerBlocks(): BuildBlock[] {
  const blocks = rectangularFloor(5, 5, "minecraft:cobblestone");
  for (let y = 1; y <= 8; y += 1) {
    if (y !== 4 && y !== 8) {
      for (const [x, z] of [[0, 0], [4, 0], [0, 4], [4, 4]] as const) {
        blocks.push(block(x, y, z, "minecraft:oak_log", { axis: "y" }));
      }
    }
    if (y !== 4 && y !== 8) blocks.push(block(2, y, 0, "minecraft:oak_planks"));
    if (y <= 7) {
      blocks.push(block(2, y, 1, "minecraft:ladder", { facing: "south", waterlogged: "false" }));
    }
  }
  for (const y of [4, 8]) {
    for (let z = 0; z < 5; z += 1) {
      for (let x = 0; x < 5; x += 1) {
        if (!(x === 2 && z === 1)) blocks.push(block(x, y, z, "minecraft:oak_planks"));
      }
    }
  }
  for (let x = 0; x < 5; x += 1) {
    blocks.push(block(x, 9, 0, "minecraft:oak_fence"));
    blocks.push(block(x, 9, 4, "minecraft:oak_fence"));
  }
  for (let z = 1; z < 4; z += 1) {
    blocks.push(block(0, 9, z, "minecraft:oak_fence"));
    blocks.push(block(4, 9, z, "minecraft:oak_fence"));
  }
  return blocks;
}

function mobFarmBlocks(): BuildBlock[] {
  const blocks = rectangularFloor(7, 7, "minecraft:cobblestone");
  // A 23-block fall shaft with a two-wide collection opening at its base.
  for (let y = 1; y <= 22; y += 1) {
    for (let x = 2; x <= 5; x += 1) {
      for (let z = 2; z <= 5; z += 1) {
        const chute = (x === 3 || x === 4) && (z === 3 || z === 4);
        const collectionOpening = y <= 2 && z === 2 && (x === 3 || x === 4);
        if (!chute && !collectionOpening) blocks.push(block(x, y, z, "minecraft:cobblestone"));
      }
    }
  }
  // Passive-wander spawning deck. It uses no spawner, commands, NBT or water source.
  for (let x = -4; x <= 9; x += 1) {
    for (let z = -4; z <= 9; z += 1) {
      const chute = (x === 3 || x === 4) && (z === 3 || z === 4);
      if (!chute) blocks.push(block(x, 23, z, "minecraft:cobblestone"));
    }
  }
  for (let y = 24; y <= 26; y += 1) {
    for (let x = -4; x <= 9; x += 1) {
      blocks.push(block(x, y, -4, "minecraft:cobblestone"));
      blocks.push(block(x, y, 9, "minecraft:cobblestone"));
    }
    for (let z = -3; z <= 8; z += 1) {
      blocks.push(block(-4, y, z, "minecraft:cobblestone"));
      blocks.push(block(9, y, z, "minecraft:cobblestone"));
    }
  }
  for (let x = -4; x <= 9; x += 1) {
    for (let z = -4; z <= 9; z += 1) blocks.push(block(x, 27, z, "minecraft:cobblestone"));
  }
  return blocks;
}

function treeFarmBlocks(): BuildBlock[] {
  const blocks: BuildBlock[] = [];
  const planting = new Set(["2,2", "5,2", "8,2", "11,2", "2,6", "5,6", "8,6", "11,6"]);
  for (let z = 0; z < 9; z += 1) {
    for (let x = 0; x < 13; x += 1) {
      const border = x === 0 || x === 12 || z === 0 || z === 8;
      const blockId = border
        ? "minecraft:cobblestone"
        : planting.has(`${x},${z}`)
          ? "minecraft:dirt"
          : "minecraft:oak_planks";
      blocks.push(block(x, 0, z, blockId));
    }
  }
  return blocks;
}

export const BUILTIN_BUILD_TEMPLATES: readonly BuiltInBuildTemplate[] = [
  {
    id: BUILTIN_BUILD_IDS.cobblestoneGenerator,
    name: "安全基础刷石机（自动放置流体）",
    draft: { name: "安全基础刷石机（自动放置流体）", source: "demo", origin: { x: 0, y: 0, z: 0 }, blocks: cobblestoneGeneratorBlocks() },
  },
  {
    id: BUILTIN_BUILD_IDS.basicShelter,
    name: "七格基础住宅",
    draft: { name: "七格基础住宅", source: "demo", origin: { x: 0, y: 0, z: 0 }, blocks: basicShelterBlocks() },
  },
  {
    id: BUILTIN_BUILD_IDS.cropFarm,
    name: "九格安全农田",
    draft: { name: "九格安全农田", source: "demo", origin: { x: 0, y: 0, z: 0 }, blocks: cropFarmBlocks() },
  },
  {
    id: BUILTIN_BUILD_IDS.storageRoom,
    name: "分类仓库",
    draft: { name: "分类仓库", source: "demo", origin: { x: 0, y: 0, z: 0 }, blocks: storageRoomBlocks() },
  },
  {
    id: BUILTIN_BUILD_IDS.stoneCottage,
    name: "石砖小屋",
    draft: { name: "石砖小屋", source: "demo", origin: { x: 0, y: 0, z: 0 }, blocks: stoneCottageBlocks() },
  },
  {
    id: BUILTIN_BUILD_IDS.animalPen,
    name: "九格动物围栏",
    draft: { name: "九格动物围栏", source: "demo", origin: { x: 0, y: 0, z: 0 }, blocks: animalPenBlocks() },
  },
  {
    id: BUILTIN_BUILD_IDS.watchtower,
    name: "木石瞭望塔",
    draft: { name: "木石瞭望塔", source: "demo", origin: { x: 0, y: 0, z: 0 }, blocks: watchtowerBlocks() },
  },
  {
    id: BUILTIN_BUILD_IDS.mobFarm,
    name: "基础黑暗刷怪塔（无刷怪笼）",
    draft: { name: "基础黑暗刷怪塔（无刷怪笼）", source: "demo", origin: { x: 0, y: 0, z: 0 }, blocks: mobFarmBlocks() },
  },
  {
    id: BUILTIN_BUILD_IDS.treeFarm,
    name: "规则自动树场",
    draft: { name: "规则自动树场", source: "demo", origin: { x: 0, y: 0, z: 0 }, blocks: treeFarmBlocks() },
  },
] as const;
