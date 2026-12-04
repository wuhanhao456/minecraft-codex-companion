import { randomUUID } from "node:crypto";
import type { Server } from "node:http";
import path from "node:path";
import { fileURLToPath } from "node:url";
import Fastify from "fastify";
import cors from "@fastify/cors";
import websocket from "@fastify/websocket";
import { StreamableHTTPServerTransport } from "@modelcontextprotocol/sdk/server/streamableHttp.js";
import type { Transport } from "@modelcontextprotocol/sdk/shared/transport.js";
import { z } from "zod";
import {
  buildImportRequestSchema,
  chatControlSettingsDraftSchema,
  companionActionSchema,
  companionProfileDraftSchema,
  taskSpecSchema,
  wakeSettingsDraftSchema,
} from "@mc/protocol";
import { AgentWake } from "./agent-wake.js";
import { BlueprintLibrary } from "./blueprints.js";
import { BridgeManager } from "./bridge-manager.js";
import { applyBridgeSettings, describeBridgeSettings, type BridgeSettingsDependencies } from "./bridge-settings.js";
import { ChatCommandRouter } from "./chat-command-router.js";
import { ChatControlSettingsStore, computeChatLinkStatus } from "./chat-settings.js";
import { ControlService, MAX_TASK_WAIT_SECONDS } from "./control-service.js";
import { registerDashboardAssets } from "./dashboard-static.js";
import { ControlError } from "./errors.js";
import { asHttpClientError } from "./http-error.js";
import { createMinecraftMcpServer } from "./mcp-server.js";
import {
  closeRemoteListener,
  isRemoteRequest,
  loadOrCreateRemoteToken,
  reachableHosts,
  redactAccessTokenInUrl,
  registerRemoteAuth,
  remoteListenDescription,
  resolveRemoteAccessConfig,
  startRemoteListener,
  urlHost,
  writeRemoteAccessRecord,
} from "./remote-access.js";
import {
  bridgeTokenFingerprint,
  loadOrCreateBridgeToken,
  loadOrCreateInstallationId,
  resolveStateDirectory,
} from "./runtime-config.js";
import { createPlatformSecretProtector } from "./secret-protector.js";
import { SimulatorBackend } from "./simulator-backend.js";
import { redactSensitiveData, redactSensitiveText } from "./security.js";

const currentDir = path.dirname(fileURLToPath(import.meta.url));
const port = Number(process.env.PORT ?? 8765);
const stateDirectory = resolveStateDirectory();
const bridgeToken = await loadOrCreateBridgeToken(stateDirectory);
const installationId = await loadOrCreateInstallationId(stateDirectory);
const remoteAccess = resolveRemoteAccessConfig();
const remoteToken = remoteAccess ? await loadOrCreateRemoteToken(stateDirectory) : null;
const REMOTE_BRIDGE_KEEPALIVE_MS = 30_000;
const processInstanceId = randomUUID();
const serviceBuildId = /^[a-z0-9._-]{1,128}$/iu.test(process.env.MC_COMPANION_BUILD_ID ?? "")
  ? process.env.MC_COMPANION_BUILD_ID!
  : "development";
const SERVICE_PROTOCOL_VERSION = 3;

const app = Fastify({
  logger: {
    level: process.env.LOG_LEVEL ?? "info",
    redact: {
      paths: ["req.headers.authorization", "req.headers.cookie", "req.headers.x-api-key", "headers.authorization", "headers.cookie", "apiKey", "token", "password", "secret"],
      censor: "[REDACTED]",
    },
    serializers: {
      req: (request) => ({
        method: request.method,
        url: redactAccessTokenInUrl(request.url),
        host: request.host,
        remoteAddress: request.ip,
        ...(request.socket?.remotePort === undefined ? {} : { remotePort: request.socket.remotePort }),
      }),
    },
  },
  bodyLimit: 64 * 1024 * 1024,
});

