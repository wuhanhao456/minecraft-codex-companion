package io.github.wuhanhao456.wayfellow.forge;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import io.github.wuhanhao456.wayfellow.client.BridgeConfig;
import io.github.wuhanhao456.wayfellow.forge.client.ForgeNpcActor;
import io.github.wuhanhao456.wayfellow.network.SnapshotWire;
import com.mojang.logging.LogUtils;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.Container;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.api.distmarker.Dist;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import org.slf4j.Logger;


@SuppressWarnings("deprecation")
public final class WayfellowNetwork {
    private static final String VERSION = "3";
    private static final int MAX_PAYLOAD = 1_048_576;
    private static final BridgeConfig CONFIG = BridgeConfig.load();
    private static final NpcSnapshotFactory SNAPSHOTS = new NpcSnapshotFactory();
    private static final SnapshotWire.Publisher<ServerGamePacketListenerImpl> SNAPSHOT_WIRE = new SnapshotWire.Publisher<>();
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long BACKGROUND_PAUSE_LEASE_MILLIS = 30_000L;
    private static final int MAX_RECIPE_QUERIES_PER_PLAYER = 8;
    private static final java.util.Map<ServerGamePacketListenerImpl, Integer> RECIPE_QUERIES_IN_FLIGHT =
        new java.util.concurrent.ConcurrentHashMap<>();

    private WayfellowNetwork() {
    }

