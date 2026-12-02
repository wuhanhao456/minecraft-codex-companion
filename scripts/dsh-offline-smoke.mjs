#!/usr/bin/env node
// Offline end-to-end smoke for the DeepSeek harness (DSH) integration. It
// needs no Minecraft and no real DSH: it starts the built control plane on a
// spare port, connects a fake NeoForge bridge over the real WebSocket protocol,
// and points MC_DSH_COMMAND at a fake `dsh` executable. The fake behaves like
// `dsh --profile headless --json`: it reads the prompt from stdin, finds the
// MCP URL in the generated `--patch` file, submits the one smart decision via
// the control plane's real MCP endpoint, and prints the NDJSON run events. The
// smoke passes when that reply reaches the fake bridge, the second turn
// resumes the first DSH session with `--session-id`, and an idle autonomy wake
// reaches DSH with the standing objective.
//
// Usage: npm run build:control && node scripts/dsh-offline-smoke.mjs
import { spawn } from "node:child_process";
import { chmod, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { PROTOCOL_VERSION } from "@mc/protocol";
import WebSocket from "ws";

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const serverEntry = path.join(root, "apps/control-plane/dist/server.js");
const TOKEN = "dsh-smoke-token-0123456789abcdef";
const PLAYER = "SmokePlayer";
const COMPANION_ID = "codex-neoforge";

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
    worldId: "dsh-smoke-world",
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

/** A stand-in for `dsh --profile headless --json` that logs each run. */
function fakeDshSource(logPath) {
  const sdk = (file) => pathToFileURL(path.join(root, "node_modules/@modelcontextprotocol/sdk/dist/esm", file)).href;
  return `#!/usr/bin/env node
import { appendFile, readFile } from "node:fs/promises";
import { Client } from ${JSON.stringify(sdk("client/index.js"))};
import { StreamableHTTPClientTransport } from ${JSON.stringify(sdk("client/streamableHttp.js"))};
const args = process.argv.slice(2);
let prompt = "";
for await (const chunk of process.stdin) prompt += chunk;
const patch = await readFile(args[args.indexOf("--patch") + 1], "utf8");
const url = /url: "([^"]+)"/u.exec(patch)[1];
const interactionId = /一次性 interactionId："([^"]+)"/u.exec(prompt)?.[1];
const resumed = args.includes("--session-id") ? args[args.indexOf("--session-id") + 1] : null;
const sessionId = resumed ?? "session-smoke-1";
console.log(JSON.stringify({ type: "session", sessionId, cwd: process.cwd() }));
const client = new Client({ name: "fake-dsh", version: "0.0.0" });
await client.connect(new StreamableHTTPClientTransport(new URL(url)));
const result = await client.callTool({
  name: "mc_submit_ai_decision",
  arguments: { interactionId, decision: { type: "chat", reply: prompt.includes("自主游玩调度") ? "DSH 自主回合" : resumed ? "DSH 第二轮" : "DSH 收到啦", summary: "smoke" } },
});
await client.close();
await appendFile(${JSON.stringify(logPath)}, JSON.stringify({ args, cwd: process.cwd(), prompt, interactionId, isError: Boolean(result.isError) }) + "\\n");
console.log(JSON.stringify({ type: "final", sessionId, reason: "completed", text: "done" }));
process.exit(result.isError ? 1 : 0);
`;
}

async function main() {
  const controlPort = await freePort();
  const stateDirectory = await mkdtemp(path.join(os.tmpdir(), "mc-dsh-smoke-"));
  const toolDirectory = await mkdtemp(path.join(os.tmpdir(), "mc-dsh-smoke-bin-"));
  const controlUrl = `http://127.0.0.1:${controlPort}`;
  const logPath = path.join(toolDirectory, "runs.ndjson");
  const fakeDsh = path.join(toolDirectory, "dsh.mjs");
  await writeFile(fakeDsh, fakeDshSource(logPath), "utf8");
  await chmod(fakeDsh, 0o755);

  const server = spawn(process.execPath, [serverEntry], {
    cwd: root,
    env: {
      ...process.env,
      PORT: String(controlPort),
      MC_COMPANION_STATE_DIR: stateDirectory,
      MC_BRIDGE_TOKEN: TOKEN,
      MC_DSH_COMMAND: fakeDsh,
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
        companionName: "DSH Smoke",
        target: "dsh-agent",
        actionMode: "smart",
        persona: { mode: "inherit", displayName: "", personality: "", speakingStyle: "", memoryNotes: "" },
      }),
    });
    if (!settingsResponse.ok) throw new Error(`chat settings failed: ${await settingsResponse.text()}`);

    socket = new WebSocket(`ws://127.0.0.1:${controlPort}/bridge`);
    await withTimeout(new Promise((resolve, reject) => { socket.once("open", resolve); socket.once("error", reject); }), 5_000, "bridge open");
    let sequence = 1;
    socket.send(JSON.stringify({
      type: "hello",
      protocolVersion: PROTOCOL_VERSION,
      token: TOKEN,
      companion: {
        id: COMPANION_ID,
        name: "DSH Smoke",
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

    const replies = [];
    let notify = () => {};
    socket.on("message", (raw) => {
      const command = JSON.parse(String(raw));
      if (command.type !== "chat") return;
      if (command.deliveryId) {
        socket.send(JSON.stringify({ type: "chat-delivered", companionId: COMPANION_ID, deliveryId: command.deliveryId }));
      }
      replies.push(String(command.message));
      notify();
    });
    const waitForReply = (text, label) => withTimeout(new Promise((resolve) => {
      const check = () => {
        const found = replies.find((reply) => reply.includes(text));
        if (found) resolve(found);
      };
      notify = check;
      check();
    }), 60_000, label);
    const say = (message, id) => socket.send(JSON.stringify({
      type: "chat", companionId: COMPANION_ID, messageId: id, sender: PLAYER, message, at: new Date().toISOString(),
    }));

    await new Promise((resolve) => setTimeout(resolve, 300));
    say("今天天气怎么样", "6f8f57b0-5d8c-4f61-9d5c-3f2f3f0e8a21");
    const first = await waitForReply("DSH 收到啦", "first DSH reply delivered to Minecraft");
    say("@dsh 再说一句", "6f8f57b0-5d8c-4f61-9d5c-3f2f3f0e8a22");
    const second = await waitForReply("DSH 第二轮", "second DSH reply delivered to Minecraft");

    // Autonomy: with the shortest idle wait, the scheduler wakes DSH on its own.
    const autonomyResponse = await fetch(`${controlUrl}/api/autonomy`, {
      method: "PUT",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ enabled: true, objective: "像普通生存玩家一样发展", idleSeconds: 20 }),
    });
    if (!autonomyResponse.ok) throw new Error(`autonomy settings failed: ${await autonomyResponse.text()}`);
    const third = await waitForReply("DSH 自主回合", "autonomous DSH turn delivered to Minecraft");

    // The fake logs its run after the reply is already on its way to Minecraft.
    let runs = [];
    for (let attempt = 0; attempt < 50 && runs.length < 3; attempt += 1) {
      await new Promise((resolve) => setTimeout(resolve, 100));
      runs = (await readFile(logPath, "utf8").catch(() => "")).trim().split("\n").filter(Boolean).map((line) => JSON.parse(line));
    }
    if (runs.length !== 3) throw new Error(`expected three DSH runs, saw ${runs.length}`);
    const [one, two, three] = runs;
    if (!three.prompt.includes("像普通生存玩家一样发展")) throw new Error("autonomous prompt did not carry the objective");
    for (const flag of ["--profile", "headless", "--json", "--approval-policy", "never", "-"]) {
      if (!one.args.includes(flag)) throw new Error(`first run missing ${flag}`);
    }
    if (one.args.includes("--session-id")) throw new Error("first run must start a new session");
    if (two.args[two.args.indexOf("--session-id") + 1] !== "session-smoke-1") throw new Error("second run did not resume the session");
    if (!one.prompt.includes("mcp__minecraft_codex_companion__")) throw new Error("prompt did not name the DSH tool prefix");
    if (!two.prompt.includes("再说一句") || two.prompt.includes("@dsh")) throw new Error("directed prompt was not stripped");
    if (path.resolve(one.cwd) !== path.join(stateDirectory, "dsh", "workspace")) throw new Error(`unexpected cwd ${one.cwd}`);
    let status = {};
    for (let attempt = 0; attempt < 50 && status.turnCount !== 3; attempt += 1) {
      status = await (await fetch(`${controlUrl}/api/dsh/status`)).json();
      if (status.turnCount !== 3) await new Promise((resolve) => setTimeout(resolve, 100));
    }
    if (status.sessionId !== "session-smoke-1" || status.turnCount !== 3) {
      throw new Error(`unexpected DSH status ${JSON.stringify(status)}`);
    }
    console.log(JSON.stringify({ ok: true, replies: [first, second, third], dshSessionId: status.sessionId, backend: "neoforge-1.21.1" }, null, 2));
  } finally {
    clearInterval(heartbeat);
    socket?.close();
    server.kill();
    await rm(stateDirectory, { recursive: true, force: true }).catch(() => undefined);
    await rm(toolDirectory, { recursive: true, force: true }).catch(() => undefined);
  }
}

main().catch((error) => {
  console.error(error instanceof Error ? error.stack ?? error.message : String(error));
  process.exitCode = 1;
});