const service = new ControlService({ stateDirectory });
if (process.env.MC_ENABLE_SIMULATOR === "1") service.registerBackend(new SimulatorBackend());

const chatSettings = new ChatControlSettingsStore(stateDirectory);

const wake = new AgentWake({
  stateDirectory,
  protector: createPlatformSecretProtector({ stateDirectory }),
  speak: (message) => service.say(message, "wake"),
  agentSpeechCount: () => service.agentSpeechCount(),
  onWarning: (message) => service.events.publish({ type: "warning", companionId: null, message }),
});
if (await wake.migrateLegacyHermes(stateDirectory)) {
  app.log.info("Imported the Hermes provider of the previous version as the chat wake endpoint");
}

const chatLinkStatus = () => computeChatLinkStatus({
  wakeConfigured: wake.status().configured,
  ...service.eventListenerStatus(),
  settings: chatSettings.settings(),
});

const chatRouter = new ChatCommandRouter({
  service,
  settings: () => chatSettings.settings(),
  linkStatus: chatLinkStatus,
});
service.setIncomingChatHandler((input) => chatRouter.prepare(input));

const localBlueprintDirectories = [
  path.join(stateDirectory, "blueprints"),
  ...(process.env.MC_BLUEPRINT_DIRS ?? "").split(path.delimiter).map((entry) => entry.trim()).filter(Boolean),
];
const blueprints = new BlueprintLibrary({
  plans: service.buildPlans,
  localDirectories: localBlueprintDirectories,
  game: () => {
    const backend = service.backend();
    if (!backend?.describe().connected || !backend.supportsFiles?.() || !backend.listFiles || !backend.readFile) return null;
    return { listFiles: (kind) => backend.listFiles!(kind), readFile: (kind, file) => backend.readFile!(kind, file) };
  },
});

/** In-game chat from the player wakes the agent (when a wake URL is set and not handled locally). */
service.onPlayerMessage((item) => {
  if (!item.fromOwner || item.triggered === false || item.handledLocally) return;
  const companion = service.companion();
  const active = companion?.activeTaskId ? service.listTasks().find((task) => task.id === companion.activeTaskId) : undefined;
  wake.trigger({
    summary: `${item.from ?? "玩家"}：${item.text}`,
    context: [
      ...(service.profile.needsSetup() ? ["你还没有名字：先用 mc_set_profile 给自己取名、写人设，然后再回复。"] : [`你是 ${service.getProfile().name}。${service.getProfile().persona}`.trim()]),
      ...(companion?.snapshot.stance ? [`当前姿态：${companion.snapshot.stance}`] : []),
      ...(active ? [`正在进行的任务：${active.spec.kind}（id=${active.id}，${Math.round(active.progress * 100)}%）${active.message}`] : []),
      `事件游标：${item.sequence}（可用 mc_wait_events 继续接收）`,
    ],
  });
});

const settingsDependencies: BridgeSettingsDependencies = {
  profile: () => service.getProfile(),
  needsSetup: () => service.profile.needsSetup(),
  resetProfile: () => void service.resetProfile(),
  wake: () => wake.settings(),
  updateWake: (input) => wake.update(input),
  chat: () => chatSettings.settings(),
  updateChat: (input) => chatSettings.update(input),
  chatChannel: chatLinkStatus,
};