    /** Registered on the mod bus; both payloads use the same versioned registrar as Forge's channel. */
    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(VERSION);
        registrar.playToServer(ClientMessage.TYPE, ClientMessage.CODEC, WayfellowNetwork::handleClientMessage);
        registrar.playToClient(ServerMessage.TYPE, ServerMessage.CODEC, WayfellowNetwork::handleServerMessage);
        io.github.wuhanhao456.wayfellow.forge.model.CompanionModelNetwork.register(registrar);
    }

    public static void sendToServer(String type, JsonObject payload) {
        PacketDistributor.sendToServer(new ClientMessage(type, payload == null ? "{}" : payload.toString()));
    }

    public static void sendSnapshot(ServerPlayer player, WayfellowNpcEntity npc) {
        sendSnapshot(player, npc, false);
    }

    private static void sendSnapshot(ServerPlayer player, WayfellowNpcEntity npc, boolean forceFull) {
        SnapshotWire.Frame frame = SNAPSHOT_WIRE.publish(player.connection, SNAPSHOTS.capture(npc, player, npc.settings()), forceFull);
        send(player, new ServerMessage(frame.type(), frame.payload()));
    }

    public static void sendProgress(WayfellowNpcEntity npc, String taskId, double progress, String message) {
        sendProgress(npc, taskId, progress, message, "active", null);
    }

    public static void sendProgress(
        WayfellowNpcEntity npc,
        String taskId,
        double progress,
        String message,
        TaskProgressCounts counts
    ) {
        sendProgress(npc, taskId, progress, message, "active", counts);
    }

    public static void sendProgress(WayfellowNpcEntity npc, String taskId, double progress, String message, String phase) {
        sendProgress(npc, taskId, progress, message, phase, null);
    }

    public static void sendProgress(
        WayfellowNpcEntity npc,
        String taskId,
        double progress,
        String message,
        String phase,
        TaskProgressCounts counts
    ) {
        sendProgress(npc, taskId, progress, message, phase, counts, null);
    }

    public static void sendProgress(
        WayfellowNpcEntity npc,
        String taskId,
        double progress,
        String message,
        String phase,
        TaskProgressCounts counts,
        BlockPos resolvedPlacementAnchor
    ) {
        ServerPlayer owner = npc.owner();
        if (owner == null) return;
        JsonObject payload = new JsonObject();
        payload.addProperty("taskId", taskId);
        payload.addProperty("progress", Math.max(0, Math.min(1, progress)));
        payload.addProperty("message", message);
        payload.addProperty("phase", phase);
        if (counts != null) {
            payload.addProperty("completedCount", counts.completedCount());
            payload.addProperty("targetCount", counts.targetCount());
            payload.addProperty("retainedCount", counts.retainedCount());
        }
        appendResolvedPlacementAnchor(payload, resolvedPlacementAnchor);
        send(owner, "task-progress", payload);
    }

    public static void sendResult(WayfellowNpcEntity npc, String taskId, boolean ok, String message, String code) {
        sendResult(npc, taskId, ok, message, code, null);
    }

    public static void sendResult(
        WayfellowNpcEntity npc,
        String taskId,
        boolean ok,
        String message,
        String code,
        TaskProgressCounts counts
    ) {
        sendResult(npc, taskId, ok, message, code, counts, null);
    }

    public static void sendResult(
        WayfellowNpcEntity npc,
        String taskId,
        boolean ok,
        String message,
        String code,
        TaskProgressCounts counts,
        BlockPos resolvedPlacementAnchor
    ) {
        ServerPlayer owner = npc.owner();
        if (owner == null) return;
        JsonObject payload = new JsonObject();
        payload.addProperty("taskId", taskId);
        payload.addProperty("ok", ok);
        payload.addProperty("message", message);
        if (code != null && !code.isBlank()) payload.addProperty("code", code);
        if (counts != null) {
            payload.addProperty("completedCount", counts.completedCount());
            payload.addProperty("targetCount", counts.targetCount());
            payload.addProperty("retainedCount", counts.retainedCount());
        }
        appendResolvedPlacementAnchor(payload, resolvedPlacementAnchor);
        send(owner, "task-result", payload);
    }

    private static void appendResolvedPlacementAnchor(JsonObject payload, BlockPos anchor) {
        if (anchor == null) return;
        JsonObject value = new JsonObject();
        value.addProperty("x", anchor.getX());
        value.addProperty("y", anchor.getY());
        value.addProperty("z", anchor.getZ());
        payload.add("resolvedPlacementAnchor", value);
    }

    public static void sendSpeech(ServerPlayer player, String message) {
        sendSpeech(player, message, null);
    }

    public static void sendSpeech(ServerPlayer player, String message, String deliveryId) {
        WayfellowNpcEntity npc = NpcManager.find(player);
        String name = npc == null ? CONFIG.name : npc.companionName();
        String text = message.substring(0, Math.min(256, message.length()));
        JsonObject payload = new JsonObject();
        payload.addProperty("name", name);
        payload.addProperty("message", text);
        if (deliveryId != null && !deliveryId.isBlank()) payload.addProperty("deliveryId", deliveryId);
        send(player, "speech", payload);
        broadcastSpeechNearby(player, npc, name, text);
    }

    /**
     * On a dedicated server other players near the companion see what it says
     * as a plain chat line, tagged with the owner so a companion name cannot
     * pass for a server message.
     */
    private static void broadcastSpeechNearby(ServerPlayer owner, WayfellowNpcEntity npc, String name, String text) {
        if (npc == null || !(npc.level() instanceof ServerLevel level)) return;
        int radius = CompanionServerPolicy.get().speechRadius(NpcManager.isDedicated(owner));
        if (radius <= 0) return;
        double maxDistance = (double) radius * radius;
        Component line = Component.literal("<" + name + " · " + owner.getGameProfile().getName() + "> " + text);
        for (ServerPlayer listener : level.players()) {
            if (listener == owner || listener.distanceToSqr(npc) > maxDistance) continue;
            listener.sendSystemMessage(line);
        }
    }

    public static void sendBookDragonInputReset(ServerPlayer player, Entity dragon) {
        if (player == null || dragon == null) return;
        JsonObject payload = new JsonObject();
        payload.addProperty("entityId", dragon.getId());
        payload.addProperty("dragonId", dragon.getUUID().toString());
        send(player, "book-dragon-input-reset", payload);
    }

    private static void send(ServerPlayer player, String type, JsonObject payload) {
        send(player, new ServerMessage(type, payload.toString()));
    }

    private static void send(ServerPlayer player, ServerMessage message) {
        PacketDistributor.sendToPlayer(player, message);
    }

    private static void handleClientMessage(ClientMessage message, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) return;
        if (message.kind.equals("recipe-query")) {
            // Read-only lookups are open to every player with the bridge, not only NPC owners.
            try {
                handleRecipeQuery(player, message.payload);
            } catch (RuntimeException error) {
                LOGGER.warn("Ignored malformed recipe query from {}", player.getGameProfile().getName(), error);
            }
            return;
        }
        if (message.kind.equals("mark-inspect") || message.kind.startsWith("server-settings-")) {
            // Marking and reading the server rules are open to every player with the bridge;
            // editing the rules checks permissions inside.
            try {
                handleSharedMessage(player, message.kind, JsonParser.parseString(message.payload).getAsJsonObject());
            } catch (RuntimeException error) {
                LOGGER.warn("Ignored malformed {} from {}", message.kind, player.getGameProfile().getName(), error);
            }
            return;
        }
        if (!NpcManager.shouldOwnNpc(player)) return;
        JsonObject payload;
        try {
            payload = JsonParser.parseString(message.payload).getAsJsonObject();
        } catch (RuntimeException ignored) {
            return;
        }
        try {
            handleClientMessage(player, message.kind, payload);
        } catch (RuntimeException error) {
            // A malformed packet from one client must not disturb the server.
            LOGGER.warn("Ignored malformed companion message {} from {}", message.kind, player.getGameProfile().getName(), error);
        }
    }

    private static void handleClientMessage(ServerPlayer player, String kind, JsonObject payload) {
        boolean dedicated = NpcManager.isDedicated(player);
        CompanionServerPolicy policy = CompanionServerPolicy.get();
        if (kind.equals("ensure")) {
            SNAPSHOT_WIRE.negotiate(player.connection, payload);
            WayfellowNpcEntity npc = NpcManager.ensureWithoutSnapshot(player);
            if (npc != null) {
                try {
                    applyOwnerSettings(player, npc, payload, dedicated, policy);
                } finally {
                    sendSnapshot(player, npc);
                }
            }
            return;
        }
        WayfellowNpcEntity npc = NpcManager.find(player);
        switch (kind) {
            case "set-food-reserve" -> {
                if (!payload.has("count") || !payload.get("count").isJsonPrimitive()
                    || !payload.getAsJsonPrimitive("count").isNumber()) break;
                double requested = payload.get("count").getAsDouble();
                if (!Double.isFinite(requested) || requested < 0 || requested > 64 || requested != Math.rint(requested)) break;
                int count = (int) requested;
                // On a server the reserve belongs to this player's companion only;
                // the server-wide config file is never rewritten by a client.
                if (!dedicated && !CONFIG.setFoodReserveCount(count)) {
                    sendSpeech(player, "常备口粮设置保存失败，设置未更改，请检查配置文件是否可写");
                    break;
                }
                if (npc == null) npc = NpcManager.ensure(player);
                if (npc != null) {
                    npc.tasks().setFoodReserveCount(count);
                    sendSnapshot(player, npc);
                }
                sendSpeech(player, count == 0
                    ? "已关闭常备安全口粮，不再自动外出补粮。明确找粮和下矿必需补给仍按任务要求执行。"
                    : "已开启常备安全口粮，目标 " + count + " 份。");
            }
            case SnapshotWire.FULL -> {
                SNAPSHOT_WIRE.negotiate(player.connection, payload);
                if (npc == null) npc = NpcManager.ensureWithoutSnapshot(player);
                if (npc != null) sendSnapshot(player, npc, true);
            }
            case "run-task" -> {
                if (npc == null) npc = NpcManager.ensure(player);
                if (npc == null) break;
                JsonObject task = payload.getAsJsonObject("task");
                if (!policy.tryStartTask(player.getUUID(), player.server.getTickCount(), dedicated)) {
                    if (task != null && task.has("id")) {
                        sendResult(npc, task.get("id").getAsString(), false, "任务提交太频繁，请稍后再试", "server-rate-limited");
                    }
                    break;
                }
                npc.tasks().start(task, payload.getAsJsonObject("buildPlan"));
            }
            case "cancel-task" -> {
                if (npc != null) npc.tasks().cancel(payload.get("taskId").getAsString(), payload.get("reason").getAsString());
            }
            case "stop" -> {
                if (npc == null) npc = NpcManager.ensure(player);
                if (npc != null) npc.tasks().emergencyStop("紧急停止");
            }
            case "speak" -> sendSpeech(
                player,
                payload.get("message").getAsString(),
                payload.has("deliveryId") ? payload.get("deliveryId").getAsString() : null
            );
            case "live-fixture" -> runLiveFixture(player, npc, payload);
            case "recall" -> NpcManager.recall(player);
            case "follow" -> {
                if (npc == null) npc = NpcManager.ensure(player);
                if (npc != null) {
                    npc.tasks().followOwner();
                    WayfellowNetwork.sendSnapshot(player, npc);
                }
            }
            case "stay" -> {
                if (npc != null) {
                    npc.tasks().stay();
                    WayfellowNetwork.sendSnapshot(player, npc);
                }
            }
            default -> {
            }
        }
    }

    private static void handleSharedMessage(ServerPlayer player, String kind, JsonObject payload) {
        CompanionServerPolicy policy = CompanionServerPolicy.get();
        switch (kind) {
            case "mark-inspect" -> {
                if (!payload.has("localId")) return;
                JsonObject response = new JsonObject();
                response.addProperty("localId", payload.get("localId").getAsString());
                if (!allowMarkInspect(player)) {
                    response.addProperty("busy", true);
                } else {
                    response.add("details", io.github.wuhanhao456.wayfellow.forge.mark.MarkInspector.inspect(player, payload, policy));
                }
                send(player, "mark-inspect-result", response);
            }
            case "server-settings-get" -> sendServerSettings(player, payload, null);
            case "server-settings-set" -> {
                boolean dedicated = NpcManager.isDedicated(player);
                if (!ServerSettingsService.mayEdit(player.hasPermissions(2), isHost(player), dedicated)) {
                    java.util.Map<String, String> denied = new java.util.LinkedHashMap<>();
                    denied.put("*", dedicated ? "只有服务器管理员（OP）可以修改服务器规则" : "只有房主可以修改服务器规则");
                    sendServerSettings(player, payload, denied);
                    return;
                }
                JsonObject patch = payload.has("patch") && payload.get("patch").isJsonObject()
                    ? payload.getAsJsonObject("patch") : new JsonObject();
                if (patch.size() > 64) return;
                java.util.Map<String, String> errors = ServerSettingsService.applyAndSave(
                    patch, java.nio.file.Path.of("config").resolve(CompanionServerPolicy.FILE_NAME));
                LOGGER.info("{} changed companion server rules: {}", player.getGameProfile().getName(), patch.keySet());
                sendServerSettings(player, payload, errors);
            }
            default -> {
            }
        }
    }

    private static boolean isHost(ServerPlayer player) {
        var server = player.getServer();
        return server != null && !server.isDedicatedServer() && server.isSingleplayerOwner(player.getGameProfile());
    }

    private static void sendServerSettings(ServerPlayer player, JsonObject request, java.util.Map<String, String> errors) {
        boolean dedicated = NpcManager.isDedicated(player);
        boolean editable = ServerSettingsService.mayEdit(player.hasPermissions(2), isHost(player), dedicated);
        JsonObject response = new JsonObject();
        if (request.has("requestId")) response.add("requestId", request.get("requestId"));
        response.add("descriptor", ServerSettingsService.describe(CompanionServerPolicy.get(), editable, dedicated));
        if (errors != null && !errors.isEmpty()) {
            JsonObject errorObject = new JsonObject();
            errors.forEach(errorObject::addProperty);
            response.add("errors", errorObject);
        }
        send(player, "server-settings", response);
    }

    private static final java.util.Map<java.util.UUID, long[]> MARK_INSPECT_BUDGET = new java.util.concurrent.ConcurrentHashMap<>();

    /** At most 10 inspections per second per player, so marking cannot be used to scan the world. */
    private static boolean allowMarkInspect(ServerPlayer player) {
        long tick = player.server.getTickCount();
        long[] window = MARK_INSPECT_BUDGET.computeIfAbsent(player.getUUID(), ignored -> new long[] {tick, 0});
        if (tick - window[0] >= 20 || tick < window[0]) {
            window[0] = tick;
            window[1] = 0;
        }
        if (MARK_INSPECT_BUDGET.size() > 4096) MARK_INSPECT_BUDGET.clear();
        return ++window[1] <= 10;
    }

    private static void handleRecipeQuery(ServerPlayer player, String rawPayload) {
        JsonObject payload;
        try {
            payload = JsonParser.parseString(rawPayload).getAsJsonObject();
        } catch (RuntimeException ignored) {
            return;
        }
        if (!payload.has("localId") || !payload.has("query") || !payload.get("query").isJsonObject()) return;
        String localId = payload.get("localId").getAsString();
        java.util.UUID playerId = player.getUUID();
        ServerGamePacketListenerImpl connection = player.connection;
        int inFlight = RECIPE_QUERIES_IN_FLIGHT.merge(connection, 1, Integer::sum);
        if (inFlight > MAX_RECIPE_QUERIES_PER_PLAYER) {
            RECIPE_QUERIES_IN_FLIGHT.merge(connection, -1, Integer::sum);
            JsonObject busy = io.github.wuhanhao456.wayfellow.forge.recipe.RecipeQueryService.failure(
                "RECIPE_QUERY_BUSY", "配方查询过多，请稍后再试");
            busy.addProperty("localId", localId);
            send(player, "recipe-query-result", busy);
            return;
        }
        var server = player.getServer();
        if (server == null) return;
        io.github.wuhanhao456.wayfellow.forge.recipe.RecipeQueryService.handle(server, payload.getAsJsonObject("query"), response -> {
            RECIPE_QUERIES_IN_FLIGHT.computeIfPresent(connection, (ignored, count) -> count <= 1 ? null : count - 1);
            ServerPlayer target = server.getPlayerList().getPlayer(playerId);
            if (target == null || target.connection != connection) return;
            response.addProperty("localId", localId);
            send(target, "recipe-query-result", response);
        });
    }

    /**
     * The client reports the companion name, material mode and food reserve its
     * owner chose in the local Dashboard. The server policy clamps them, so a
     * player cannot give their companion creative materials on a survival server.
     */
    private static void applyOwnerSettings(
        ServerPlayer player,
        WayfellowNpcEntity npc,
        JsonObject payload,
        boolean dedicated,
        CompanionServerPolicy policy
    ) {
        if (!payload.has("settings") || !payload.get("settings").isJsonObject()) return;
        JsonObject settings = payload.getAsJsonObject("settings");
        String requestedName = stringOrNull(settings, "name");
        String requestedMode = stringOrNull(settings, "materialMode");
        String name = CompanionServerPolicy.sanitizeName(requestedName, npc.companionName());
        String mode = requestedMode == null
            ? npc.settings().npcMaterialMode
            : policy.effectiveMaterialMode(requestedMode, player.hasPermissions(2), dedicated);
        npc.applyOwnerSettings(name, mode);
        io.github.wuhanhao456.wayfellow.forge.model.CompanionModelSync.applyRequested(player, npc, settings.get("model"), dedicated, policy);
        if (isHost(player) && settings.has("behavior") && settings.get("behavior").isJsonObject()) {
            npc.applyOwnerBehavior(settings.getAsJsonObject("behavior"));
        }
        if (settings.has("foodReserveCount") && settings.get("foodReserveCount").isJsonPrimitive()
            && settings.getAsJsonPrimitive("foodReserveCount").isNumber()) {
            double count = settings.get("foodReserveCount").getAsDouble();
            if (Double.isFinite(count) && count == Math.rint(count) && count >= 0 && count <= 64
                && (int) count != npc.settings().npcFoodReserveCount) {
                npc.tasks().setFoodReserveCount((int) count);
            }
        }
        boolean wantedCreative = requestedMode != null
            && java.util.List.of("creative", "owner").contains(requestedMode.trim().toLowerCase(java.util.Locale.ROOT));
        if (wantedCreative && !mode.equals(requestedMode.trim().toLowerCase(java.util.Locale.ROOT))) {
            sendSpeech(player, "服务器不允许同伴使用创造模式材料，已按生存模式运行。");
        }
    }

    private static String stringOrNull(JsonObject object, String key) {
        if (!object.has(key) || !object.get(key).isJsonPrimitive()) return null;
        return object.get(key).getAsString();
    }

    private static void runLiveFixture(ServerPlayer player, WayfellowNpcEntity npc, JsonObject request) {
        if (!CompanionServerPolicy.get().mayRunLiveFixture(player.hasPermissions(2), NpcManager.isDedicated(player))) {
            sendSpeech(player, "服务器上只有管理员可以运行实机测试动作");
            return;
        }
        String suite = request.has("suite") ? request.get("suite").getAsString() : "unknown";
        String mode = request.has("mode") ? request.get("mode").getAsString() : "unknown";
        boolean hasCheats = player.hasPermissions(2);
        LOGGER.info("Received live fixture {}:{} (cheats={})", suite, mode, hasCheats);
        if (!hasCheats && LiveFixturePolicy.requiresCheats(request)) {
            if (npc != null) {
                npc.setStatus("live-fixture:denied cheats-required suite=" + suite + " mode=" + mode);
                npc.recordLiveFixtureAck(suite, mode);
                sendSnapshot(player, npc);
            }
            sendSpeech(player, "实机测试动作需要当前世界开启作弊权限");
            return;
        }
        try {
            boolean showOutput = suite.equals("dragon")
                && (mode.equals("inspect-book-needs") || mode.equals("inspect-book-tame"));
            var source = player.createCommandSourceStack();
            if (!showOutput) source = source.withSuppressedOutput();
            var commands = LiveFixturePolicy.commands(request);
            if (hasCheats) {
                for (String command : commands) {
                    player.getServer().getCommands().performPrefixedCommand(source, command);
                }
            }
            applyLiveFixtureState(player, npc, suite, mode);
            WayfellowNpcEntity current = npc == null ? NpcManager.find(player) : npc;
            if (current != null) {
                current.recordLiveFixtureAck(suite, mode);
                sendSnapshot(player, current);
            }
        } catch (RuntimeException error) {
            LOGGER.warn("Live fixture {}:{} failed", suite, mode, error);
            WayfellowNpcEntity current = npc == null ? NpcManager.find(player) : npc;
            if (current != null) {
                String diagnostic = switch (suite) {
                    case "dragon" -> DragonLiveFixture.failureCode(error);
                    case "dragon-care" -> DragonCareLiveFixture.failureCode(error);
                    case "bed-sleep" -> BedSleepLiveFixture.failureCode(error);
                    case "no-cheat-expedition" -> NoCheatExpeditionLiveFixture.failureCode(error);
                    case "food-survival" -> FoodSurvivalLiveFixture.failureCode(error);
                    case "deep-mining" -> DeepMiningLiveFixture.failureCode(error);
                    case "player-state", "eating-action", "fishing-action", "farm-action", "guard-resume" ->
                        PlayerLifeLiveFixture.failureCode(error);
                    default -> "";
                };
                current.setStatus("live-fixture:failed suite=" + suite + " mode=" + mode
                    + (diagnostic.isBlank() ? "" : " code=" + diagnostic));
                current.recordLiveFixtureAck(suite, mode);
                sendSnapshot(player, current);
            }
            sendSpeech(player, "实机测试动作被拒绝或执行失败");
        }
    }

    private static void applyLiveFixtureState(
        ServerPlayer player,
        WayfellowNpcEntity npc,
        String suite,
        String mode
    ) {
        if (suite.equals("follow") && npc != null) {
            FollowResilienceLiveFixture.apply(player, npc, mode);
            return;
        }
        if (suite.equals("damage") && npc != null) {
            FollowResilienceLiveFixture.apply(
                player,
                npc,
                mode.equals("cleanup") ? "damage-cleanup" : mode
            );
            return;
        }
        if (suite.equals("ranch")) {
            RanchLiveFixture.apply(player, npc, mode);
            return;
        }
        if (suite.equals("food-delivery")) {
            FoodDeliveryLiveFixture.apply(player, npc, mode);
            return;
        }
        if (suite.equals("food-survival")) {
            FoodSurvivalLiveFixture.apply(player, npc, mode);
            return;
        }
        if (suite.equals("storage")) {
            StorageLiveFixture.apply(player, npc, mode);
            return;
        }
        if (suite.equals("no-cheat-expedition")) {
            NoCheatExpeditionLiveFixture.apply(player, npc, mode);
            return;
        }
        if (suite.equals("build-palette") || suite.equals("natural-tree")
            || suite.equals("build-material-chain")) {
            BuildGatherLiveFixture.apply(player, npc, suite, mode);
            return;
        }
        if (suite.equals("build-resume")) {
            BuildResumeLiveFixture.apply(player, npc, mode);
            return;
        }
        if (suite.equals("player-state") || suite.equals("eating-action") || suite.equals("fishing-action")
            || suite.equals("farm-action") || suite.equals("guard-resume")) {
            PlayerLifeLiveFixture.apply(player, npc, suite, mode);
            return;
        }
        if (suite.equals("craft-chain")) {
            CraftChainLiveFixture.apply(player, npc, mode);
            return;
        }
        if (suite.equals("resource-priority")) {
            ResourcePriorityLiveFixture.apply(player, npc, mode);
            return;
        }
        if (suite.equals("bed-sleep")) {
            BedSleepLiveFixture.apply(player, npc, mode);
            return;
        }
        if (suite.equals("deep-mining")) {
            DeepMiningLiveFixture.apply(player, npc, mode);
            return;
        }
        if (suite.equals("save-and-quit")) {
            JsonObject payload = new JsonObject();
            payload.addProperty("leaseMillis", BACKGROUND_PAUSE_LEASE_MILLIS);
            send(player, "background-pause-arm", payload);
            if (npc != null) {
                npc.setNextLiveFixtureAckStatus("save-and-quit:armed leaseMs=" + BACKGROUND_PAUSE_LEASE_MILLIS);
            }
            return;
        }
        if (suite.equals("view-npc") && mode.equals("npc")) {
            PlayerRecoveryLiveFixture.moveNearNpc(player, npc);
            return;
        }
        if (suite.equals("food-reserve-audit")) {
            FoodReserveAuditLiveFixture.apply(npc, mode);
            return;
        }
        if (suite.equals("npc-recovery")) {
            NpcRecoveryLiveFixture.apply(player, npc, mode);
            return;
        }
        if (suite.equals("dragon-care")) {
            DragonCareLiveFixture.apply(player, npc, mode);
            return;
        }
        if (!suite.equals("dragon") || npc == null) return;
        DragonLiveFixture.apply(player, npc, mode);
    }

    private static void mountFixtureDragonTogether(
        ServerPlayer player,
        WayfellowNpcEntity npc,
        String fixtureTag
    ) {
        Entity dragon = player.serverLevel().getEntities(
            npc,
            npc.getBoundingBox().inflate(256.0D),
            entity -> entity.isAlive() && entity.getTags().contains(fixtureTag)
        ).stream().min(java.util.Comparator.comparingDouble(npc::distanceToSqr)).orElse(null);
        if (dragon == null) throw new IllegalStateException("Fixture dragon is unavailable");
        DragonAdapter adapter = DragonAdapters.forEntity(dragon);
        DragonSharedRide.MountResult result = DragonSharedRide.mountTogether(player, npc, dragon, adapter);
        if (!result.successful()) throw new IllegalStateException("Fixture shared ride failed: " + result);
        npc.setStatus("正在与主人同骑（主人主驾）");
    }

    private static void armFixtureCombatTarget(ServerPlayer player) {
        LivingEntity target = player.serverLevel().getEntitiesOfClass(
            LivingEntity.class,
            player.getBoundingBox().inflate(64.0D),
            entity -> entity.isAlive() && entity.getTags().contains("WayfellowDragonCombatTarget")
        ).stream().min(java.util.Comparator.comparingDouble(player::distanceToSqr)).orElse(null);
        if (target == null) throw new IllegalStateException("Fixture combat target is unavailable");
        player.setLastHurtMob(target);
        target.setLastHurtByMob(player);
    }

    private static void spawnFixtureDragon(
        ServerPlayer player,
        WayfellowNpcEntity npc,
        String entityId,
        String fixtureTag,
        boolean maximizeHappiness
    ) {
        ResourceLocation id = ResourceLocation.tryParse(entityId);
        EntityType<?> type = id == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
        if (type == null) throw new IllegalArgumentException("Fixture dragon type is unavailable");
        Entity dragon = type.create(player.serverLevel());
        if (dragon == null) throw new IllegalStateException("Fixture dragon could not be created");
        dragon.moveTo(npc.getX() + 4.0D, npc.getY(), npc.getZ(), npc.getYRot(), 0.0F);
        dragon.addTag(fixtureTag);
        if (dragon instanceof Mob mob) {
            mob.finalizeSpawn(
                player.serverLevel(),
                player.serverLevel().getCurrentDifficultyAt(dragon.blockPosition()),
                MobSpawnType.COMMAND,
                null
            );
            mob.setPersistenceRequired();
        }
        if (!player.serverLevel().addFreshEntity(dragon)) {
            throw new IllegalStateException("Fixture dragon was rejected by the world");
        }
        if (dragon instanceof AgeableMob ageable) ageable.setAge(0);
        if (dragon instanceof TamableAnimal tameable) {
            // Calling a modded tame hook can run optional roost/event logic
            // before the synthetic fixture has finished initialization. The
            // actual persisted ownership source is the vanilla owner UUID;
            // set it directly, then configure each mod's additional flags.
            tameable.setOwnerUUID(player.getUUID());
            tameable.setOrderedToSit(false);
        }
        ReflectiveDragonAdapter.invokeVoid(dragon, "setOwnerUUID", player.getUUID());
        ReflectiveDragonAdapter.invokeVoid(dragon, "setTame", true);
        ReflectiveDragonAdapter.invokeVoid(dragon, "setTamed", true);
        if ("bookofdragons".equals(id.getNamespace())) {
            // Book of Dragons overrides TamableAnimal#isTame: an owner UUID is
            // not enough until its own ritual flag is complete. Give the
            // strictly local fixture a fully bonded state so ownership,
            // mounting, follow and combat checks exercise the real adapter.
            ReflectiveDragonAdapter.invokeVoid(dragon, "setTamingRitualCompleted", true);
            ReflectiveDragonAdapter.invokeVoid(dragon, "setAwaitingTamingRitual", false);
            ReflectiveDragonAdapter.invokeVoid(dragon, "setTamingRitualTimer", 0);
            ReflectiveDragonAdapter.invokeVoid(dragon, "setAffection", player.getUUID(), 1000);
            ReflectiveDragonAdapter.invokeVoid(dragon, "setGrowthStage", 2);
            ReflectiveDragonAdapter.invokeVoid(dragon, "setGrowthProgress", 0);
            ReflectiveDragonAdapter.invokeVoid(dragon, "setCommand", 2);
            Object inventory = ReflectiveDragonAdapter.invoke(dragon, "getInventory");
            if (inventory instanceof Container container && container.getContainerSize() > 0) {
                container.setItem(0, new ItemStack(Items.SADDLE));
                ReflectiveDragonAdapter.invokeVoid(dragon, "updateEquipment");
            }
            ReflectiveDragonAdapter.invokeVoid(dragon, "setSaddled", true);
            ReflectiveDragonAdapter.invokeVoid(dragon, "setSeatLocked", false);
        }
        if (maximizeHappiness) ReflectiveDragonAdapter.invokeVoid(dragon, "setHappiness", 100);
        if (dragon instanceof LivingEntity living) living.setHealth(living.getMaxHealth());
        DragonAdapter adapter = DragonAdapters.forEntity(dragon);
        if (adapter == null || !adapter.isOwnedBy(dragon, player)) {
            if (dragon instanceof TamableAnimal tameable) {
                Object ritual = ReflectiveDragonAdapter.invoke(dragon, "isTamingRitualCompleted");
                npc.setStatus("龙夹具所有权校验失败：ownerMatch="
                    + player.getUUID().equals(tameable.getOwnerUUID())
                    + "，tame=" + tameable.isTame()
                    + "，ritual=" + ritual);
            }
            dragon.discard();
            throw new IllegalStateException("Fixture dragon ownership initialization failed");
        }
        adapter.prepareSharedRide(dragon, player);
        npc.rememberDragon(dragon);
    }

    private static void handleServerMessage(ServerMessage message, IPayloadContext context) {
        if (FMLEnvironment.dist == Dist.CLIENT) ForgeNpcActor.accept(message.kind, message.payload);
    }

    private static StreamCodec<RegistryFriendlyByteBuf, String> boundedUtf(int maxLength) {
        return StreamCodec.of((buffer, value) -> buffer.writeUtf(value, maxLength), buffer -> buffer.readUtf(maxLength));
    }

    private record ClientMessage(String kind, String payload) implements CustomPacketPayload {
        static final Type<ClientMessage> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(WayfellowMod.MOD_ID, "npc_client")
        );
        static final StreamCodec<RegistryFriendlyByteBuf, ClientMessage> CODEC = StreamCodec.composite(
            boundedUtf(40), ClientMessage::kind,
            boundedUtf(MAX_PAYLOAD), ClientMessage::payload,
            ClientMessage::new
        );

        @Override
        public Type<ClientMessage> type() {
            return TYPE;
        }
    }

    private record ServerMessage(String kind, String payload) implements CustomPacketPayload {
        static final Type<ServerMessage> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(WayfellowMod.MOD_ID, "npc_server")
        );
        static final StreamCodec<RegistryFriendlyByteBuf, ServerMessage> CODEC = StreamCodec.composite(
            boundedUtf(40), ServerMessage::kind,
            boundedUtf(MAX_PAYLOAD), ServerMessage::payload,
            ServerMessage::new
        );

        @Override
        public Type<ServerMessage> type() {
            return TYPE;
        }
    }
}
