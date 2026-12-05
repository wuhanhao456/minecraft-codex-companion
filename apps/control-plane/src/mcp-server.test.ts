import { mkdtemp, rm, writeFile } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { InMemoryTransport } from "@modelcontextprotocol/sdk/inMemory.js";
import type { Transport } from "@modelcontextprotocol/sdk/shared/transport.js";
import type { BridgeCommand, BridgeFileEntry, BridgeFileKind, TaskRecord } from "@mc/protocol";
import { afterEach, describe, expect, it } from "vitest";
import type { TaskCallbacks } from "./backend.js";
import { BlueprintLibrary } from "./blueprints.js";
import { BUILTIN_BUILD_IDS } from "./builtin-content.js";
import { ControlService } from "./control-service.js";
import { createMinecraftMcpServer } from "./mcp-server.js";
import { SimulatorBackend } from "./simulator-backend.js";

class TestBackend extends SimulatorBackend {
  readonly commands: BridgeCommand[] = [];
  readonly said: string[] = [];
  readonly started: TaskRecord[] = [];

  override runTask(task: TaskRecord, _callbacks: TaskCallbacks, signal: AbortSignal): Promise<string> {
    this.started.push(task);
    return new Promise((_resolve, reject) => signal.addEventListener("abort", () => reject(new Error("stopped")), { once: true }));
  }

  override async sendChat(message: string): Promise<void> {
    this.said.push(message);
  }

  async sendBridgeCommand(command: BridgeCommand): Promise<void> {
    this.commands.push(command);
  }

  supportsFiles(): boolean {
    return true;
  }

  async listFiles(kind: BridgeFileKind): Promise<BridgeFileEntry[]> {
    return kind === "models" ? [{ path: "fox", root: "models", size: 10 }] : [];
  }

  async readFile(): Promise<Buffer> {
    throw new Error("not used");
  }
}

const clients: Client[] = [];
const directories: string[] = [];

afterEach(async () => {
  await Promise.all(clients.splice(0).map((client) => client.close()));
  await Promise.all(directories.splice(0).map((directory) => rm(directory, { recursive: true, force: true })));
});

async function setup(options: { connect?: boolean; localDirectory?: string } = {}) {
  const service = new ControlService();
  const backend = new TestBackend("wayfellow", "Wayfellow");
  if (options.connect !== false) service.registerBackend(backend);
  const blueprints = new BlueprintLibrary({
    plans: service.buildPlans,
    localDirectories: options.localDirectory ? [options.localDirectory] : [],
    game: () => null,
  });
  const activity: Array<string | undefined> = [];
  const server = createMinecraftMcpServer({ service, blueprints, onActivity: (name) => activity.push(name) });
  const client = new Client({ name: "any-agent", version: "1.0.0" });
  const [clientTransport, serverTransport] = InMemoryTransport.createLinkedPair();
  await Promise.all([
    server.connect(serverTransport as unknown as Transport),
    client.connect(clientTransport as unknown as Transport),
  ]);
  clients.push(client);
  return { service, backend, client, activity };
}

async function call(client: Client, name: string, args: Record<string, unknown> = {}) {
  const result = await client.callTool({ name, arguments: args });
  return result as { isError?: boolean; structuredContent?: Record<string, any>; content: Array<{ text: string }> };
}