const bridgeManager = new BridgeManager({
  service,
  token: bridgeToken,
  onGameEvent: (event) => {
    service.recordGameEvent(event);
  },
  onSettingsRequest: async (request) => {
    if (request.action === "get") {
      return { type: "settings-response", requestId: request.requestId, ok: true, descriptor: describeBridgeSettings(settingsDependencies) };
    }
    const result = await applyBridgeSettings(settingsDependencies, request.patch ?? {});
    const failed = Object.keys(result.errors).length;
    return {
      type: "settings-response",
      requestId: request.requestId,
      ok: failed === 0,
      descriptor: result.descriptor,
      ...(failed ? { errors: result.errors, message: `${failed} 项未保存` } : {}),
    };
  },
  onMarkEvent: (event) => {
    const target = event.target;
    const where = target?.blockPosition ?? target?.position;
    const coordinates = where ? ` (${Math.round(where.x)}, ${Math.round(where.y)}, ${Math.round(where.z)})` : "";
    const summary = event.action === "clear"
      ? `${event.playerName} 清除了全部标记`
      : event.action === "remove"
        ? `${event.playerName} 取消了标记 #${target?.index ?? "?"} ${target?.label ?? ""}`.trim()
        : `${event.playerName} 标记了 #${target?.index ?? "?"} ${target?.label ?? ""}${coordinates}`;
    service.events.publish({ type: "system", companionId: event.companionId, message: summary, data: { source: "mark", action: event.action } });
    if (event.notify && event.action === "add" && target) {
      const facts = target.facts.slice(0, 4).join("；");
      service.recordGameEvent({
        type: "game-event",
        companionId: event.companionId,
        messageId: event.messageId,
        kind: "mark",
        playerName: event.playerName,
        message: `${summary}${facts ? `：${facts}` : ""}`.slice(0, 512),
        at: event.at,
      });
    }
  },
  onDiagnostic: (message) => app.log.warn({ component: "minecraft-bridge" }, redactSensitiveText(message)),
});

let remoteServer: Server | null = null;
if (remoteAccess && remoteToken) {
  registerRemoteAuth(app, { token: remoteToken, tlsEnabled: remoteAccess.tls !== null });
  app.addHook("onClose", async () => { await closeRemoteListener(remoteServer); });
}

await app.register(cors, { origin: [/^http:\/\/(127\.0\.0\.1|localhost)(:\d+)?$/] });
await app.register(websocket);

app.get("/api/health", async () => {
  const companion = service.companion();
  return {
    ok: true,
    service: "wayfellow",
    serviceProtocolVersion: SERVICE_PROTOCOL_VERSION,
    installationId,
    buildId: serviceBuildId,
    processInstanceId,
    processId: process.pid,
    port,
    bridgeTokenFingerprint: bridgeTokenFingerprint(bridgeToken),
    remoteAccess: remoteAccess
      ? { enabled: true, address: remoteListenDescription(remoteAccess), tls: remoteAccess.tls !== null }
      : { enabled: false },
    now: new Date().toISOString(),
    gameConnected: companion?.connected === true,
    minecraftBridge: bridgeManager.readiness(),
  };
});

/** Everything the Dashboard shows on one screen. */
app.get("/api/overview", async () => {
  const companion = service.companion();
  return {
    companion,
    profile: { ...service.getProfile(), needsSetup: service.profile.needsSetup() },
    agent: service.agentActivity(),
    wake: { ...wake.settings(), status: wake.status() },
    chat: chatSettings.settings(),
    chatChannel: chatLinkStatus(),
    tasks: service.listTasks().slice(0, 30),
  };
});

/**
 * How to connect: one MCP address for every agent, plus the two lines the
 * game needs. Tokens are shown because this page is either on this machine
 * or already behind the remote token.
 */
app.get("/api/connection", async (request) => {
  const remote = isRemoteRequest(request.raw);
  const scheme = remoteAccess?.tls ? "https" : "http";
  const hosts = remoteAccess ? reachableHosts(remoteAccess.listen.host) : [];
  const preferredHost = remote ? (request.hostname || hosts[0] || "127.0.0.1") : hosts[0];
  const remoteBase = remoteAccess && preferredHost ? `${scheme}://${urlHost(preferredHost)}:${remoteAccess.listen.port}` : null;
  return {
    local: { mcpUrl: `http://127.0.0.1:${port}/mcp`, bridgeUrl: `ws://127.0.0.1:${port}/bridge` },
    remote: remoteAccess && remoteBase
      ? {
        hosts,
        mcpUrl: `${remoteBase}/mcp`,
        bridgeUrl: `${remoteAccess.tls ? "wss" : "ws"}://${remoteBase.replace(/^https?:\/\//u, "")}/bridge`,
        token: remoteToken,
      }
      : null,
    bridgeToken,
    viewedRemotely: remote,
  };
});

