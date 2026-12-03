package io.github.wuhanhao456.wayfellow.forge.client;

import io.github.wuhanhao456.wayfellow.client.BridgeConfig;
import io.github.wuhanhao456.wayfellow.client.ClientBridgeEvents;
import io.github.wuhanhao456.wayfellow.client.CompanionActor;
import io.github.wuhanhao456.wayfellow.client.BridgeTaskDetails;
import io.github.wuhanhao456.wayfellow.forge.WayfellowNetwork;
import io.github.wuhanhao456.wayfellow.forge.WayfellowNpcEntity;
import io.github.wuhanhao456.wayfellow.network.SnapshotWire;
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

    public ForgeNpcActor(ProgressSink progressSink, ResultSink resultSink, BridgeConfig config) {
        this.progressSink = progressSink;
        this.resultSink = resultSink;
        this.config = config;
        active = this;
    }

    @Override
    public void onLogin() {
        snapshots.reset();
        ticks = 0;
    }

    @Override
    public void onLogout() {
        snapshots.reset();
    }

    @Override
    public boolean ready(Minecraft minecraft) {
        return snapshots.current() != null;
    }

    @Override
    public void tick(Minecraft minecraft) {
        ticks++;
        if (ticks == 1 || snapshots.current() == null) {
            if (ticks % 20 == 1) WayfellowNetwork.sendToServer("ensure", SnapshotWire.request());
        } else if (snapshots.isStale(ticks)) {
            requestSnapshot();
        }
    }

    private void requestSnapshot() {
        if (snapshots.tryRequest(ticks)) WayfellowNetwork.sendToServer(SnapshotWire.FULL, SnapshotWire.request());
    }

    @Override
    public JsonObject snapshot(Minecraft minecraft) {
        JsonObject latestSnapshot = snapshots.current();
        if (latestSnapshot == null) throw new IllegalStateException("companion NPC snapshot is not ready");
        JsonObject snapshot = latestSnapshot.deepCopy();
        snapshot.addProperty("clientUiState", clientUiState(minecraft));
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
        WayfellowNetwork.sendToServer("run-task", payload);
    }

    @Override
    public void cancel(String taskId, String reason) {
        JsonObject payload = new JsonObject();
        payload.addProperty("taskId", taskId);
        payload.addProperty("reason", reason);
        WayfellowNetwork.sendToServer("cancel-task", payload);
    }

    @Override
    public void emergencyStop() {
        WayfellowNetwork.sendToServer("stop", new JsonObject());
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
        WayfellowNetwork.sendToServer("speak", payload);
    }

    @Override
    public void control(String action) {
        WayfellowNetwork.sendToServer(action, new JsonObject());
    }

    @Override
    public void runLiveFixture(JsonObject request) {
        WayfellowNetwork.sendToServer("live-fixture", request.deepCopy());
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
                        WayfellowNpcEntity.class,
                        minecraft.player.getBoundingBox().inflate(128)
                    ).forEach(WayfellowNpcEntity::triggerSpeechAnimation);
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
