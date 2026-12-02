import { describe, expect, it } from "vitest";
import { compactMarkedTargets, markedTargetPromptLinesZh } from "./planner-guidance.js";

function mark(index: number, extra: Record<string, unknown> = {}) {
  return {
    id: `m${index}`,
    index,
    kind: "block" as const,
    label: `目标${index}`,
    typeId: "minecraft:chest",
    dimension: "minecraft:overworld",
    position: { x: index + 0.5432, y: 64, z: 1.25 },
    present: true,
    markedAt: "2026-12-01T00:00:00.000Z",
    facts: [],
    details: {},
    ...extra,
  };
}

describe("marked target prompt lines", () => {
  it("adds nothing when the player marked nothing", () => {
    expect(markedTargetPromptLinesZh(undefined)).toEqual([]);
    expect(markedTargetPromptLinesZh([])).toEqual([]);
  });

  it("keeps the newest marks with references, block positions and trimmed facts", () => {
    const marks = Array.from({ length: 10 }, (_, i) => mark(i + 1));
    marks[9] = mark(10, {
      blockPosition: { x: 10, y: 64, z: 1 },
      facts: Array.from({ length: 9 }, (_, i) => `事实${i}`.padEnd(200, "x")),
      present: false,
    });
    const compact = compactMarkedTargets(marks);
    expect(compact).toHaveLength(8);
    expect(compact[0]).toMatchObject({ ref: "#3", position: { x: 3.5 } });
    expect(compact[7]).toMatchObject({ ref: "#10", blockPosition: { x: 10, y: 64, z: 1 }, present: false });
    expect(compact[7]).not.toHaveProperty("position");
    expect((compact[7]!.facts as string[])).toHaveLength(6);
    expect((compact[7]!.facts as string[])[0]!.length).toBe(120);
    const lines = markedTargetPromptLinesZh(marks);
    expect(lines).toHaveLength(2);
    expect(lines[0]).toContain("标记");
    expect(lines[1]).toContain("\"ref\":\"#10\"");
  });
});