app.get("/api/profile", async () => ({ ...service.getProfile(), needsSetup: service.profile.needsSetup() }));
app.put<{ Body: unknown }>("/api/profile", async (request) => service.setProfile(companionProfileDraftSchema.parse(request.body), "dashboard"));
app.post("/api/profile/reset", async () => service.resetProfile());

app.get("/api/wake", async () => ({ ...wake.settings(), status: wake.status() }));
app.put<{ Body: unknown }>("/api/wake", async (request) => wake.update(wakeSettingsDraftSchema.parse(request.body ?? {})));
app.post("/api/wake/test", async () => {
  try {
    return { ok: true, message: (await wake.test()).slice(0, 300) || "已连通（AI 没有返回文字）" };
  } catch (caught) {
    return { ok: false, message: redactSensitiveText(caught instanceof Error ? caught.message : String(caught)) };
  }
});
app.post("/api/wake/reset-session", async () => {
  wake.resetSession();
  return { ok: true };
});

app.get("/api/chat-settings", async () => ({ ...chatSettings.settings(), status: chatLinkStatus() }));
app.put<{ Body: unknown }>("/api/chat-settings", async (request) => chatSettings.update(chatControlSettingsDraftSchema.parse(request.body ?? {})));

app.get("/api/companion", async () => service.companion());
app.get("/api/tasks", async () => ({ tasks: service.listTasks() }));
app.get<{ Params: { id: string }; Querystring: { waitSeconds?: string } }>("/api/tasks/:id", async (request) => {
  const waitSeconds = z.coerce.number().int().min(0).max(MAX_TASK_WAIT_SECONDS).default(0).parse(request.query.waitSeconds);
  return service.waitForTask(request.params.id, waitSeconds);
});
app.post<{ Body: unknown }>("/api/tasks", async (request, reply) => {
  const body = z.object({ spec: taskSpecSchema }).parse(request.body);
  return reply.code(202).send(service.assignTask(body.spec, "dashboard"));
});
app.post<{ Params: { id: string }; Body: unknown }>("/api/tasks/:id/cancel", async (request) => {
  const body = z.object({ reason: z.string().min(1).default("玩家取消") }).parse(request.body ?? {});
  return service.cancelTask(request.params.id, body.reason);
});
app.post<{ Params: { id: string } }>("/api/tasks/:id/retry", async (request, reply) => reply.code(202).send(service.retryTask(request.params.id)));
app.post<{ Body: unknown }>("/api/say", async (request, reply) => {
  const body = z.object({ message: z.string().min(1).max(256) }).parse(request.body);
  await service.say(body.message, "dashboard");
  return reply.code(202).send({ ok: true });
});
app.post<{ Body: unknown }>("/api/control", async (request, reply) => {
  const body = z.object({ action: companionActionSchema }).parse(request.body);
  return reply.code(202).send(await service.controlCompanion(body.action));
});
app.post<{ Body: unknown }>("/api/emergency-stop", async (request, reply) => {
  const body = z.object({ disconnect: z.boolean().default(false) }).parse(request.body ?? {});
  await service.emergencyStop(body.disconnect);
  return reply.code(202).send({ ok: true });
});

app.get<{ Querystring: { query?: string } }>("/api/blueprints", async (request) => blueprints.list(request.query.query ?? ""));
app.get<{ Querystring: { id: string } }>("/api/blueprints/plan", async (request) => {
  const id = z.string().min(1).max(600).parse(request.query.id);
  return blueprints.load(id);
});
app.post<{ Body: unknown }>("/api/blueprints/import", async (request, reply) => {
  const input = buildImportRequestSchema.parse(request.body);
  if (input.filePath) throw new ControlError({ code: "FILE_PATH_NOT_ALLOWED", message: "请上传文件内容，不要传本机路径", statusCode: 400 });
  return reply.code(201).send(await service.importBuild(input));
});