describe("Minecraft MCP server", () => {
  it("exposes one small tool set for every agent", async () => {
    const { client } = await setup();
    const tools = (await client.listTools()).tools.map((tool) => tool.name).sort();
    expect(tools).toEqual([
      "mc_acquisition_plan",
      "mc_build",
      "mc_cancel_task",
      "mc_control",
      "mc_do",
      "mc_find_item",
      "mc_inspect_blueprint",
      "mc_item_sources",
      "mc_list_blueprints",
      "mc_list_models",
      "mc_observe",
      "mc_recipe_lookup",
      "mc_retry_task",
      "mc_say",
      "mc_set_profile",
      "mc_status",
      "mc_stop",
      "mc_task",
      "mc_wait_events",
    ]);
    expect(client.getInstructions()).toContain("mc_set_profile");
  });

  it("asks the agent to set up its own profile, then remembers it", async () => {
    const { client, backend, activity } = await setup();
    const before = await call(client, "mc_status");
    expect(before.structuredContent?.profile).toMatchObject({ needsSetup: true });
    expect(activity).toContain("any-agent");

    const set = await call(client, "mc_set_profile", { name: "Pip", persona: "话不多的向导", model: "fox" });
    expect(set.isError).toBeFalsy();
    expect(backend.commands).toContainEqual({ type: "set-profile", name: "Pip", model: "fox" });

    const after = await call(client, "mc_status");
    expect(after.structuredContent?.profile).toMatchObject({ name: "Pip", needsSetup: false });
    expect((await call(client, "mc_list_models")).structuredContent?.models).toEqual(["fox"]);
  });

  it("reports a missing game instead of failing", async () => {
    const { client } = await setup({ connect: false });
    const status = await call(client, "mc_status");
    expect(status.structuredContent).toMatchObject({ connected: false });
    const observe = await call(client, "mc_observe");
    expect(observe.isError).toBe(true);
  });

  it("delivers player chat through mc_wait_events with a cursor", async () => {
    const { client, service } = await setup();
    const cursor = service.inboxSequence();
    const waiting = call(client, "mc_wait_events", { cursor, waitSeconds: 5 });
    service.recordIncomingChat({ companionId: "wayfellow", sender: "Player", message: "去砍点木头" });
    const result = await waiting;
    expect(result.structuredContent?.events).toEqual([expect.objectContaining({ kind: "chat", text: "去砍点木头" })]);
    expect(result.structuredContent?.cursor).toBe(service.inboxSequence());

    const empty = await call(client, "mc_wait_events", { cursor: result.structuredContent?.cursor, waitSeconds: 0 });
    expect(empty.structuredContent).toMatchObject({ events: [], timedOut: true });
  });

  it("reports chatChannel polling state accurately in mc_status", async () => {
    const { client, service } = await setup();

    // Initially neither wake nor mc_wait_events polling is active.
    const initial = await call(client, "mc_status");
    expect(initial.structuredContent?.chatChannel).toMatchObject({
      mode: "local-only",
      aiConnected: false,
      eventPolling: false,
      activeEventWaiters: 0,
    });
    expect(initial.structuredContent?.chatChannel.warning).toContain("聊天链路未接上");

    // One-off waitSeconds=0 peeks must not mark polling as active.
    await call(client, "mc_wait_events", { cursor: service.inboxSequence(), waitSeconds: 0 });
    const afterPeek = await call(client, "mc_status");
    expect(afterPeek.structuredContent?.chatChannel).toMatchObject({
      aiConnected: false,
      eventPolling: false,
    });

    // While an active mc_wait_events long-poll is waiting, chatChannel becomes connected.
    const waiting = call(client, "mc_wait_events", { cursor: service.inboxSequence(), waitSeconds: 5 });
    await new Promise((resolve) => setTimeout(resolve, 10));
    const duringPoll = await call(client, "mc_status");
    expect(duringPoll.structuredContent?.chatChannel).toMatchObject({
      mode: "ai-polling",
      aiConnected: true,
      eventPolling: true,
      activeEventWaiters: 1,
      warning: null,
    });

    service.recordIncomingChat({ companionId: "wayfellow", sender: "Player", message: "hello" });
    await waiting;
  });

  it("recovers an agent cursor across a control-program restart", async () => {
    const { client, service } = await setup();
    service.recordIncomingChat({ companionId: "wayfellow", sender: "Player", message: "第一句" });
    const kept = (await call(client, "mc_wait_events", { waitSeconds: 0 })).structuredContent?.cursor as number;
    // A fresh process numbers its events above anything the old one handed out.
    const restarted = new ControlService();
    expect(restarted.inboxSequence()).toBeGreaterThanOrEqual(kept);
    // A cursor from the future (clock moved back) falls back to recent events.
    const stale = await call(client, "mc_wait_events", { cursor: service.inboxSequence() + 1_000_000, waitSeconds: 0 });
    expect(stale.structuredContent?.events).toEqual(expect.arrayContaining([expect.objectContaining({ text: "第一句" })]));
  });

  it("speaks, queues tasks and stops", async () => {
    const { client, backend } = await setup();
    await call(client, "mc_say", { message: "来了" });
    expect(backend.said).toEqual(["来了"]);

    const queued = await call(client, "mc_do", { spec: { kind: "follow", player: "Player", distance: 3, requestedBy: "Player" } });
    const taskId = queued.structuredContent?.task.id as string;
    expect(taskId).toMatch(/^[0-9a-f-]{36}$/u);
    const checked = await call(client, "mc_task", { taskId });
    expect(checked.structuredContent).toMatchObject({ timedOut: true });

    await call(client, "mc_stop");
    expect((await call(client, "mc_task", { taskId })).structuredContent?.task.status).toBe("cancelled");
  });

  it("lists, inspects and builds a built-in blueprint next to the companion", async () => {
    const { client, backend } = await setup();
    const list = await call(client, "mc_list_blueprints", { query: "" });
    const entries = list.structuredContent?.blueprints as Array<{ id: string; origin: string }>;
    const shelter = entries.find((entry) => entry.id === `plan:${BUILTIN_BUILD_IDS.basicShelter}`);
    expect(shelter).toMatchObject({ origin: "built-in" });

    const inspected = await call(client, "mc_inspect_blueprint", { id: shelter!.id, layer: 0 });
    expect(inspected.structuredContent?.requiredItems).toHaveProperty("minecraft:oak_planks");
    expect(inspected.structuredContent?.missing).toHaveProperty("minecraft:oak_planks");
    expect((inspected.structuredContent?.layer.rows as string[]).length).toBeGreaterThan(0);

    const built = await call(client, "mc_build", { id: shelter!.id, at: { x: 10, y: 70, z: 10 } });
    expect(built.isError).toBeFalsy();
    await new Promise((resolve) => setTimeout(resolve, 10));
    expect(backend.started.at(-1)?.spec).toMatchObject({
      kind: "build",
      planId: BUILTIN_BUILD_IDS.basicShelter,
      placement: "companion",
      placementAnchor: { x: 10, y: 70, z: 10 },
    });
  });

  it("builds a local schematic file at an exact position", async () => {
    const directory = await mkdtemp(path.join(os.tmpdir(), "mc-mcp-bp-"));
    directories.push(directory);
    await writeFile(path.join(directory, "tower.json"), JSON.stringify({
      name: "tower",
      blocks: [
        { position: { x: 0, y: 0, z: 0 }, blockId: "minecraft:stone" },
        { position: { x: 0, y: 1, z: 0 }, blockId: "minecraft:stone" },
      ],
    }));
    const { client, backend } = await setup({ localDirectory: directory });
    const list = await call(client, "mc_list_blueprints", { query: "tower" });
    const tower = (list.structuredContent?.blueprints as Array<{ id: string; origin: string }>)[0];
    expect(tower).toMatchObject({ origin: "local" });

    const built = await call(client, "mc_build", { id: tower!.id, at: { x: 1, y: 2, z: 3 }, exactY: true });
    expect(built.isError).toBeFalsy();
    await new Promise((resolve) => setTimeout(resolve, 10));
    expect(backend.started.at(-1)?.spec).toMatchObject({ kind: "build", placement: "plan-origin" });
  });

  it("returns readable errors for bad blueprint ids", async () => {
    const { client } = await setup();
    const result = await call(client, "mc_inspect_blueprint", { id: "local:9/nothing.nbt" });
    expect(result.isError).toBe(true);
    expect(result.content[0]!.text.length).toBeGreaterThan(0);
  });
});
