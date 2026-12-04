import { randomUUID } from "node:crypto";
import { mkdtemp, rm, writeFile } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { TaskJournal } from "./task-journal.js";

const directories: string[] = [];
afterEach(async () => {
  await Promise.all(directories.splice(0).map((directory) => rm(directory, { recursive: true, force: true })));
});

function record(spec: Record<string, unknown>, status = "running") {
  return {
    id: randomUUID(),
    companionId: "wayfellow",
    spec,
    status,
    progress: 0.5,
    message: "",
    createdAt: new Date().toISOString(),
    startedAt: null,
    finishedAt: null,
    error: null,
  };
}

describe("task journal", () => {
  it("keeps supported tasks when an older version wrote kinds that no longer exist", async () => {
    const directory = await mkdtemp(path.join(os.tmpdir(), "mc-journal-"));
    directories.push(directory);
    const kept = record({ kind: "move", target: { x: 1, y: 64, z: 2 }, requestedBy: "wu" });
    await writeFile(path.join(directory, "task-journal.json"), JSON.stringify({
      version: 1,
      tasks: [
        { task: record({ kind: "dragon-feed", requestedBy: "wu" }), owner: "local" },
        { task: kept, owner: "agent" },
      ],
    }));
    const entries = new TaskJournal(directory).load();
    expect(entries.map((entry) => entry.task.id)).toEqual([kept.id]);
    expect(entries[0]).toMatchObject({ owner: "agent", terminalNotified: false });
  });
});
