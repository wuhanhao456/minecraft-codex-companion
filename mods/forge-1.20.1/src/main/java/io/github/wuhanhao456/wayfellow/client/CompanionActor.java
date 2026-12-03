package io.github.wuhanhao456.wayfellow.client;

import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;

import java.util.function.Consumer;

public interface CompanionActor {
    @FunctionalInterface
    interface ProgressSink {
        void send(
            String taskId,
            double progress,
            String message,
            String phase,
            BridgeTaskDetails details
        );
    }

    @FunctionalInterface
    interface ResultSink {
        void send(String taskId, boolean ok, String message, String code, BridgeTaskDetails details);
    }

    default void onLogin() {
    }

    default void onLogout() {
    }

    default boolean ready(Minecraft minecraft) {
        return minecraft.player != null && minecraft.level != null;
    }

    void tick(Minecraft minecraft);

    /** Called each connected tick. Actors with server snapshots may publish fresh data between poll intervals. */
    default boolean shouldPublishSnapshot(Minecraft minecraft, boolean intervalElapsed) {
        return intervalElapsed;
    }

    JsonObject snapshot(Minecraft minecraft);

    default void decorateDescriptor(JsonObject companion) {
        companion.addProperty("embodiment", "remote-player");
    }

    void start(JsonObject task, JsonObject buildPlan);

    void cancel(String taskId, String reason);

    void emergencyStop();

    void connectionLost();

    void speak(Minecraft minecraft, String message, String deliveryId);

    /**
     * True when {@link #speak} has already placed the reply in the local chat
     * HUD before returning. Server-backed actors override this only after the
     * server confirms delivery through their normal acknowledgement path.
     */
    default boolean synchronousChatDelivery() {
        return false;
    }

    default void control(String action) {
    }

    default void runLiveFixture(JsonObject request) {
    }

    /**
     * Control-program commands this bridge core does not handle itself (for
     * example answers for the in-game settings screen). Runs on the client thread.
     */
    default void handleCommand(String type, JsonObject command) {
    }

    /**
     * Answers a read-only recipe / item-source query from the control plane.
     * The reply is either {@code {"ok":true,"result":{...}}} or
     * {@code {"ok":false,"code":"...","message":"..."}} and must be delivered
     * exactly once, on any thread.
     */
    default void queryRecipes(JsonObject query, Consumer<JsonObject> reply) {
        JsonObject failure = new JsonObject();
        failure.addProperty("ok", false);
        failure.addProperty("code", "RECIPE_QUERY_UNSUPPORTED");
        failure.addProperty("message", "当前加载器的桥接不支持配方查询，请使用 NeoForge 1.21.1 版本");
        reply.accept(failure);
    }
}
