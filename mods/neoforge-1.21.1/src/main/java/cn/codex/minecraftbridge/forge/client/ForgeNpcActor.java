package cn.codex.minecraftbridge.forge.client;

import cn.codex.minecraftbridge.client.BridgeConfig;
import cn.codex.minecraftbridge.client.ClientBridgeEvents;
import cn.codex.minecraftbridge.client.CompanionActor;
import cn.codex.minecraftbridge.client.BridgeTaskDetails;
import cn.codex.minecraftbridge.forge.CodexNetwork;
import cn.codex.minecraftbridge.forge.CodexNpcEntity;
import cn.codex.minecraftbridge.network.SnapshotWire;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.network.chat.Component;

public final class ForgeNpcActor implements CompanionActor {
    private static ForgeNpcActor active;

    private final ProgressSink progressSink;
    private final ResultSink resultSink;
    private final BridgeConfig config;
    private final SnapshotWire.Subscriber snapshots = new SnapshotWire.Subscriber();
    private int ticks;
    private String sentSettings = "";

    public ForgeNpcActor(ProgressSink progressSink, ResultSink resultSink, BridgeConfig config) {
        this.progressSink = progressSink;
        this.resultSink = resultSink;
        this.config = config;
        active = this;
    }

    /** The bridge config the running actor reads, or null before the first world. */
    public static BridgeConfig activeConfig() {
        ForgeNpcActor actor = active;
        return actor == null ? null : actor.config;
    }

    @Override
    public void onLogin() {
        snapshots.reset();
        sentSettings = "";
        ticks = 0;
    }

    @Override
    public void onLogout() {
        snapshots.reset();
        ClientRecipeQueries.clear();
    }

    @Override
    public boolean ready(Minecraft minecraft) {
        return snapshots.current() != null;
    }

    @Override
    public void tick(Minecraft minecraft) {
        ticks++;
        if (ticks == 1 || snapshots.current() == null) {
            if (ticks % 20 == 1) sendEnsure();
        } else if (ticks % 100 == 0 && !ownerSettings().toString().equals(sentSettings)) {
            sendEnsure();
        } else if (snapshots.isStale(ticks)) {
            requestSnapshot();
        }
    }

    /**
     * Tells the server which name, material mode and food reserve this player
     * picked in the local Dashboard. A dedicated server keeps them per player
     * and may clamp them; a single-player world simply applies them.
     */
    private void sendEnsure() {
        JsonObject settings = ownerSettings();
        JsonObject payload = SnapshotWire.request();
        payload.add("settings", settings);
        sentSettings = settings.toString();
        CodexNetwork.sendToServer("ensure", payload);
    }

    private JsonObject ownerSettings() {
        JsonObject settings = new JsonObject();
        settings.addProperty("name", config.name);
        settings.addProperty("materialMode", config.npcMaterialMode);
        settings.addProperty("foodReserveCount", config.npcFoodReserveCount);
        JsonObject model = cn.codex.minecraftbridge.forge.client.model.ClientModelLibrary.ownerSetting(config.npcModel);
        if (model != null) settings.add("model", model);
        // Behaviour options from the settings screen. The server only honours them for the host of a
        // single-player or LAN world; dedicated servers keep their own configuration.
        JsonObject behavior = new JsonObject();
        behavior.addProperty("allowPvp", config.allowPvp);
        behavior.addProperty("allowBreakingContainers", config.allowBreakingContainers);
        com.google.gson.JsonArray hostile = new com.google.gson.JsonArray();
        config.hostileEntityAllowlist.stream().limit(64).forEach(hostile::add);
        behavior.add("hostileEntityAllowlist", hostile);
        behavior.addProperty("observeRadius", config.observeRadius);
        behavior.addProperty("snapshotIntervalTicks", config.snapshotIntervalTicks);
        behavior.addProperty("npcRecallDistance", config.npcRecallDistance);
        behavior.addProperty("npcRecoveryTicks", config.npcRecoveryTicks);
        settings.add("behavior", behavior);
        return settings;
    }

    private void requestSnapshot() {
        if (snapshots.tryRequest(ticks)) CodexNetwork.sendToServer(SnapshotWire.FULL, SnapshotWire.request());
    }

    @Override
    public JsonObject snapshot(Minecraft minecraft) {
        JsonObject latestSnapshot = snapshots.current();
        if (latestSnapshot == null) throw new IllegalStateException("Codex NPC snapshot is not ready");
        JsonObject snapshot = latestSnapshot.deepCopy();
        snapshot.addProperty("clientUiState", clientUiState(minecraft));
        var marks = cn.codex.minecraftbridge.forge.client.mark.ClientMarks.snapshotJson(minecraft);
        if (!marks.isEmpty()) snapshot.add("markedTargets", marks);
        return snapshot;
    }

    private String clientUiState(Minecraft minecraft) {
        if (minecraft.player != null && minecraft.player.isDeadOrDying()) return "death";
        if (minecraft.screen == null) return "gameplay";
        if (minecraft.screen instanceof ChatScreen) return "chat";
        if (minecraft.screen instanceof PauseScreen) return "pause";
        if (minecraft.screen instanceof DeathScreen) return "death";
        return "other";
    }

