#!/usr/bin/env node
// Offline end-to-end smoke for the Hermes Agent integration. It needs no
// Minecraft and no real Hermes: it starts the built control plane on a spare
// port, connects a fake NeoForge bridge over the real WebSocket protocol, and
// serves a fake Hermes API Server that behaves like Hermes does: it receives
// the forwarded T-chat prompt in a pinned session and answers through the
// control plane's real MCP endpoint with `mc_chat`. The smoke passes when that
// reply reaches the fake bridge as a Minecraft chat command.
//
// Usage: npm run build:control && node scripts/hermes-offline-smoke.mjs
import { spawn } from "node:child_process";
import { mkdtemp, rm } from "node:fs/promises";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import { PROTOCOL_VERSION } from "@mc/protocol";
import WebSocket from "ws";

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const serverEntry = path.join(root, "apps/control-plane/dist/server.js");
const TOKEN = "hermes-smoke-token-0123456789abcdef";
const HERMES_KEY = "hermes-smoke-key";
const PLAYER = "SmokePlayer";
const COMPANION_ID = "wayfellow-neoforge";

function freePort() {
  return new Promise((resolve, reject) => {
    const probe = http.createServer();
    probe.listen(0, "127.0.0.1", () => {
      const { port } = probe.address();
      probe.close(() => resolve(port));
    });
    probe.on("error", reject);
  });
}

function snapshot(sequence) {
  return {
    sequence,
    capturedAt: new Date().toISOString(),
    worldId: "hermes-smoke-world",
    dimension: "minecraft:overworld",
    position: { x: 8, y: 64, z: -4 },
    ownerPosition: { x: 0, y: 64, z: 0 },
    ownerDistance: 9,
    yaw: 0,
    pitch: 0,
    health: 20,
    maxHealth: 20,
    food: 20,
    air: 300,
    gameMode: "survival",
    timeOfDay: 1000,
    weather: "clear",
    inventory: [],
    nearbyEntities: [],
    status: "ready",
    stance: "work",
  };
}

function withTimeout(promise, ms, label) {
  let timer;
  return Promise.race([
    promise.finally(() => clearTimeout(timer)),
    new Promise((_, reject) => { timer = setTimeout(() => reject(new Error(`timeout: ${label}`)), ms); }),
  ]);
}

async function waitForHealth(baseUrl) {
  for (let attempt = 0; attempt < 100; attempt += 1) {
    try {
      const response = await fetch(`${baseUrl}/api/health`);
      if (response.ok) return;
    } catch {
      // Server still starting.
    }
    await new Promise((resolve) => setTimeout(resolve, 200));
  }
  throw new Error("control plane did not become healthy");
}

