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
  aiProviderDraftSchema,
  aiTaskDecisionSchema,
  autonomySettingsDraftSchema,
  buildImportRequestSchema,
  buildPlanDraftSchema,
  chatSettingsDraftSchema,
  type ChatMessage,
  type ChatSettings,
  companionActionSchema,
  declarativeSkillDraftSchema,
  facilityRecordSchema,
  goalSpecSchema,
  knowledgeTopicSchema,
  taskSpecSchema,
} from "@mc/protocol";
import { AiProviderStore } from "./ai-provider-store.js";
import {
  AutonomyScheduler,
  autonomySyntheticMessage,
  parseAutonomyCommand,
  type AutonomyBriefing,
} from "./autonomy.js";
import {
  AntigravityAgentBridge,
  isAntigravityRecoveryMessage,
  normalizeAntigravityAutoTriggerFailure,
} from "./antigravity-agent-bridge.js";
import { CodexDriver } from "./codex-driver.js";
import { BridgeManager } from "./bridge-manager.js";
import { MAX_TASK_WAIT_SECONDS } from "./control-api.js";
import { ControlService } from "./control-service.js";
import { registerDashboardAssets } from "./dashboard-static.js";
import { ControlError } from "./errors.js";
import { GameEventReactor, respondToGameEvents } from "./game-event-reactor.js";
import { applyBridgeSettings, describeBridgeSettings } from "./bridge-settings.js";
import {
  HERMES_OWNER,
  HermesAgentBridge,
  HermesAgentError,
  isHermesRecoveryMessage,
} from "./hermes-agent-bridge.js";
import { asHttpClientError } from "./http-error.js";
import { liveFixturesEnabled, registerLiveFixtureRoute } from "./live-fixture-route.js";
import { hermesMcpConfigYaml } from "./hermes-config.js";
import {
  DSH_OWNER,
  DshAgentBridge,
  DshAgentError,
  dshMcpPatchYaml,
  isDshRecoveryMessage,
} from "./dsh-agent-bridge.js";
import { createMinecraftMcpServer } from "./mcp-server.js";
import { ProviderAwareCodexClient } from "./provider-aware-codex.js";
import {
  bridgeTokenFingerprint,
  loadOrCreateBridgeToken,
  loadOrCreateInstallationId,
  resolveStateDirectory,
} from "./runtime-config.js";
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
  writeRemoteAccessRecord,
} from "./remote-access.js";
import { createPlatformSecretProtector } from "./secret-protector.js";
import { SimulatorBackend } from "./simulator-backend.js";
import { redactSensitiveData, redactSensitiveText } from "./skill-security.js";