    @Override
    public void decorateDescriptor(JsonObject companion) {
        companion.addProperty("embodiment", "in-world-npc");
        companion.addProperty("ownerName", config.ownerName);
        JsonObject latestSnapshot = snapshots.current();
        if (latestSnapshot != null && latestSnapshot.has("npcEntityUuid")) {
            companion.addProperty("entityUuid", latestSnapshot.get("npcEntityUuid").getAsString());
        }
    }

    @Override
    public void start(JsonObject task, JsonObject buildPlan) {
        JsonObject payload = new JsonObject();
        payload.add("task", task);
        if (buildPlan != null) payload.add("buildPlan", buildPlan);
        CodexNetwork.sendToServer("run-task", payload);
    }

    @Override
    public void cancel(String taskId, String reason) {
        JsonObject payload = new JsonObject();
        payload.addProperty("taskId", taskId);
        payload.addProperty("reason", reason);
        CodexNetwork.sendToServer("cancel-task", payload);
    }

    @Override
    public void emergencyStop() {
        CodexNetwork.sendToServer("stop", new JsonObject());
    }

    @Override
    public void connectionLost() {
        // The in-world NPC remains autonomous while the local control bridge reconnects.
    }

    @Override
    public void speak(Minecraft minecraft, String message, String deliveryId) {
        JsonObject payload = new JsonObject();
        payload.addProperty("message", message);
        if (deliveryId != null && !deliveryId.isBlank()) payload.addProperty("deliveryId", deliveryId);
        CodexNetwork.sendToServer("speak", payload);
    }

    @Override
    public void control(String action) {
        CodexNetwork.sendToServer(action, new JsonObject());
    }

    @Override
    public void runLiveFixture(JsonObject request) {
        CodexNetwork.sendToServer("live-fixture", request.deepCopy());
    }

    @Override
    public void queryRecipes(JsonObject query, java.util.function.Consumer<JsonObject> reply) {
        ClientRecipeQueries.handle(query, reply);
    }

    @Override
    public void handleCommand(String type, JsonObject command) {
        if (type.equals("settings-response")) {
            cn.codex.minecraftbridge.forge.client.settings.SettingsSources.acceptControlResponse(command);
        }
    }

    public static void accept(String type, String rawPayload) {
        JsonObject payload;
        try {
            payload = JsonParser.parseString(rawPayload).getAsJsonObject();
        } catch (RuntimeException ignored) {
            return;
        }
        if (type.equals("book-dragon-input-reset")) {
            BookDragonClientControl.reset(payload);
            return;
        }
        if (type.equals("recipe-query-result")) {
            ClientRecipeQueries.accept(payload);
            return;
        }
        if (type.equals("mark-inspect-result")) {
            cn.codex.minecraftbridge.forge.client.mark.ClientMarks.acceptInspectResult(payload);
            return;
        }
        if (type.equals("server-settings")) {
            cn.codex.minecraftbridge.forge.client.settings.SettingsSources.acceptServerResponse(payload);
            return;
        }
        if (type.equals("background-pause-arm")) {
            long leaseMillis = payload.has("leaseMillis") ? payload.get("leaseMillis").getAsLong() : 0L;
            ClientBridgeEvents.armBackgroundPauseLease(leaseMillis);
            return;
        }
        ForgeNpcActor actor = active;
        if (actor == null) return;
        switch (type) {
            case SnapshotWire.FULL -> actor.snapshots.acceptFull(payload, actor.ticks);
            case SnapshotWire.DELTA -> {
                if (!actor.snapshots.acceptDelta(payload, actor.ticks)) actor.requestSnapshot();
            }
            case "task-progress" -> actor.progressSink.send(
                payload.get("taskId").getAsString(),
                payload.get("progress").getAsDouble(),
                payload.get("message").getAsString(),
                payload.has("phase") ? payload.get("phase").getAsString() : "active",
                BridgeTaskDetails.from(payload)
            );
            case "task-result" -> actor.resultSink.send(
                payload.get("taskId").getAsString(),
                payload.get("ok").getAsBoolean(),
                payload.get("message").getAsString(),
                payload.has("code") ? payload.get("code").getAsString() : null,
                BridgeTaskDetails.from(payload)
            );
            case "speech" -> {
                Minecraft minecraft = Minecraft.getInstance();
                minecraft.gui.getChat().addMessage(Component.literal(
                    "<" + payload.get("name").getAsString() + "> " + payload.get("message").getAsString()
                ));
                if (minecraft.level != null && minecraft.player != null) {
                    minecraft.level.getEntitiesOfClass(
                        CodexNpcEntity.class,
                        minecraft.player.getBoundingBox().inflate(128)
                    ).forEach(CodexNpcEntity::triggerSpeechAnimation);
                }
                if (payload.has("deliveryId")) {
                    ClientBridgeEvents.acknowledgeChatDelivery(payload.get("deliveryId").getAsString());
                }
            }
            default -> {
            }
        }
    }
}
