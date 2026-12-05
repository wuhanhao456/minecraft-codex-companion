import { describe, expect, it } from "vitest";
import { PROTOCOL_VERSION, bridgeMessageSchema, buildPlanDraftSchema, buildPlanSchema, taskRecordSchema, taskSpecSchema, worldSnapshotSchema } from "./index.js";

describe("protocol schemas", () => {

  it("applies safe defaults to follow tasks", () => {
    const task = taskSpecSchema.parse({ kind: "follow", player: "PlayerOne" });
    if (task.kind !== "follow") throw new Error("Expected a follow task");
    expect(task.distance).toBe(3);
    expect(task.requestedBy).toBe("user");
  });

  it("preserves an explicit scheduler priority", () => {
    expect(taskSpecSchema.parse({
      kind: "gather",
      itemId: "#minecraft:logs",
      count: 16,
      priority: 40,
    })).toMatchObject({ priority: 40 });
    expect(() => taskSpecSchema.parse({
      kind: "combat",
      targetType: "minecraft:zombie",
      priority: 1001,
    })).toThrow();
  });

  it("supports walk-only gather tasks for local movement verification", () => {
    expect(taskSpecSchema.parse({
      kind: "gather",
      itemId: "#minecraft:logs",
      count: 1,
    })).not.toHaveProperty("movement");
    expect(taskSpecSchema.parse({
      kind: "gather",
      itemId: "#minecraft:logs",
      count: 1,
      movement: "walk",
    })).toMatchObject({ movement: "walk" });
    expect(() => taskSpecSchema.parse({
      kind: "gather",
      itemId: "#minecraft:logs",
      count: 1,
      movement: "teleport",
    })).toThrow();
  });

  it("distinguishes newly acquired gather counts from inventory reserve targets", () => {
    expect(taskSpecSchema.parse({
      kind: "gather",
      itemId: "#minecraft:logs",
      count: 64,
    })).not.toHaveProperty("countMode");
    expect(taskSpecSchema.parse({
      kind: "gather",
      itemId: "#minecraft:logs",
      count: 64,
      countMode: "acquire",
    })).toMatchObject({ countMode: "acquire" });
    expect(taskSpecSchema.parse({
      kind: "gather",
      itemId: "#minecraft:logs",
      count: 64,
      countMode: "inventory-total",
    })).toMatchObject({ countMode: "inventory-total" });
    expect(() => taskSpecSchema.parse({
      kind: "gather",
      itemId: "#minecraft:logs",
      count: 64,
      countMode: "inventory-delta",
    })).toThrow();
  });

  it("preserves a bounded player-built home scan and its 24-block home circle", () => {
    expect(worldSnapshotSchema.shape.homeState.unwrap().parse({
      dimension: "minecraft:overworld",
      position: { x: 10, y: 64, z: 12 },
      temporary: false,
      bounds: {
        min: { x: 3, y: 63, z: 5 },
        max: { x: 18, y: 72, z: 20 },
      },
      coreRadius: 24,
      boundarySource: "enclosed-scan",
      confidence: 0.9,
    })).toMatchObject({
      coreRadius: 24,
      boundarySource: "enclosed-scan",
      bounds: { min: { x: 3, y: 63, z: 5 }, max: { x: 18, y: 72, z: 20 } },
    });
  });

  it("rejects impossible health snapshots", () => {
    expect(() => worldSnapshotSchema.parse({ health: -1 })).toThrow();
  });

  it("distinguishes the death screen from other client UI states", () => {
    expect(worldSnapshotSchema.shape.clientUiState.unwrap().parse("death")).toBe("death");
    expect(() => worldSnapshotSchema.shape.clientUiState.unwrap().parse("unknown-screen")).toThrow();
  });

  it("preserves an optional source dimension on move tasks", () => {
    expect(taskSpecSchema.parse({
      kind: "move",
      target: { x: 1, y: 64, z: 2 },
      dimension: "minecraft:overworld",
    })).toMatchObject({
      kind: "move",
      dimension: "minecraft:overworld",
    });
  });

  it("keeps legacy exact-move tolerances valid on the wire", () => {
    expect(taskSpecSchema.parse({
      kind: "move",
      target: { x: 1, y: 64, z: 2 },
    })).not.toHaveProperty("arrivalTolerance");
    expect(taskSpecSchema.parse({
      kind: "move",
      target: { x: 1, y: 64, z: 2 },
      arrivalTolerance: 0.35,
      arrivalMetric: "horizontal",
    })).toMatchObject({ arrivalTolerance: 0.35, arrivalMetric: "horizontal" });
    expect(() => taskSpecSchema.parse({
      kind: "move",
      target: { x: 1, y: 64, z: 2 },
      arrivalTolerance: 0.01,
    })).toThrow();
    expect(() => taskSpecSchema.parse({
      kind: "move",
      target: { x: 1, y: 64, z: 2 },
      arrivalMetric: "taxicab",
    })).toThrow();
  });

  it("normalizes omitted health for non-living nearby entities", () => {
    const snapshot = worldSnapshotSchema.parse({
      sequence: 1,
      capturedAt: "2026-08-01T00:00:00.000Z",
      worldId: "test-world",
      dimension: "minecraft:overworld",
      position: { x: 0, y: 64, z: 0 },
      ownerPosition: { x: 3, y: 64, z: 4 },
      ownerDistance: 5,
      yaw: 0,
      pitch: 0,
      health: 20,
      maxHealth: 20,
      food: 20,
      maxFood: 20,
      saturation: 5,
      materialMode: "creative",
      naturalRegenerationEnabled: true,
      canNaturalRegenerate: false,
      automaticEating: false,
      managedEating: true,
      usingItem: true,
      air: 300,
      gameMode: "creative",
      timeOfDay: 0,
      weather: "clear",
      inventory: [],
      recentItemTransactions: [{
        sequence: 1,
        gameTime: 20,
        taskId: "gather-1",
        action: "gather",
        itemId: "minecraft:coal",
        delta: 26,
        balanceAfter: 26,
      }, {
        sequence: 2,
        gameTime: 40,
        taskId: "craft-1",
        action: "craft",
        itemId: "minecraft:coal",
        delta: -16,
        balanceAfter: 10,
      }],
      nearbyEntities: [{
        id: "item-1",
        type: "minecraft:item",
        name: "Oak Log",
        position: { x: 1, y: 64, z: 1 },
        distance: 1.4,
        disposition: "neutral",
      }],
      status: "ready",
      miningState: {
        phase: "descending",
        itemId: "minecraft:diamond",
        targetY: -58,
        staircaseStep: 19,
        branchIndex: 0,
        branchProgress: 0,
        regionIndex: 0,
        brokenBlocks: 38,
        placedTorches: 2,
        entrance: { x: 4, y: 64, z: 7 },
        lastSafeStand: { x: 23, y: 45, z: 7 },
      },
      clientUiState: "gameplay",
      liveFixtureAck: {
        sequence: 4,
        suite: "dragon",
        mode: "stage-obstacle-book",
        status: "dragon-fixture:obstacle mod=bookofdragons,target=1.0:80.0:2.0,wallMaxX=-6,blocks=162",
      },
    });

    expect(snapshot.nearbyEntities[0]?.health).toBeNull();
    expect(snapshot).toMatchObject({
      maxFood: 20,
      materialMode: "creative",
      naturalRegenerationEnabled: true,
      managedEating: true,
      usingItem: true,
      clientUiState: "gameplay",
      ownerDistance: 5,
    });
    expect(snapshot.recentItemTransactions?.[1]).toMatchObject({ itemId: "minecraft:coal", delta: -16, balanceAfter: 10 });
    expect(snapshot.miningState).toMatchObject({
      phase: "descending",
      itemId: "minecraft:diamond",
      targetY: -58,
      staircaseStep: 19,
      brokenBlocks: 38,
    });

    const waitingSnapshot = worldSnapshotSchema.parse({
      ...snapshot,
      miningState: { ...snapshot.miningState, phase: "waiting-entry" },
    });
    expect(waitingSnapshot.miningState?.phase).toBe("waiting-entry");
  });

  it("rejects invalid inventory transaction history", () => {
    const transaction = worldSnapshotSchema.shape.recentItemTransactions.unwrap().element;
    expect(() => transaction.parse({
      sequence: 1,
      gameTime: 1,
      action: "craft",
      itemId: "minecraft:coal",
      delta: 0,
      balanceAfter: 1,
    })).toThrow();
    expect(() => transaction.parse({
      sequence: 1,
      gameTime: 1,
      action: "craft",
      itemId: "minecraft:coal",
      delta: -1,
      balanceAfter: -1,
    })).toThrow();
  });

  it("limits destructive task quantities", () => {
    expect(taskSpecSchema.parse({ kind: "gather", itemId: "minecraft:stone", count: 16_384 })).toMatchObject({ count: 16_384 });
    expect(() => taskSpecSchema.parse({ kind: "gather", itemId: "minecraft:stone", count: 16_385 })).toThrow();
  });

  it("accepts a locked remote farm anchor across the full outdoor scan radius", () => {
    expect(taskSpecSchema.parse({
      kind: "farm",
      cropId: "minecraft:wheat",
      action: "plant",
      radius: 96,
      placementAnchor: { x: -87, y: 73, z: -138 },
      lockPlacementAnchor: true,
    })).toMatchObject({
      radius: 96,
      placementAnchor: { x: -87, y: 73, z: -138 },
      lockPlacementAnchor: true,
    });
    expect(() => taskSpecSchema.parse({
      kind: "farm",
      cropId: "minecraft:wheat",
      action: "plant",
      radius: 97,
    })).toThrow();
  });

  it("accepts reliable bridge chat IDs while preserving legacy clients", () => {
    const base = {
      type: "chat" as const,
      companionId: "wayfellow-sim",
      sender: "PlayerOne",
      message: "继续任务",
      at: "2026-08-15T00:00:00.000Z",
    };
    expect(bridgeMessageSchema.parse(base)).not.toHaveProperty("messageId");
    expect(bridgeMessageSchema.parse({
      ...base,
      messageId: "00000000-0000-4000-8000-000000000001",
    })).toMatchObject({ messageId: "00000000-0000-4000-8000-000000000001" });
    expect(() => bridgeMessageSchema.parse({ ...base, messageId: "not-a-uuid" })).toThrow();
  });

  it("accepts Forge chat display acknowledgements only with a delivery UUID", () => {
    expect(bridgeMessageSchema.parse({
      type: "chat-delivered",
      companionId: "wayfellow-forge",
      deliveryId: "00000000-0000-4000-8000-000000000002",
    })).toMatchObject({ deliveryId: "00000000-0000-4000-8000-000000000002" });
    expect(() => bridgeMessageSchema.parse({
      type: "chat-delivered",
      companionId: "wayfellow-forge",
      deliveryId: "not-a-uuid",
    })).toThrow();
  });

  it("keeps old build tasks compatible while accepting companion-relative placement", () => {
    expect(taskSpecSchema.parse({ kind: "build", planId: "legacy-plan" })).toMatchObject({
      kind: "build",
      planId: "legacy-plan",
    });
    expect(taskSpecSchema.parse({
      kind: "build",
      planId: "safe-template",
      placement: "companion",
      offset: { x: 3, y: 0, z: 3 },
      placementAnchor: { x: 10, y: 64, z: -4 },
      homeBounds: {
        min: { x: -20, y: 60, z: -20 },
        max: { x: 20, y: 80, z: 20 },
      },
    })).toMatchObject({
      placement: "companion",
      offset: { x: 3, y: 0, z: 3 },
      placementAnchor: { x: 10, y: 64, z: -4 },
    });
  });

  it.each([
    { zone: "residential", minDistance: 8, maxDistance: 24 },
    { zone: "production", minDistance: 16, maxDistance: 40 },
    { zone: "industrial", minDistance: 40, maxDistance: 64 },
  ] as const)("validates the $zone home-compound placement contract", ({ zone, minDistance, maxDistance }) => {
    expect(taskSpecSchema.parse({
      kind: "build",
      planId: `${zone}-template`,
      placement: "companion",
      sitePolicy: "home-compound",
      compoundPlacement: { zone, minDistance, maxDistance },
    })).toMatchObject({
      sitePolicy: "home-compound",
      compoundPlacement: {
        zone,
        minDistance,
        maxDistance,
        facilityClearance: 12,
        terrainPreparation: "light",
        protectedBounds: [],
      },
    });
  });

  it.each([
    {
      label: "fractional coordinate",
      protectedBounds: [{
        min: { x: -16.5, y: 64, z: -16 },
        max: { x: -8, y: 72, z: -8 },
      }],
    },
    {
      label: "inverted axis",
      protectedBounds: [{
        min: { x: -8, y: 64, z: -16 },
        max: { x: -16, y: 72, z: -8 },
      }],
    },
    {
      label: "missing axis",
      protectedBounds: [{
        min: { x: -16, y: 64 },
        max: { x: -8, y: 72, z: -8 },
      }],
    },
    {
      label: "unknown coordinate field",
      protectedBounds: [{
        min: { x: -16, y: 64, z: -16, radius: 12 },
        max: { x: -8, y: 72, z: -8 },
      }],
    },
    {
      label: "more than 64 entries",
      protectedBounds: Array.from({ length: 65 }, (_, index) => ({
        min: { x: index, y: 64, z: index },
        max: { x: index + 1, y: 72, z: index + 1 },
      })),
    },
  ])("rejects malformed protected bounds fail-closed: $label", ({ protectedBounds }) => {
    expect(() => taskSpecSchema.parse({
      kind: "build",
      planId: "protected-bounds-fixture",
      sitePolicy: "home-compound",
      compoundPlacement: {
        zone: "production",
        minDistance: 16,
        maxDistance: 40,
        protectedBounds,
      },
    })).toThrow();
  });

  it.each([
    {
      label: "fractional blueprint Y",
      origin: { x: 0, y: 64, z: 0 },
      position: { x: 0, y: 0.5, z: 0 },
    },
    {
      label: "fractional blueprint origin",
      origin: { x: 0.25, y: 64, z: 0 },
      position: { x: 0, y: 0, z: 0 },
    },
  ])("requires integer block-grid coordinates: $label", ({ origin, position }) => {
    expect(() => buildPlanDraftSchema.parse({
      name: "Integer coordinate fixture",
      source: "json",
      origin,
      blocks: [{ position, blockId: "minecraft:stone", properties: {} }],
    })).toThrow();
  });

  it("requires a complete data-only security manifest on build plans", () => {
    const base = {
      id: "00000000-0000-4000-8000-000000000101",
      name: "Safe template",
      source: "demo",
      origin: { x: 0, y: 0, z: 0 },
      size: { x: 1, y: 1, z: 1 },
      blocks: [{ position: { x: 0, y: 0, z: 0 }, blockId: "minecraft:stone", properties: {} }],
      requiredItems: { "minecraft:stone": 1 },
      confirmed: true,
      builtIn: true,
      createdAt: "2026-08-02T00:00:00.000Z",
    };
    expect(() => buildPlanSchema.parse(base)).toThrow();
    expect(buildPlanSchema.parse({
      ...base,
      manifest: {
        version: "1.0.0",
        source: { kind: "built-in", author: "test", license: "CC0-1.0" },
        permissions: {
          network: "none",
          fileAccess: "none",
          systemCommands: false,
          commandBlocks: false,
          blockEntityNbt: false,
        },
        sha256: "a".repeat(64),
      },
    }).manifest.permissions.network).toBe("none");
  });

  it("accepts an explicit NPC eating task", () => {
    const task = taskSpecSchema.parse({ kind: "eat", itemId: "minecraft:melon_slice" });
    expect(task).toMatchObject({ kind: "eat", itemId: "minecraft:melon_slice", count: 1 });
  });

  it("accepts a bounded persistent food provisioning task", () => {
    expect(taskSpecSchema.parse({ kind: "provision-food" })).toMatchObject({
      kind: "provision-food",
      count: 8,
      source: "auto",
      foodCategory: "any",
      destination: "backpack",
    });
    expect(() => taskSpecSchema.parse({ kind: "provision-food", count: 257 })).toThrow();
    expect(() => taskSpecSchema.parse({ kind: "provision-food", source: "unsafe" })).toThrow();
    expect(taskSpecSchema.parse({
      kind: "provision-food",
      destination: "player",
      player: "PlayerOne",
      foodCategory: "meat",
    })).toMatchObject({ destination: "player", player: "PlayerOne", foodCategory: "meat" });
    expect(() => taskSpecSchema.parse({ kind: "provision-food", destination: "void" })).toThrow();
  });

  it("accepts bounded ranch tasks for vanilla livestock", () => {
    expect(taskSpecSchema.parse({ kind: "ranch", animalType: "minecraft:cow" })).toMatchObject({
      kind: "ranch",
      action: "establish",
      animalType: "minecraft:cow",
      count: 2,
      radius: 128,
    });
    expect(taskSpecSchema.parse({
      kind: "ranch",
      penAnchor: { x: 18, y: 64, z: -6 },
    })).toMatchObject({ penAnchor: { x: 18, y: 64, z: -6 } });
    expect(taskSpecSchema.parse({
      kind: "ranch",
      fixtureTag: "WayfellowAcceptanceRanchAnimal",
    })).toMatchObject({ fixtureTag: "WayfellowAcceptanceRanchAnimal" });
    expect(() => taskSpecSchema.parse({ kind: "ranch", fixtureTag: "bad tag; kill @e" })).toThrow();
    expect(() => taskSpecSchema.parse({ kind: "ranch", animalType: "minecraft:wolf" })).toThrow();
  });

  it("validates build material preferences without accepting arbitrary paths", () => {
    expect(taskSpecSchema.parse({
      kind: "build",
      planId: "builtin-basic-shelter",
      materialPreference: {
        source: "inventory",
        preferredBlockId: "minecraft:dark_oak_planks",
      },
    })).toMatchObject({
      kind: "build",
      materialPreference: {
        source: "inventory",
        preferredBlockId: "minecraft:dark_oak_planks",
        allowMixed: false,
      },
    });
    expect(() => taskSpecSchema.parse({
      kind: "build",
      planId: "builtin-basic-shelter",
      materialPreference: { source: "nearby", preferredBlockId: "../secret" },
    })).toThrow();
  });

  it("accepts home placement only as a typed craft option", () => {
    expect(taskSpecSchema.parse({
      kind: "craft",
      itemId: "minecraft:white_bed",
      count: 1,
      placeAtHome: true,
    })).toMatchObject({ kind: "craft", placeAtHome: true });
  });

  describe("companion key marks and in-game settings", () => {
    const base = {
      sequence: 1,
      capturedAt: "2026-12-01T00:00:00.000Z",
      worldId: "w",
      dimension: "minecraft:overworld",
      position: { x: 0, y: 64, z: 0 },
      ownerPosition: { x: 0, y: 64, z: 0 },
      ownerDistance: 0,
      yaw: 0,
      pitch: 0,
      health: 20,
      maxHealth: 20,
      food: 20,
      air: 300,
      gameMode: "survival",
      timeOfDay: 0,
      weather: "clear",
      inventory: [],
      nearbyEntities: [],
      status: "ready",
    };
    const chest = {
      id: "m1",
      index: 1,
      kind: "block",
      label: "箱子",
      typeId: "minecraft:chest",
      dimension: "minecraft:overworld",
      position: { x: 10.5, y: 64, z: 3.5 },
      blockPosition: { x: 10, y: 64, z: 3 },
      face: "up",
      markedAt: "2026-12-01T00:00:00.000Z",
      facts: ["容器：64 个物品"],
      details: { block: "minecraft:chest" },
    };

    it("keeps valid marks in snapshots and drops a malformed list instead of rejecting the snapshot", () => {
      const parsed = worldSnapshotSchema.parse({ ...base, markedTargets: [chest] });
      expect(parsed.markedTargets?.[0]).toMatchObject({ index: 1, present: true, blockPosition: { x: 10, y: 64, z: 3 } });
      const broken = worldSnapshotSchema.parse({ ...base, markedTargets: [{ ...chest, kind: "fluid" }] });
      expect(broken.markedTargets).toBeUndefined();
      expect(worldSnapshotSchema.parse(base).markedTargets).toBeUndefined();
    });

    it("parses mark events and settings requests as bridge messages", () => {
      const mark = bridgeMessageSchema.parse({
        type: "mark-event",
        companionId: "c",
        messageId: "10000000-0000-4000-8000-000000000001",
        action: "add",
        playerName: "Crow",
        target: chest,
        at: "2026-12-01T00:00:00.000Z",
      });
      expect(mark).toMatchObject({ type: "mark-event", notify: false, remaining: 0 });
      expect(bridgeMessageSchema.parse({
        type: "settings-request",
        companionId: "c",
        requestId: "r1",
        action: "set",
        patch: { "chat.freeChatEnabled": true, "autonomy.idleSeconds": 120, "x.list": ["a"] },
      })).toMatchObject({ action: "set" });
      expect(() => bridgeMessageSchema.parse({
        type: "settings-request",
        companionId: "c",
        requestId: "r1",
        action: "set",
        patch: { nested: { no: true } },
      })).toThrow();
    });

    it("accepts hello messages with and without announced features", () => {
      const hello = {
        type: "hello",
        protocolVersion: PROTOCOL_VERSION,
        token: "0123456789abcdef0123",
        companion: {
          id: "c",
          name: "Wayfellow",
          backend: "neoforge-1.21.1",
          gameVersion: "1.21.1",
          loader: "NeoForge",
          bridgeVersion: "0.1.0",
          capabilities: ["chat"],
          snapshot: base,
        },
      };
      expect(bridgeMessageSchema.parse(hello)).not.toHaveProperty("features");
      expect(bridgeMessageSchema.parse({ ...hello, features: ["settings", "marks"] })).toMatchObject({ features: ["settings", "marks"] });
    });
  });

  it("parses chat control settings and chat link status schemas with safe defaults", async () => {
    const { chatControlSettingsSchema, chatControlSettingsDraftSchema, chatLinkStatusSchema } = await import("./index.js");
    expect(chatControlSettingsSchema.parse({})).toEqual({
      triggerMode: "all",
      nearbyRadius: 16,
      localCommands: "always",
      updatedAt: null,
    });
    expect(chatControlSettingsDraftSchema.parse({ triggerMode: "mention", nearbyRadius: 24, localCommands: "offline-only" })).toEqual({
      triggerMode: "mention",
      nearbyRadius: 24,
      localCommands: "offline-only",
    });
    expect(() => chatControlSettingsDraftSchema.parse({ triggerMode: "everyone" })).toThrow();
    expect(() => chatControlSettingsDraftSchema.parse({ nearbyRadius: 1 })).toThrow();
    expect(() => chatControlSettingsDraftSchema.parse({ nearbyRadius: 200 })).toThrow();
    expect(() => chatControlSettingsDraftSchema.parse({ localCommands: "never" })).toThrow();

    expect(chatLinkStatusSchema.parse({
      mode: "local-only",
      aiConnected: false,
      wakeConfigured: false,
      eventPolling: false,
      activeEventWaiters: 0,
      lastEventPollAt: null,
      localCommands: "always",
      triggerMode: "all",
      warning: "聊天链路未接上 AI",
    })).toMatchObject({ mode: "local-only", aiConnected: false });
  });
});