app.get("/api/events", { websocket: true }, (socket) => {
  socket.send(JSON.stringify({ type: "bootstrap", events: service.events.recent(100) }));
  const unsubscribe = service.events.subscribe((event) => {
    if (socket.readyState === socket.OPEN) socket.send(JSON.stringify({ type: "event", event }));
  });
  socket.on("close", unsubscribe);
});
app.get("/bridge", { websocket: true }, (socket, request) => bridgeManager.attach(
  socket,
  isRemoteRequest(request.raw) ? { keepAliveMs: REMOTE_BRIDGE_KEEPALIVE_MS } : {},
));
app.all<{ Body: unknown }>("/mcp", async (request, reply) => {
  const mcpServer = createMinecraftMcpServer({
    service,
    blueprints,
    chatChannel: chatLinkStatus,
    onActivity: (client) => service.noteAgentActivity(client),
  });
  const transport = new StreamableHTTPServerTransport();
  reply.hijack();
  const close = () => void mcpServer.close().catch(() => undefined);
  reply.raw.once("close", close);
  try {
    await mcpServer.connect(transport as unknown as Transport);
    await transport.handleRequest(request.raw, reply.raw, request.body);
  } catch (error) {
    app.log.error({ error: redactSensitiveData(error instanceof Error ? { name: error.name, message: error.message } : error) }, "MCP request failed");
    if (!reply.raw.headersSent) {
      reply.raw.writeHead(500, { "content-type": "application/json" });
      reply.raw.end(JSON.stringify({ jsonrpc: "2.0", error: { code: -32603, message: "Internal MCP error" }, id: null }));
    }
  } finally {
    reply.raw.off("close", close);
    await mcpServer.close().catch(() => undefined);
  }
});

app.setErrorHandler((error, _request, reply) => {
  if (error instanceof ControlError) {
    return reply.code(error.statusCode).send({
      error: { code: error.code, message: error.message, retryable: error.retryable, suggestedRecovery: error.suggestedRecovery },
    });
  }
  if (error instanceof z.ZodError) {
    return reply.code(400).send({ error: { code: "INVALID_INPUT", message: z.prettifyError(error), retryable: false } });
  }
  const clientError = asHttpClientError(error);
  if (clientError) {
    return reply.code(clientError.statusCode).send({ error: { code: "INVALID_INPUT", message: clientError.message, retryable: false } });
  }
  app.log.error({ error: redactSensitiveData(error instanceof Error ? { name: error.name, message: error.message } : error) });
  return reply.code(500).send({ error: { code: "INTERNAL_ERROR", message: "控制程序发生内部错误", retryable: true } });
});

const dashboardDist = path.resolve(currentDir, "../../dashboard/dist");
try {
  await registerDashboardAssets(app, dashboardDist);
} catch (error) {
  app.log.debug({ error: redactSensitiveData(error instanceof Error ? { name: error.name, message: error.message } : error) }, "Dashboard assets are not built yet");
}

await app.listen({ host: "127.0.0.1", port });
app.log.info(`wu's Wayfellow: http://127.0.0.1:${port}  (MCP: http://127.0.0.1:${port}/mcp)`);
if (remoteAccess) {
  remoteServer = await startRemoteListener(app, remoteAccess);
  await writeRemoteAccessRecord(stateDirectory, remoteAccess);
  const hosts = reachableHosts(remoteAccess.listen.host).join(", ");
  app.log.info(`Remote access on ${remoteListenDescription(remoteAccess)} (LAN: ${hosts}). Run "npm run remote:info" for the game PC settings.`);
  if (!remoteAccess.tls) {
    app.log.warn("Remote access is plain HTTP: tokens travel unencrypted unless a TLS proxy, VPN or SSH tunnel sits in front.");
  }
}

export { app, service };