const currentDir = path.dirname(fileURLToPath(import.meta.url));
const projectRoot = path.resolve(currentDir, "../../..");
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
const SERVICE_PROTOCOL_VERSION = 2;
const mcpUrl = process.env.MC_MCP_URL ?? `http://127.0.0.1:${port}/mcp`;
const app = Fastify({
  logger: {
    level: process.env.LOG_LEVEL ?? "info",
    redact: {
      paths: [
        "req.headers.authorization",
        "req.headers.cookie",
        "req.headers.x-api-key",
        "headers.authorization",
        "headers.cookie",
        "apiKey",
        "token",
        "password",
        "secret",
      ],
      censor: "[REDACTED]",
    },
    serializers: {
      // Same fields as Fastify's default request serializer, but the remote
      // login link's ?access_token= never reaches the log.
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
const aiProviders = new AiProviderStore({
  stateDirectory,
  mcpUrl,
  protector: createPlatformSecretProtector({ stateDirectory }),
});
const providerClient = new ProviderAwareCodexClient({
  store: aiProviders,
  control: service,
  mcpUrl,
});
const codexDriver = new CodexDriver({
  control: service,
  events: service.events,
  codex: providerClient,
  projectRoot,
  mcpUrl,
  stateDirectory,
});
const antigravityAgent = new AntigravityAgentBridge({
  stateDirectory,
  controlBaseUrl: `http://127.0.0.1:${port}`,
  ...(process.env.MC_ANTIGRAVITY_HOME ? { antigravityHome: process.env.MC_ANTIGRAVITY_HOME } : {}),
  ...(process.env.MC_ANTIGRAVITY_CONFIG_PATH
    ? { antigravityConfigPath: process.env.MC_ANTIGRAVITY_CONFIG_PATH }
    : {}),
  ...(process.env.MC_ANTIGRAVITY_LOG_PATH ? { antigravityLogPath: process.env.MC_ANTIGRAVITY_LOG_PATH } : {}),
  ...(process.env.MC_ANTIGRAVITY_CONVERSATION_TITLE
    ? { requiredConversationTitle: process.env.MC_ANTIGRAVITY_CONVERSATION_TITLE }
    : {}),
});
const ANTIGRAVITY_DIRECTED_MESSAGE = /^\s*@?(?:反重力|antigravity)(?:\s*[,，:：]\s*|\s+)(.+)$/iu;
const HERMES_DIRECTED_MESSAGE = /^\s*@?(?:hermes|赫尔墨斯)(?:\s*[,，:：]\s*|\s+)(.+)$/iu;
const DSH_DIRECTED_MESSAGE = /^\s*@?(?:dsh|deepseek)(?:\s*[,，:：]\s*|\s+)(.+)$/iu;
type ExternalAgentRoute = "antigravity" | "hermes" | "dsh";

function externalRouteForTarget(target: ChatSettings["target"]): ExternalAgentRoute | null {
  if (target === "antigravity-mcp") return "antigravity";
  if (target === "hermes-agent") return "hermes";
  if (target === "dsh-agent") return "dsh";
  return null;
}
const hermesAgent = new HermesAgentBridge({
  stateDirectory,
  resolveProvider: () => aiProviders.hermesRuntime(),
});
const dshAgent = new DshAgentBridge({
  stateDirectory,
  mcpUrl,
  skillDirectory: path.join(projectRoot, ".agents", "skills", "play-minecraft"),
});
const gameEventReactor = new GameEventReactor({
  settings: (id) => service.getChatSettings(id),
  react: async (events, settings) => {
    service.events.publish({
      type: "system", companionId: events[0]!.companionId,
      message: `收到 ${settings.playerName} 的游戏事件：${events.map((event) => event.message).join("；")}`,
      data: { source: "game-event", kinds: events.map((event) => event.kind) },
    });
    await respondToGameEvents(events, settings, {
      control: service,
      antigravity: antigravityAgent,
      hermes: hermesAgent,
      dsh: dshAgent,
      codex: providerClient,
    });
  },
  onError: (companionId, error) => service.events.publish({
    type: "warning", companionId,
    message: `游戏事件回应失败：${redactSensitiveText(error instanceof Error ? error.message : String(error))}`,
  }),
});
app.addHook("onClose", async () => { gameEventReactor.close(); });
const bridgeManager = new BridgeManager({
  service,
  token: bridgeToken,
  onGameEvent: (event) => gameEventReactor.handle(event),
  onSettingsRequest: async (request) => {
    const dependencies = {
      getChatSettings: (id?: string) => service.getChatSettings(id),
      updateChatSettings: (input: Parameters<typeof service.updateChatSettings>[0]) => service.updateChatSettings(input),
      getAutonomySettings: () => service.getAutonomySettings(),
      updateAutonomySettings: (input: Parameters<typeof service.updateAutonomySettings>[0]) => service.updateAutonomySettings(input),
      providers: aiProviders,
    };
    if (request.action === "get") {
      return {
        type: "settings-response",
        requestId: request.requestId,
        ok: true,
        descriptor: await describeBridgeSettings(dependencies, request.companionId),
      };
    }
    const result = await applyBridgeSettings(dependencies, request.companionId, request.patch ?? {});
    const failed = Object.keys(result.errors).length;
    if (Object.keys(request.patch ?? {}).length > failed) {
      service.events.publish({
        type: "system",
        companionId: request.companionId,
        message: "已从游戏内设置界面修改控制程序设置",
        data: { source: "in-game-settings", keys: Object.keys(request.patch ?? {}).slice(0, 32) },
      });
    }
    return {
      type: "settings-response",
      requestId: request.requestId,
      ok: failed === 0,
      descriptor: result.descriptor,
      ...(failed ? { errors: result.errors, message: `${failed} 项未保存` } : {}),
    };
  },
  onMarkEvent: async (event) => {
    const target = event.target;
    const where = target?.blockPosition ?? target?.position;
    const coordinates = where ? ` (${Math.round(where.x)}, ${Math.round(where.y)}, ${Math.round(where.z)})` : "";
    const summary = event.action === "clear"
      ? `${event.playerName} 清除了全部标记`
      : event.action === "remove"
        ? `${event.playerName} 取消了标记 #${target?.index ?? "?"} ${target?.label ?? ""}`.trim()
        : `${event.playerName} 标记了 #${target?.index ?? "?"} ${target?.label ?? ""}${coordinates}`;
    service.events.publish({
      type: "system",
      companionId: event.companionId,
      message: summary,
      data: {
        source: "mark",
        action: event.action,
        remaining: event.remaining,
        ...(target ? { target: { index: target.index, kind: target.kind, typeId: target.typeId, label: target.label } } : {}),
      },
    });
    if (!event.notify || event.action !== "add" || !target) return;
    const facts = target.facts.slice(0, 4).join("；");
    await gameEventReactor.handle({
      type: "game-event",
      companionId: event.companionId,
      messageId: event.messageId,
      kind: "mark",
      playerName: event.playerName,
      message: `标记 #${target.index} ${target.label}${coordinates}${facts ? `：${facts}` : ""}`.slice(0, 512),
      at: event.at,
    });
  },
  onDiagnostic: (message) => app.log.warn({ component: "minecraft-bridge" }, redactSensitiveText(message)),
  onChat: async (message) => {
    const settings = await service.getChatSettings(message.companionId);
    const configuredPlayer = message.sender.trim().toLocaleLowerCase() === settings.playerName.trim().toLocaleLowerCase();
    if (configuredPlayer && isAntigravityRecoveryMessage(message.message)) {
      try {
        const recovered = await antigravityAgent.recoverBoundConversation();
        await service.sendChat(message.companionId, recovered.message, "antigravity-recovery", { phase: "chat" });
      } catch (caught) {
        const detail = redactSensitiveText(caught instanceof Error ? caught.message : String(caught));
        await service.sendChat(
          message.companionId,
          `反重力恢复失败：${detail}`,
          "antigravity-recovery",
          { phase: "chat" },
        ).catch(() => undefined);
      }
      return true;
    }
    if (configuredPlayer && isHermesRecoveryMessage(message.message)) {
      try {
        const reset = await hermesAgent.resetSession();
        await service.sendChat(message.companionId, reset.message, "hermes-recovery", { phase: "chat" });
      } catch (caught) {
        const detail = redactSensitiveText(caught instanceof Error ? caught.message : String(caught));
        await service.sendChat(message.companionId, `Hermes 会话重置失败：${detail}`, "hermes-recovery", { phase: "chat" })
          .catch(() => undefined);
      }
      return true;
    }
    if (configuredPlayer && isDshRecoveryMessage(message.message)) {
      try {
        const reset = await dshAgent.resetSession();
        await service.sendChat(message.companionId, reset.message, "dsh-recovery", { phase: "chat" });
      } catch (caught) {
        const detail = redactSensitiveText(caught instanceof Error ? caught.message : String(caught));
        await service.sendChat(message.companionId, `DSH 会话重置失败：${detail}`, "dsh-recovery", { phase: "chat" })
          .catch(() => undefined);
      }
      return true;
    }
    if (configuredPlayer) {
      autonomyScheduler.notePlayerActivity(message.companionId);
      if (await handleAutonomyCommand(message.companionId, message.message)) return true;
    }
    const directedAntigravity = message.message.match(ANTIGRAVITY_DIRECTED_MESSAGE);
    const directedHermes = directedAntigravity ? null : message.message.match(HERMES_DIRECTED_MESSAGE);
    const directedDsh = directedAntigravity || directedHermes ? null : message.message.match(DSH_DIRECTED_MESSAGE);
    const directedText = directedAntigravity?.[1] ?? directedHermes?.[1] ?? directedDsh?.[1];
    const routedMessage = directedText
      ? { ...message, message: directedText }
      : message;
    const immediate = await codexDriver.handleImmediateInGameChat(routedMessage);
    if (immediate.handled) return true;
    if (!directedText) {
      const localResult = await codexDriver.handleInGameChat({
        companionId: message.companionId,
        sender: message.sender,
        message: message.message,
      });
      if (localResult.handled) return true;
    }
    const externalAgent: ExternalAgentRoute | null = directedAntigravity?.[1]
      ? "antigravity"
      : directedHermes?.[1]
        ? "hermes"
        : directedDsh?.[1]
          ? "dsh"
          : externalRouteForTarget(settings.target);
    if (externalAgent) {
      const recorded = await service.recordIncomingChat(
        routedMessage,
        Boolean(directedText),
      );
      if (!recorded) return false;
      dispatchExternalAgentTurn(externalAgent, recorded, settings);
      return true;
    }
    return false;
  },
});

/**
 * Starts one Hermes, DSH or Antigravity turn for a recorded message. Autonomous turns
 * always use the one-decision smart route and never chat a failure to the player:
 * the autonomy scheduler backs off instead.
 */
function dispatchExternalAgentTurn(
  externalAgent: ExternalAgentRoute,
  recorded: ChatMessage,
  settings: ChatSettings,
  autonomy?: AutonomyBriefing,
): void {
  const owner = externalAgent === "hermes" ? HERMES_OWNER : externalAgent === "dsh" ? DSH_OWNER : "antigravity-autoplay";
  const turnSettings: ChatSettings = autonomy ? { ...settings, actionMode: "smart" } : settings;
  // Smart-mode decisions are one-use and expire. Build them when the turn
  // actually starts so time spent queued behind earlier turns does not
  // consume the decision's lifetime or hand the agent a stale pose.
  let interactionId: string | undefined;
  const buildContext = () => {
    if (turnSettings.actionMode !== "smart") return undefined;
    const snapshot = service.getSnapshot(recorded.companionId);
    const activeTaskId = service.getCompanion(recorded.companionId).activeTaskId;
    let activeTask: { kind: string; status: string; progress: number } | undefined;
    try {
      const task = activeTaskId ? service.getTask(activeTaskId) : undefined;
      if (task) activeTask = { kind: task.spec.kind, status: task.status, progress: Math.round(task.progress * 100) / 100 };
    } catch {
      // A task that was pruned between the two reads is simply not reported.
    }
    interactionId = service.beginAiDecision(recorded, owner);
    return {
      interactionId,
      capabilityCatalog: [
        ...service.listSkills().map((skill) => (
          `skill ${skill.id}: ${skill.name}; parameters=${skill.parameters.map((parameter) => parameter.name).join(",") || "none"}`
        )),
        ...service.listBuildPlans().filter((plan) => plan.confirmed).map((plan) => (
          `build ${plan.id}: ${plan.name}; blocks=${plan.blocks.length}`
        )),
      ],
      snapshot: { dimension: snapshot.dimension, position: snapshot.position, yaw: snapshot.yaw },
      ...(snapshot.markedTargets?.length ? { markedTargets: snapshot.markedTargets } : {}),
      ...(activeTask ? { activeTask } : {}),
      ...(autonomy ? { autonomy } : {}),
    };
  };
  if (externalAgent === "hermes" || externalAgent === "dsh") {
    const turn = externalAgent === "hermes"
      ? hermesAgent.trigger(recorded, turnSettings, buildContext)
      : dshAgent.trigger(recorded, turnSettings, buildContext);
    void turn.catch(async (caught) => {
      if (interactionId) service.cancelAiDecision(interactionId);
      const failure = redactSensitiveText(caught instanceof Error ? caught.message : String(caught));
      const code = caught instanceof HermesAgentError || caught instanceof DshAgentError
        ? caught.code
        : externalAgent === "hermes" ? "HERMES_TURN_FAILED" : "DSH_TURN_FAILED";
      app.log.warn({ component: owner, code, failure }, "External agent auto trigger failed");
      service.events.publish({ type: "warning", companionId: recorded.companionId, message: failure });
      if (!autonomy) await service.sendChat(recorded.companionId, failure, owner).catch(() => undefined);
    });
    return;
  }
  const context = buildContext();
  void antigravityAgent.trigger(recorded, turnSettings, context).catch(async (caught) => {
    if (interactionId) service.cancelAiDecision(interactionId);
    const normalized = normalizeAntigravityAutoTriggerFailure(caught);
    const failure = redactSensitiveText(normalized.message);
    if (!normalized.notifyPlayer) {
      app.log.debug({ component: "antigravity-autoplay", code: normalized.code }, "Antigravity retry suppressed");
      return;
    }
    app.log.warn({ component: "antigravity-autoplay", code: normalized.code, failure }, "Antigravity auto trigger failed");
    service.events.publish({
      type: "warning",
      companionId: recorded.companionId,
      message: failure,
    });
    if (!autonomy) await service.sendChat(recorded.companionId, failure, "antigravity-autoplay").catch(() => undefined);
  });
}

const autonomyScheduler = new AutonomyScheduler({
  control: {
    listCompanions: () => service.listCompanions(),
    listTasks: () => service.listTasks(),
    listGoals: () => service.listGoals(),
    getChatSettings: (companionId) => service.getChatSettings(companionId),
    getAutonomySettings: () => service.getAutonomySettings(),
  },
  wake: async (companionId, briefing, settings) => {
    const message = autonomySyntheticMessage(briefing);
    const route = externalRouteForTarget(settings.target);
    if (route) {
      const recorded = await service.recordIncomingChat(
        { companionId, sender: settings.playerName, message, at: new Date().toISOString() },
        true,
      );
      if (!recorded) throw new Error("自主唤醒没有找到配置的玩家");
      dispatchExternalAgentTurn(route, recorded, settings, briefing);
      return;
    }
    await codexDriver.enqueue({ companionId, sender: settings.playerName, message, autonomy: briefing });
  },
  onWake: (companionId, briefing) => service.events.publish({
    type: "system",
    companionId,
    message: briefing.reason === "task-failed" ? "任务失败，已唤醒 AI 重新规划" : "同伴空闲，已唤醒 AI 按长期目标自主行动",
    data: { autonomy: true, reason: briefing.reason },
  }),
  onError: (companionId, error) => service.events.publish({
    type: "warning",
    companionId,
    message: `自主唤醒失败：${redactSensitiveText(error instanceof Error ? error.message : String(error))}`,
  }),
});
service.events.subscribe((event) => {
  if (event.data?.emergencyStop === true) autonomyScheduler.noteEmergencyStop();
});
autonomyScheduler.start();
app.addHook("onClose", async () => { autonomyScheduler.stop(); });

async function handleAutonomyCommand(companionId: string, text: string): Promise<boolean> {
  const command = parseAutonomyCommand(text);
  if (!command) return false;
  let reply: string;
  if (command.kind === "query") {
    const current = await service.getAutonomySettings();
    reply = `长期目标：${current.objective}（自主模式${current.enabled ? "已开启" : "未开启"}）`;
  } else if (command.kind === "disable") {
    await service.updateAutonomySettings({ enabled: false });
    reply = "好，我不再自己找事做了，有需要叫我。";
  } else {
    const updated = await service.updateAutonomySettings(
      command.kind === "set-objective" ? { enabled: true, objective: command.objective } : { enabled: true },
    );
    reply = `好，没事做的时候我会自己朝这个目标努力：${updated.objective}`;
  }
  await service.sendChat(companionId, reply.slice(0, 256), "autonomy", { phase: "chat" });
  return true;
}

let remoteServer: Server | null = null;
if (remoteAccess && remoteToken) {
  registerRemoteAuth(app, { token: remoteToken, tlsEnabled: remoteAccess.tls !== null });
  app.addHook("onClose", async () => { await closeRemoteListener(remoteServer); });
}

await app.register(cors, {
  origin: [/^http:\/\/(127\.0\.0\.1|localhost)(:\d+)?$/],
});
await app.register(websocket);

app.get("/api/health", async () => {
  const companions = service.listCompanions();
  const minecraftBridge = bridgeManager.readiness();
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
    companions: companions.length,
    connectedCompanions: companions.filter((companion) => companion.connected).length,
    minecraftBridge,
  };
});

app.get("/api/antigravity/status", async () => antigravityAgent.status());
app.post<{ Body: { title?: string } }>("/api/antigravity/bind", async (request) => (
  antigravityAgent.bindConversationByTitle(request.body?.title ?? "")
));
app.post("/api/antigravity/bind-latest", async () => antigravityAgent.bindLatestConversation());
app.post("/api/antigravity/recover", async () => antigravityAgent.recoverBoundConversation());
app.get("/api/hermes/status", async () => hermesAgent.status());
app.get("/api/autonomy", async () => service.getAutonomySettings());
app.put("/api/autonomy", async (request) => service.updateAutonomySettings(autonomySettingsDraftSchema.parse(request.body ?? {})));
app.post("/api/hermes/reset-session", async () => hermesAgent.resetSession());
app.get("/api/dsh/status", async () => dshAgent.status());
app.post("/api/dsh/reset-session", async () => dshAgent.resetSession());

app.get("/api/companions", async () => ({ companions: service.listCompanions() }));
app.get<{ Params: { id: string } }>("/api/companions/:id", async (request) => service.getCompanion(request.params.id));
app.get<{ Params: { id: string } }>("/api/companions/:id/snapshot", async (request) => service.getSnapshot(request.params.id));
if (liveFixturesEnabled()) registerLiveFixtureRoute(app, service);
app.get("/api/tasks", async () => ({ tasks: service.listTasks() }));
app.get<{ Params: { id: string }; Querystring: { waitSeconds?: string } }>("/api/tasks/:id", async (request, reply) => {
  const waitSeconds = z.coerce.number().int().min(0).max(MAX_TASK_WAIT_SECONDS).default(0)
    .parse(request.query.waitSeconds);
  if (!waitSeconds) return service.getTask(request.params.id);

  const controller = new AbortController();
  const close = () => controller.abort();
  reply.raw.once("close", close);
  try {
    return await service.waitForTask(request.params.id, waitSeconds, controller.signal);
  } catch (error) {
    if (!controller.signal.aborted) throw error;
    reply.hijack();
  } finally {
    reply.raw.off("close", close);
  }
});
app.get<{ Querystring: { companionId?: string } }>("/api/chat/settings", async (request) => (
  service.getChatSettings(request.query.companionId)
));
app.put<{ Body: unknown }>("/api/chat/settings", async (request) => (
  service.updateChatSettings(chatSettingsDraftSchema.parse(request.body))
));
app.post<{ Params: { interactionId: string }; Body: unknown }>(
  "/api/ai/decisions/:interactionId",
  async (request) => {
    const body = z.object({ decision: aiTaskDecisionSchema }).parse(request.body);
    return service.submitAiDecision(request.params.interactionId, body.decision);
  },
);
app.get("/api/agent/goals", async () => ({ goals: service.listGoals() }));
app.post<{ Body: unknown }>("/api/agent/goals", async (request, reply) => {
  const body = z.object({
    companionId: z.string().trim().min(1),
    spec: goalSpecSchema,
    owner: z.string().trim().min(1).default("dashboard"),
  }).parse(request.body);
  return reply.code(202).send(service.submitGoal(body.companionId, body.spec, body.owner));
});
app.get<{ Params: { id: string } }>("/api/agent/goals/:id", async (request) => service.getGoal(request.params.id));
app.get<{ Params: { id: string } }>("/api/agent/goals/:id/plan", async (request) => service.getPlan(request.params.id));
app.post<{ Params: { id: string }; Body: unknown }>("/api/agent/goals/:id/advance", async (request) => {
  const body = z.object({
    owner: z.string().trim().min(1).default("dashboard"),
    aiDecisionInteractionId: z.string().trim().min(1).max(128).optional(),
  }).parse(request.body ?? {});
  return service.advanceGoal(request.params.id, body.owner, {
    ...(body.aiDecisionInteractionId ? { aiDecisionInteractionId: body.aiDecisionInteractionId } : {}),
  });
});
app.post<{ Params: { id: string }; Body: unknown }>("/api/agent/goals/:id/pause", async (request) => {
  const body = z.object({ reason: z.string().min(1).max(200).default("Dashboard paused goal") }).parse(request.body ?? {});
  return service.pauseGoal(request.params.id, body.reason);
});
app.post<{ Params: { id: string } }>("/api/agent/goals/:id/resume", async (request) => service.resumeGoal(request.params.id));
app.post<{ Params: { id: string }; Body: unknown }>("/api/agent/goals/:id/cancel", async (request) => {
  const body = z.object({ reason: z.string().min(1).max(200).default("Dashboard cancelled goal") }).parse(request.body ?? {});
  return service.cancelGoal(request.params.id, body.reason);
});
app.get<{ Querystring: { query?: string; topic?: string | string[] } }>("/api/agent/knowledge", async (request) => {
  const topics = Array.isArray(request.query.topic)
    ? request.query.topic
    : request.query.topic
      ? [request.query.topic]
      : [];
  const parsed = z.object({
    query: z.string().trim().max(240).default(""),
    topics: z.array(knowledgeTopicSchema).max(16).default([]),
  }).parse({ query: request.query.query ?? "", topics });
  return { records: service.queryKnowledge(parsed.query, parsed.topics) };
});
app.get<{ Querystring: { worldId?: string } }>("/api/agent/facilities", async (request) => ({
  facilities: service.listFacilities(request.query.worldId),
}));
app.post<{ Body: unknown }>("/api/agent/facilities", async (request, reply) => {
  const input = facilityRecordSchema.omit({ id: true, createdAt: true, updatedAt: true, lastUsedAt: true }).extend({
    id: z.string().uuid().optional(),
  }).parse(request.body);
  return reply.code(201).send(service.registerFacility(input));
});
app.get<{ Querystring: { afterSequence?: string; limit?: string } }>("/api/chat/messages", async (request) => {
  const query = z.object({
    afterSequence: z.coerce.number().int().nonnegative().default(0),
    limit: z.coerce.number().int().min(1).max(100).default(50),
  }).parse(request.query);
  const [settings, messages] = await Promise.all([
    service.getChatSettings(),
    Promise.resolve(service.listChatMessages(query.afterSequence, query.limit)),
  ]);
  return {
    settings,
    messages,
    nextSequence: messages.at(-1)?.sequence ?? query.afterSequence,
  };
});
app.get("/api/build-plans", async () => ({ plans: service.listBuildPlans() }));
app.get<{ Params: { id: string } }>("/api/build-plans/:id", async (request) => service.getBuildPlan(request.params.id));
app.get("/api/skills", async () => ({ skills: service.listSkills() }));
app.get<{ Params: { id: string } }>("/api/skills/:id", async (request) => service.getSkill(request.params.id));

app.put<{ Params: { id: string }; Body: unknown }>("/api/skills/:id", async (request) => {
  const draft = declarativeSkillDraftSchema.parse(request.body);
  if (draft.id !== request.params.id) {
    throw new ControlError({ code: "SKILL_ID_MISMATCH", message: "路径中的技能 ID 与配置不一致", statusCode: 400 });
  }
  return service.saveSkill(draft);
});

app.delete<{ Params: { id: string } }>("/api/skills/:id", async (request, reply) => {
  service.removeSkill(request.params.id);
  return reply.code(204).send();
});

app.post<{ Params: { id: string }; Body: unknown }>("/api/skills/:id/review", async (request) => {
  const body = z.object({ approved: z.boolean() }).parse(request.body);
  return service.reviewSkill(request.params.id, body.approved);
});

app.get("/api/ai/providers", async () => ({ providers: await aiProviders.list() }));
app.get<{ Params: { id: string } }>("/api/ai/providers/:id", async (request) => aiProviders.get(request.params.id));

app.post<{ Body: unknown }>("/api/ai/providers", async (request, reply) => {
  const draft = aiProviderDraftSchema.parse(request.body);
  return reply.code(201).send(await aiProviders.create(draft));
});

app.put<{ Params: { id: string }; Body: unknown }>("/api/ai/providers/:id", async (request) => {
  const body = z.object({
    profile: aiProviderDraftSchema,
    clearApiKey: z.boolean().default(false),
  }).parse(request.body);
  return aiProviders.update(request.params.id, body.profile, body.clearApiKey);
});

app.delete<{ Params: { id: string } }>("/api/ai/providers/:id", async (request, reply) => {
  await aiProviders.remove(request.params.id);
  return reply.code(204).send();
});

app.post<{ Params: { id: string } }>("/api/ai/providers/:id/activate", async (request) => aiProviders.activate(request.params.id));
app.post<{ Params: { id: string } }>("/api/ai/providers/:id/test", async (request) => {
  const provider = await aiProviders.runtime(request.params.id);
  if (provider.kind !== "hermes-agent") return providerClient.testProvider(request.params.id);
  try {
    return await aiProviders.recordTest(provider.id, true, await hermesAgent.test(provider));
  } catch (caught) {
    const detail = redactSensitiveText(caught instanceof Error ? caught.message : String(caught));
    return aiProviders.recordTest(provider.id, false, `连接测试失败：${detail}`);
  }
});

app.get("/api/ai/mcp-config", async () => ({
  url: mcpUrl,
  hermes: {
    yaml: hermesMcpConfigYaml({
      mcpUrl,
      nodePath: process.execPath,
      stdioScript: path.resolve(currentDir, "mcp-stdio.js"),
      controlUrl: `http://127.0.0.1:${port}`,
    }),
  },
  dsh: {
    /** `--patch` file for `dsh --profile headless`; the control service generates the same file for its own runs. */
    patchYaml: dshMcpPatchYaml(mcpUrl),
  },
  antigravity: {
    mcpServers: {
      wayfellow: {
        command: process.execPath,
        args: [path.resolve(currentDir, "mcp-stdio.js")],
        env: { MC_COMPANION_URL: `http://127.0.0.1:${port}` },
      },
    },
  },
}));

app.post<{ Body: unknown }>("/api/build-plans/preview", async (request, reply) => {
  const draft = buildPlanDraftSchema.parse(request.body);
  return reply.code(201).send(service.previewBuild(draft));
});

app.post<{ Body: unknown }>("/api/build-plans/import", async (request, reply) => {
  const input = buildImportRequestSchema.parse(request.body);
  return reply.code(201).send(await service.importBuild(input));
});

app.post<{ Params: { id: string } }>("/api/build-plans/:id/confirm", async (request) => service.confirmBuild(request.params.id));

app.post<{ Params: { id: string }; Body: unknown }>("/api/companions/:id/tasks", async (request, reply) => {
  const body = z.object({
    spec: taskSpecSchema,
    owner: z.string().min(1).default("dashboard"),
    replaceConflictingDelivery: z.boolean().default(false),
    aiDecisionInteractionId: z.string().trim().min(1).max(128).optional(),
  }).parse(request.body);
  return reply.code(202).send(service.assignTask(request.params.id, body.spec, body.owner, {
    replaceConflictingDelivery: body.replaceConflictingDelivery,
    ...(body.aiDecisionInteractionId
      ? { aiDecisionInteractionId: body.aiDecisionInteractionId }
      : {}),
  }));
});

app.post<{ Params: { id: string }; Body: unknown }>("/api/companions/:id/tasks/retry-build", async (request, reply) => {
  const body = z.object({
    owner: z.string().min(1).default("dashboard"),
    requestedBy: z.string().trim().min(1).max(64).optional(),
    aiDecisionInteractionId: z.string().trim().min(1).max(128).optional(),
  }).parse(request.body ?? {});
  return reply.code(202).send(service.retryLatestBuildTask(
    request.params.id,
    body.owner,
    body.requestedBy,
    body.aiDecisionInteractionId
      ? { aiDecisionInteractionId: body.aiDecisionInteractionId }
      : {},
  ));
});

app.post<{ Params: { id: string }; Body: unknown }>("/api/tasks/:id/cancel", async (request) => {
  const body = z.object({ reason: z.string().min(1).default("用户取消") }).parse(request.body ?? {});
  return service.cancelTask(request.params.id, body.reason);
});

app.post<{ Params: { id: string }; Body: unknown }>("/api/tasks/:id/retry", async (request, reply) => {
  const body = z.object({
    owner: z.string().min(1).default("dashboard"),
    aiDecisionInteractionId: z.string().trim().min(1).max(128).optional(),
  }).parse(request.body ?? {});
  return reply.code(202).send(service.retryTask(
    request.params.id,
    body.owner,
    body.aiDecisionInteractionId
      ? { aiDecisionInteractionId: body.aiDecisionInteractionId }
      : {},
  ));
});

app.post<{ Params: { id: string }; Body: unknown }>("/api/companions/:id/chat", async (request, reply) => {
  const body = z.object({
    message: z.string().min(1).max(256),
    owner: z.string().min(1).default("dashboard"),
    interactionId: z.string().trim().min(1).max(128).optional(),
    phase: z.enum(["start", "progress", "terminal", "chat"]).optional(),
  }).parse(request.body);
  await service.sendChat(request.params.id, body.message, body.owner, {
    ...(body.interactionId ? { interactionId: body.interactionId } : {}),
    ...(body.phase ? { phase: body.phase } : {}),
  });
  return reply.code(202).send({ ok: true });
});

app.post<{ Params: { id: string }; Body: unknown }>("/api/companions/:id/actions", async (request, reply) => {
  const body = z.object({
    action: companionActionSchema,
    aiDecisionInteractionId: z.string().trim().min(1).max(128).optional(),
  }).parse(request.body);
  return reply.code(202).send(await service.controlCompanion(
    request.params.id,
    body.action,
    body.aiDecisionInteractionId
      ? { aiDecisionInteractionId: body.aiDecisionInteractionId }
      : {},
  ));
});

app.post<{ Params: { id: string }; Body: unknown }>("/api/companions/:id/lease", async (request) => {
  const body = z.object({ owner: z.string().min(1), force: z.boolean().default(false) }).parse(request.body);
  return service.acquireLease(request.params.id, body.owner, body.force);
});

app.delete<{ Params: { id: string }; Body: unknown }>("/api/companions/:id/lease", async (request) => {
  const body = z.object({ owner: z.string().min(1) }).parse(request.body);
  return service.releaseLease(request.params.id, body.owner);
});

app.post<{ Body: unknown }>("/api/emergency-stop", async (request, reply) => {
  const body = z.object({ disconnect: z.boolean().default(false) }).parse(request.body ?? {});
  await service.emergencyStop(body.disconnect);
  return reply.code(202).send({ ok: true });
});

app.get("/api/codex/status", async () => codexDriver.status());
app.get<{ Params: { id: string } }>("/api/codex/requests/:id", async (request, reply) => {
  const item = codexDriver.getRequest(request.params.id);
  if (!item) return reply.code(404).send({ error: { code: "CODEX_REQUEST_NOT_FOUND", message: "找不到 Codex 请求" } });
  return item;
});

app.post<{ Body: unknown }>("/api/codex/message", async (request, reply) => {
  const body = z.object({
    companionId: z.string().min(1),
    sender: z.string().min(1).max(64),
    message: z.string().min(1).max(1_000),
    imagePath: z.string().min(1).optional(),
    inGame: z.boolean().default(true),
  }).parse(request.body);
  const driverInput = {
    companionId: body.companionId,
    sender: body.sender,
    message: body.message,
    ...(body.imagePath ? { imagePath: body.imagePath } : {}),
  };
  const result = body.inGame
    ? await codexDriver.handleImmediateInGameChat(driverInput).then(
      async (immediate) => immediate.handled ? immediate : codexDriver.handleInGameChat(driverInput),
    )
    : { handled: true, request: await codexDriver.enqueue(driverInput) };
  return reply.code(result.handled ? 202 : 200).send(result);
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
  const mcpServer = createMinecraftMcpServer(service);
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
      reply.raw.end(JSON.stringify({
        jsonrpc: "2.0",
        error: { code: -32603, message: "Internal MCP error" },
        id: null,
      }));
    }
  } finally {
    reply.raw.off("close", close);
    await mcpServer.close().catch(() => undefined);
  }
});

app.setErrorHandler((error, _request, reply) => {
  if (error instanceof ControlError) {
    return reply.code(error.statusCode).send({
      error: {
        code: error.code,
        message: error.message,
        retryable: error.retryable,
        suggestedRecovery: error.suggestedRecovery,
      },
    });
  }
  if (error instanceof z.ZodError) {
    return reply.code(400).send({
      error: { code: "INVALID_INPUT", message: z.prettifyError(error), retryable: false },
    });
  }
  const clientError = asHttpClientError(error);
  if (clientError) {
    return reply.code(clientError.statusCode).send({
      error: { code: "INVALID_INPUT", message: clientError.message, retryable: false },
    });
  }
  app.log.error({ error: redactSensitiveData(error instanceof Error ? { name: error.name, message: error.message } : error) });
  return reply.code(500).send({ error: { code: "INTERNAL_ERROR", message: "控制服务发生内部错误", retryable: true } });
});

const dashboardDist = path.resolve(currentDir, "../../dashboard/dist");
try {
  await registerDashboardAssets(app, dashboardDist);
} catch (error) {
  app.log.debug({ error: redactSensitiveData(error instanceof Error ? { name: error.name, message: error.message } : error) }, "Dashboard assets are not built yet");
}

await app.listen({ host: "127.0.0.1", port });
app.log.info(`wu's Wayfellow: http://127.0.0.1:${port}`);
if (remoteAccess) {
  remoteServer = await startRemoteListener(app, remoteAccess);
  await writeRemoteAccessRecord(stateDirectory, remoteAccess);
  const hosts = reachableHosts(remoteAccess.listen.host).join(", ");
  app.log.info(`Remote access on ${remoteListenDescription(remoteAccess)} (LAN: ${hosts}). Run "npm run remote:info" for the game PC settings.`);
  if (!remoteAccess.tls) {
    app.log.warn("Remote access is plain HTTP: tokens travel unencrypted unless a TLS proxy, VPN or SSH tunnel sits in front.");
  }
}

export { aiProviders, app, codexDriver, providerClient, service };
