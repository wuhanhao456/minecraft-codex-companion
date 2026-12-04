import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { CompanionProfileStore, DEFAULT_COMPANION_NAME } from "./companion-profile.js";

const directories: string[] = [];

async function stateDirectory(): Promise<string> {
  const directory = await mkdtemp(path.join(os.tmpdir(), "mc-profile-"));
  directories.push(directory);
  return directory;
}

afterEach(async () => {
  await Promise.all(directories.splice(0).map((directory) => rm(directory, { recursive: true, force: true })));
});

describe("CompanionProfileStore", () => {
  it("starts with a neutral placeholder that asks the AI to choose", () => {
    const store = new CompanionProfileStore();
    expect(store.get()).toMatchObject({ name: DEFAULT_COMPANION_NAME, setBy: "default" });
    expect(store.needsSetup()).toBe(true);
  });

  it("keeps unspecified fields when the AI changes only some", async () => {
    const directory = await stateDirectory();
    const store = new CompanionProfileStore(directory);
    store.update({ name: "Pip", persona: "爱讲冷笑话", model: "fox" });
    store.update({ model: "" });
    expect(store.get()).toMatchObject({ name: "Pip", persona: "爱讲冷笑话", model: "", setBy: "agent" });
    expect(JSON.parse(await readFile(path.join(directory, "companion-profile.json"), "utf8"))).toMatchObject({ name: "Pip" });
    expect(new CompanionProfileStore(directory).get().name).toBe("Pip");
  });

  it("rejects names that are too long", () => {
    expect(() => new CompanionProfileStore().update({ name: "x".repeat(40) })).toThrow();
  });

  it("imports a custom name from the old chat settings once", async () => {
    const directory = await stateDirectory();
    await writeFile(path.join(directory, "chat-settings.json"), JSON.stringify({
      selectedCompanionName: "Luna",
      profiles: [{ companionName: "Luna", persona: { displayName: "Luna", personality: "温柔", speakingStyle: "简短" } }],
    }));
    const store = new CompanionProfileStore(directory);
    expect(store.get()).toMatchObject({ name: "Luna", persona: "温柔\n简短", setBy: "dashboard" });
    expect(store.needsSetup()).toBe(false);
  });

  it("does not keep an old placeholder name such as Codex", async () => {
    const directory = await stateDirectory();
    await writeFile(path.join(directory, "chat-settings.json"), JSON.stringify({
      profiles: [{ companionName: "Codex", persona: { displayName: "Codex" } }],
    }));
    expect(new CompanionProfileStore(directory).needsSetup()).toBe(true);
  });
});