async function main() {
  const controlPort = await freePort();
  const hermesPort = await freePort();
  const stateDirectory = await mkdtemp(path.join(os.tmpdir(), "mc-hermes-smoke-"));
  const controlUrl = `http://127.0.0.1:${controlPort}`;
  const hermesTurns = [];
  let markTurnFinished;
  const turnFinished = new Promise((resolve) => { markTurnFinished = resolve; });

  const hermes = http.createServer(async (request, response) => {
    if (request.method === "GET" && request.url === "/health") {
      response.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify({ status: "ok" }));
      return;
    }
    if (request.method !== "POST" || request.url !== "/v1/chat/completions") {
      response.writeHead(404).end();
      return;
    }
    if (request.headers.authorization !== `Bearer ${HERMES_KEY}`) {
      response.writeHead(401).end(JSON.stringify({ error: { message: "bad key" } }));
      return;
    }
    let raw = "";
    for await (const chunk of request) raw += chunk;
    const body = JSON.parse(raw);
    const prompt = body.messages.at(-1).content;
    const interactionId = /interactionId 是 "([^"]+)"/u.exec(prompt)?.[1];
    hermesTurns.push({ sessionId: request.headers["x-hermes-session-id"], prompt, interactionId });
    // Behave like Hermes: call the configured Minecraft MCP server's mc_chat.
    const client = new Client({ name: "fake-hermes", version: "0.0.0" });
    let result = { isError: true };
    try {
      await client.connect(new StreamableHTTPClientTransport(new URL(`${controlUrl}/mcp`)));
      result = await client.callTool({
        name: "mc_chat",
        arguments: {
          companionId: COMPANION_ID,
          message: "Hermes 收到啦",
          owner: "hermes-autoplay",
          interactionId,
          phase: "chat",
        },
      });
    } finally {
      await client.close().catch(() => undefined);
      markTurnFinished(result);
    }
    response.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify({
      object: "chat.completion",
      choices: [{ index: 0, message: { role: "assistant", content: result.isError ? "mc_chat failed" : "sent" } }],
    }));
  });
  await new Promise((resolve) => hermes.listen(hermesPort, "127.0.0.1", resolve));

  const server = spawn(process.execPath, [serverEntry], {
    cwd: root,
    env: {
      ...process.env,
      PORT: String(controlPort),
      MC_COMPANION_STATE_DIR: stateDirectory,
      MC_BRIDGE_TOKEN: TOKEN,
      MC_HERMES_URL: `http://127.0.0.1:${hermesPort}`,
      MC_HERMES_API_KEY: HERMES_KEY,
      LOG_LEVEL: "warn",
    },
    stdio: ["ignore", "inherit", "inherit"],
  });

  let socket;
  let heartbeat;
  try {
    await waitForHealth(controlUrl);
    const settingsResponse = await fetch(`${controlUrl}/api/chat/settings`, {
      method: "PUT",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        freeChatEnabled: true,
        playerName: PLAYER,
        companionName: "Hermes Smoke",
        target: "hermes-agent",
        actionMode: "stable",
        persona: { mode: "inherit", displayName: "", personality: "", speakingStyle: "", memoryNotes: "" },
      }),
    });
    if (!settingsResponse.ok) throw new Error(`chat settings failed: ${await settingsResponse.text()}`);

    const status = await (await fetch(`${controlUrl}/api/hermes/status`)).json();
    if (!status.available) throw new Error(`Hermes status not available: ${status.message}`);

    socket = new WebSocket(`ws://127.0.0.1:${controlPort}/bridge`);
    await withTimeout(new Promise((resolve, reject) => { socket.once("open", resolve); socket.once("error", reject); }), 5_000, "bridge open");
    let sequence = 1;
    socket.send(JSON.stringify({
      type: "hello",
      protocolVersion: PROTOCOL_VERSION,
      token: TOKEN,
      companion: {
        id: COMPANION_ID,
        name: "Hermes Smoke",
        backend: "neoforge-1.21.1",
        gameVersion: "1.21.1",
        loader: "NeoForge 21.1.182",
        bridgeVersion: "0.1.0",
        capabilities: ["chat", "observe", "move", "follow"],
        snapshot: snapshot(sequence),
      },
    }));
    heartbeat = setInterval(() => {
      sequence += 1;
      socket.send(JSON.stringify({ type: "snapshot", companionId: COMPANION_ID, snapshot: snapshot(sequence) }));
    }, 1_000);

    const delivered = new Promise((resolve) => {
      socket.on("message", (raw) => {
        const command = JSON.parse(String(raw));
        if (command.type !== "chat") return;
        if (command.deliveryId) {
          socket.send(JSON.stringify({ type: "chat-delivered", companionId: COMPANION_ID, deliveryId: command.deliveryId }));
        }
        if (String(command.message).includes("Hermes 收到啦")) resolve(command.message);
      });
    });
    await new Promise((resolve) => setTimeout(resolve, 300));
    socket.send(JSON.stringify({
      type: "chat",
      companionId: COMPANION_ID,
      messageId: "6f8f57b0-5d8c-4f61-9d5c-3f2f3f0e8a11",
      sender: PLAYER,
      message: "@hermes 今天天气怎么样",
      at: new Date().toISOString(),
    }));
    const reply = await withTimeout(delivered, 20_000, "Hermes reply delivered to Minecraft");
    const toolResult = await withTimeout(turnFinished, 20_000, "Hermes mc_chat tool result");
    if (toolResult.isError) throw new Error("mc_chat returned an error to Hermes");

    if (hermesTurns.length !== 1) throw new Error(`expected one Hermes turn, saw ${hermesTurns.length}`);
    const [turn] = hermesTurns;
    if (!/^mc-companion-[0-9a-f]{24}$/u.test(String(turn.sessionId))) throw new Error(`unexpected session id ${turn.sessionId}`);
    if (!turn.prompt.includes("今天天气怎么样") || turn.prompt.includes("@hermes")) {
      throw new Error("prompt did not carry the stripped player message");
    }
    console.log(JSON.stringify({
      ok: true,
      reply,
      hermesSessionId: turn.sessionId,
      interactionId: turn.interactionId,
      backend: "neoforge-1.21.1",
    }, null, 2));
  } finally {
    clearInterval(heartbeat);
    socket?.close();
    server.kill();
    hermes.close();
    await rm(stateDirectory, { recursive: true, force: true }).catch(() => undefined);
  }
}

main().catch((error) => {
  console.error(error instanceof Error ? error.stack ?? error.message : String(error));
  process.exitCode = 1;
});
