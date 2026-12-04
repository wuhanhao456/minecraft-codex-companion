package io.github.wuhanhao456.wayfellow.client;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;

public final class BridgeClient {
    private static final Gson GSON = new Gson();
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int MAX_TERMINAL_OUTBOX = 64;
    private static final int MAX_CHAT_OUTBOX = 64;
    private static final List<String> CAPABILITIES = List.of(
        "chat", "observe", "move", "follow", "combat", "gather", "craft", "smelt",
        "farm", "storage", "fish", "sleep", "build", "commands"
    );

    private final BridgeConfig config;
    private final CompanionActor actor;
    private final BoundedMessageOutbox<JsonObject> terminalOutbox = new BoundedMessageOutbox<>(MAX_TERMINAL_OUTBOX);
    private final BoundedMessageOutbox<JsonObject> chatOutbox = new BoundedMessageOutbox<>(MAX_CHAT_OUTBOX);
    private final BoundedMessageOutbox<JsonObject> gameEventOutbox = new BoundedMessageOutbox<>(32);
    private volatile BridgeChannel socket;
    private volatile BridgeChannel announcedSocket;
    private volatile long connectingGeneration = -1;
    private volatile boolean sessionActive;
    private volatile long configurationGeneration;
    private volatile long connectionAttempts;
    private volatile String lastConnectionFailureCategory = "none";
    /** Optional features the control program announced for this connection (settings, marks). */
    private volatile java.util.Set<String> controlFeatures = java.util.Set.of();
    private long ticks;
    private volatile long reconnectAfterTick;
    private long lastHeartbeatTick;

    public BridgeClient(BridgeConfig config, ActorFactory actorFactory) {
        this.config = config;
        this.actor = actorFactory.create(this::sendTaskProgress, this::sendTaskResult, config);
    }

    public BridgeConfig config() {
        return config;
    }

    void applyConfig(BridgeConfig updated) {
        if (updated == null || !updated.isReady() || config.sameValues(updated)) return;
        boolean reconnect = config.connectionSettingsDiffer(updated);
        config.applyFrom(updated);
        if (!reconnect) return;

        configurationGeneration++;
        connectingGeneration = -1;
        reconnectAfterTick = ticks;
        BridgeChannel current = socket;
        socket = null;
        announcedSocket = null;
        if (current != null) {
            actor.connectionLost();
            current.sendClose(1000, "bridge configuration changed");
        }
    }

    public void onLogin() {
        // A world session is a separate bridge lifetime.  In particular, an
        // asynchronous connection attempt from the previous world must not be
        // allowed to keep connectingGeneration occupied or install its socket
        // after the player has re-entered a world.
        configurationGeneration++;
        connectingGeneration = -1;
        sessionActive = true;
        reconnectAfterTick = ticks;
        actor.onLogin();
    }

    public void onLogout() {
        sessionActive = false;
        gameEventOutbox.drain();
        configurationGeneration++;
        connectingGeneration = -1;
        reconnectAfterTick = ticks;
        actor.onLogout();
        BridgeChannel current = socket;
        socket = null;
        announcedSocket = null;
        if (current != null) current.sendClose(1000, "logout");
    }

    public void tick() {
        ticks++;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) return;
        actor.tick(minecraft);
        if (!actor.ready(minecraft)) return;
        if (sessionActive && !isConnected() && connectingGeneration < 0
            && config.autoReconnect && config.isReady() && ticks >= reconnectAfterTick) connect();
        BridgeChannel current = socket;
        if (current == null || announcedSocket != current || !current.isOpen()) return;
        if (actor.shouldPublishSnapshot(minecraft, ticks % config.snapshotIntervalTicks == 0)) sendSnapshot(minecraft);
        if (ticks - lastHeartbeatTick >= 100) {
            JsonObject heartbeat = envelope("heartbeat");
            heartbeat.addProperty("at", Instant.now().toString());
            send(heartbeat);
            lastHeartbeatTick = ticks;
        }
    }

    public void onIncomingChat(String sender, String message) {
        if (sender == null || sender.isBlank() || message == null || message.isBlank()) return;
        String cleaned = message;
        String prefix = "<" + sender + "> ";
        if (cleaned.startsWith(prefix)) cleaned = cleaned.substring(prefix.length());
        if (cleaned.isBlank()) return;
        JsonObject chat = envelope("chat");
        chat.addProperty("messageId", UUID.randomUUID().toString());
        chat.addProperty("sender", sender);
        chat.addProperty("message", cleaned);
        chat.addProperty("at", Instant.now().toString());
        sendChat(chat);
    }

    public void onGameEvent(String kind, String player, String text, String translationKey) {
        if (!sessionActive || player == null || player.isBlank() || text == null || text.isBlank()) return;
        if (!List.of("death", "advancement", "respawn").contains(kind)) return;
        JsonObject event = envelope("game-event");
        event.addProperty("messageId", UUID.randomUUID().toString());
        event.addProperty("kind", kind);
        event.addProperty("playerName", player);
        event.addProperty("message", text.substring(0, Math.min(512, text.length())));
        if (translationKey != null) event.addProperty("translationKey", translationKey);
        event.addProperty("at", Instant.now().toString());
        sendGameEvent(event, configurationGeneration);
    }

    private void sendGameEvent(JsonObject event, long generation) {
        if (!sessionActive || generation != configurationGeneration) return;
        if (Duration.between(Instant.parse(event.get("at").getAsString()), Instant.now()).toSeconds() > 60) return;
        String id = event.get("messageId").getAsString();
        BridgeChannel current = socket;
        if (current == null || announcedSocket != current || !current.isOpen()) {
            gameEventOutbox.put(id, event.deepCopy());
            return;
        }
        current.sendText(GSON.toJson(event)).whenComplete((ignored, error) -> {
            if (error == null || !sessionActive || generation != configurationGeneration) return;
            gameEventOutbox.put(id, event.deepCopy());
            scheduleReconnect(current);
        });
    }

    private void connect() {
        long generation = configurationGeneration;
        connectingGeneration = generation;
        connectionAttempts++;
        connectWithBlockingLoopback(generation, config.serverUrl);
    }

    private void connectWithBlockingLoopback(long generation, String serverUrl) {
        try {
            LoopbackWebSocketClient.connect(
                URI.create(serverUrl),
                Duration.ofSeconds(5),
                new BlockingListener(generation)
            ).whenComplete((connected, error) -> {
                if (connectingGeneration == generation) connectingGeneration = -1;
                if (generation != configurationGeneration) {
                    if (connected != null) connected.sendClose(1000, "stale bridge configuration");
                    return;
                }
                if (error != null) {
                    lastConnectionFailureCategory = connectionFailureCategory(error);
                    scheduleReconnect(null);
                }
            });
        } catch (RuntimeException error) {
            if (connectingGeneration == generation) connectingGeneration = -1;
            if (generation != configurationGeneration) return;
            lastConnectionFailureCategory = connectionFailureCategory(error);
            scheduleReconnect(null);
        }
    }

    private void sendHello(BridgeChannel connection) {
        if (socket != connection || !connection.isOpen()) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return;
        JsonObject hello = new JsonObject();
        hello.addProperty("type", "hello");
        hello.addProperty("protocolVersion", 1);
        hello.addProperty("token", config.token);
        // settings: in-game settings screen; marks: marked targets; files: blueprint / model folders;
        // packed-builds: build plans arrive with compressed blocks (see PackedBuildPlan).
        JsonArray features = new JsonArray();
        features.add("settings");
        features.add("marks");
        features.add("files");
        features.add("packed-builds");
        hello.add("features", features);
        JsonObject companion = new JsonObject();
        companion.addProperty("id", config.companionId);
        companion.addProperty("name", config.name);
        companion.addProperty("backend", config.backend());
        companion.addProperty("gameVersion", config.gameVersion());
        companion.addProperty("loader", config.loader());
        companion.addProperty("bridgeVersion", bridgeVersion());
        JsonArray capabilities = new JsonArray();
        CAPABILITIES.forEach(capabilities::add);
        // Modded machine tasks (AE2, Mekanism, Create, IE) report clearly when the mod is missing.
        capabilities.add("machines");
        // Equipment inspection always works; equip-curio/unequip-curio report when Curios is missing.
        capabilities.add("equipment");
        // Magic and Sophisticated mods must be installed on both sides, so the client's classpath tells.
        if (classPresent("io.redspace.ironsspellbooks.api.spells.AbstractSpell")
            || classPresent("com.hollingsworth.arsnouveau.api.spell.Spell")) capabilities.add("magic");
        if (classPresent("net.p3pp3rf1y.sophisticatedbackpacks.backpack.BackpackItem")) capabilities.add("backpacks");
        companion.add("capabilities", capabilities);
        companion.add("snapshot", actor.snapshot(minecraft));
        actor.decorateDescriptor(companion);
        hello.add("companion", companion);
        connection.sendText(GSON.toJson(hello)).whenComplete((ignored, error) -> {
            if (error != null) {
                scheduleReconnect(connection);
                return;
            }
            if (socket != connection || !sessionActive) return;
            announcedSocket = connection;
            flushChatOutbox(connection);
            flushTerminalOutbox(connection);
        });
    }

    private static String bridgeVersion() {
        String version = BridgeClient.class.getPackage().getImplementationVersion();
        return version == null || version.isBlank() ? "development" : version;
    }

    private void sendSnapshot(Minecraft minecraft) {
        JsonObject message = envelope("snapshot");
        message.add("snapshot", actor.snapshot(minecraft));
        send(message);
    }

    private JsonObject envelope(String type) {
        JsonObject object = new JsonObject();
        object.addProperty("type", type);
        object.addProperty("companionId", config.companionId);
        return object;
    }

    private void handleCommand(BridgeChannel source, String raw) {
        JsonObject command = JsonParser.parseString(raw).getAsJsonObject();
        String type = command.get("type").getAsString();
        Minecraft.getInstance().execute(() -> {
            if (!sessionActive || socket != source) return;
            switch (type) {
                case "run-task" -> actor.start(command.getAsJsonObject("task"), command.getAsJsonObject("buildPlan"));
                case "cancel-task" -> actor.cancel(
                    command.get("taskId").getAsString(),
                    command.has("reason") ? command.get("reason").getAsString() : "任务已取消"
                );
                case "chat" -> sendGameChat(
                    command.get("message").getAsString(),
                    command.has("deliveryId") ? command.get("deliveryId").getAsString() : null
                );
                case "npc-control" -> actor.control(command.get("action").getAsString());
                case "recipe-query" -> handleRecipeQuery(source, command);
                case "set-profile" -> applyProfile(command);
                case "list-files" -> handleListFiles(source, command);
                case "read-file" -> handleReadFile(source, command);
                case "emergency-stop" -> {
                    actor.emergencyStop();
                    if (command.has("disconnect") && command.get("disconnect").getAsBoolean()) disconnectGame();
                }
                case "bridge-features" -> {
                    java.util.Set<String> features = new java.util.HashSet<>();
                    if (command.has("features") && command.get("features").isJsonArray()) {
                        command.getAsJsonArray("features").forEach(feature -> features.add(feature.getAsString()));
                    }
                    controlFeatures = java.util.Set.copyOf(features);
                }
                default -> actor.handleCommand(type, command);
            }
        });
    }

    private void handleRecipeQuery(BridgeChannel source, JsonObject command) {
        if (!command.has("requestId") || !command.has("query") || !command.get("query").isJsonObject()) return;
        String requestId = command.get("requestId").getAsString();
        java.util.concurrent.atomic.AtomicBoolean answered = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.function.Consumer<JsonObject> reply = response -> {
            if (!answered.compareAndSet(false, true)) return;
            JsonObject message = envelope("recipe-query-result");
            message.addProperty("requestId", requestId);
            boolean ok = response != null && response.has("ok") && response.get("ok").getAsBoolean();
            message.addProperty("ok", ok);
            if (response != null) {
                if (response.has("code")) message.add("code", response.get("code"));
                if (response.has("message")) message.add("message", response.get("message"));
                if (ok && response.has("result")) message.add("result", response.get("result"));
            }
            if (socket == source) send(message);
        };
        try {
            actor.queryRecipes(command.getAsJsonObject("query").deepCopy(), reply);
        } catch (RuntimeException | LinkageError error) {
            LOGGER.warn("Recipe query failed", error);
            JsonObject failure = new JsonObject();
            failure.addProperty("ok", false);
            failure.addProperty("code", "RECIPE_QUERY_FAILED");
            failure.addProperty("message", "配方查询在游戏内出错");
            reply.accept(failure);
        }
    }

    /** The AI chose a new name or look: keep it in the config so it survives restarts. */
    private void applyProfile(JsonObject command) {
        JsonObject changes = new JsonObject();
        if (command.has("name") && command.get("name").isJsonPrimitive()) {
            String name = command.get("name").getAsString().trim();
            if (!name.isEmpty() && name.length() <= 32) {
                config.name = name;
                changes.addProperty("name", name);
            }
        }
        if (command.has("model") && command.get("model").isJsonPrimitive()) {
            String model = command.get("model").getAsString().trim();
            if (model.length() <= 128 && !model.contains("/") && !model.contains("\\") && !model.contains("..")) {
                config.npcModel = model;
                changes.addProperty("npcModel", model);
            }
        }
        // The NPC actor notices the changed name / model and tells the server within a few seconds.
        if (changes.size() > 0 && !config.saveFields(changes)) LOGGER.warn("Could not save the companion profile to the config file");
    }

    private java.util.Map<String, java.nio.file.Path> blueprintRoots() {
        java.nio.file.Path game = java.nio.file.Path.of("");
        java.nio.file.Path structures = null;
        var server = Minecraft.getInstance().getSingleplayerServer();
        if (server != null) structures = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.GENERATED_DIR);
        return BridgeFiles.blueprintRoots(game, structures);
    }

    private void handleListFiles(BridgeChannel source, JsonObject command) {
        if (!command.has("requestId")) return;
        String requestId = command.get("requestId").getAsString();
        String kind = command.has("kind") ? command.get("kind").getAsString() : "";
        java.util.Map<String, java.nio.file.Path> roots = "blueprints".equals(kind) ? blueprintRoots() : null;
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            JsonObject message = envelope("file-list-result");
            message.addProperty("requestId", requestId);
            JsonArray files = new JsonArray();
            try {
                if ("models".equals(kind)) {
                    for (String name : io.github.wuhanhao456.wayfellow.forge.client.model.ClientModelLibrary.available()) {
                        JsonObject entry = new JsonObject();
                        entry.addProperty("root", "models");
                        entry.addProperty("path", name);
                        entry.addProperty("size", 0);
                        files.add(entry);
                    }
                } else if (roots != null) {
                    for (BridgeFiles.Entry file : BridgeFiles.list(roots, BridgeFiles.BLUEPRINT_EXTENSIONS)) {
                        JsonObject entry = new JsonObject();
                        entry.addProperty("root", file.root());
                        entry.addProperty("path", file.path());
                        entry.addProperty("size", file.size());
                        if (file.modifiedAt() != null) entry.addProperty("modifiedAt", file.modifiedAt());
                        files.add(entry);
                    }
                } else {
                    throw new IllegalArgumentException("unknown file kind");
                }
                message.addProperty("ok", true);
            } catch (RuntimeException error) {
                message.addProperty("ok", false);
                message.addProperty("message", "游戏端列出文件失败");
            }
            message.add("files", files);
            if (socket == source) send(message);
        });
    }

    private void handleReadFile(BridgeChannel source, JsonObject command) {
        if (!command.has("requestId") || !command.has("path")) return;
        String requestId = command.get("requestId").getAsString();
        String kind = command.has("kind") ? command.get("kind").getAsString() : "";
        String path = command.get("path").getAsString();
        java.util.Map<String, java.nio.file.Path> roots = "blueprints".equals(kind) ? blueprintRoots() : java.util.Map.of();
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            java.util.List<String> chunks;
            long size;
            try {
                java.nio.file.Path file = BridgeFiles.resolve(roots, path, BridgeFiles.BLUEPRINT_EXTENSIONS)
                    .orElseThrow(() -> new IOException("找不到这个文件，或它不在允许读取的文件夹里"));
                size = java.nio.file.Files.size(file);
                chunks = BridgeFiles.readChunks(file);
            } catch (IOException | RuntimeException error) {
                JsonObject failure = envelope("file-chunk");
                failure.addProperty("requestId", requestId);
                failure.addProperty("ok", false);
                String reason = error.getMessage() == null ? "读取失败" : error.getMessage();
                failure.addProperty("message", reason.length() > 300 ? reason.substring(0, 300) : reason);
                if (socket == source) send(failure);
                return;
            }
            for (int index = 0; index < chunks.size(); index++) {
                if (socket != source) return;
                JsonObject chunk = envelope("file-chunk");
                chunk.addProperty("requestId", requestId);
                chunk.addProperty("ok", true);
                chunk.addProperty("index", index);
                chunk.addProperty("total", chunks.size());
                chunk.addProperty("size", size);
                chunk.addProperty("data", chunks.get(index));
                send(chunk);
            }
        });
    }

    private void sendGameChat(String message, String deliveryId) {
        actor.speak(Minecraft.getInstance(), message, deliveryId);
        if (deliveryId != null && !deliveryId.isBlank() && actor.synchronousChatDelivery()) {
            acknowledgeChatDelivery(deliveryId);
        }
    }

    public void acknowledgeChatDelivery(String deliveryId) {
        if (deliveryId == null || deliveryId.isBlank()) return;
        JsonObject acknowledgement = envelope("chat-delivered");
        acknowledgement.addProperty("deliveryId", deliveryId);
        send(acknowledgement);
    }

    private void disconnectGame() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getConnection() != null) {
            minecraft.getConnection().getConnection().disconnect(Component.literal("Wayfellow emergency stop"));
        }
    }

    private void sendTaskProgress(
        String taskId,
        double progress,
        String message,
        String phase,
        BridgeTaskDetails details
    ) {
        JsonObject result = envelope("task-progress");
        result.addProperty("taskId", taskId);
        result.addProperty("progress", Math.max(0, Math.min(1, progress)));
        result.addProperty("message", message);
        if (phase != null && !phase.isBlank()) result.addProperty("phase", phase);
        if (details != null) details.appendTo(result);
        send(result);
    }

    private void sendTaskResult(
        String taskId,
        boolean ok,
        String message,
        String code,
        BridgeTaskDetails details
    ) {
        JsonObject result = envelope("task-result");
        result.addProperty("taskId", taskId);
        result.addProperty("ok", ok);
        result.addProperty("message", message);
        if (code != null && !code.isBlank()) result.addProperty("code", code);
        if (details != null) details.appendTo(result);
        sendTerminal(result, taskId);
    }

    /** True once the control program accepted this bridge (hello sent and connection open). */
    public boolean isAnnounced() {
        BridgeChannel current = socket;
        return current != null && announcedSocket == current && current.isOpen();
    }

    /** Whether the connected control program announced an optional feature such as "settings" or "marks". */
    public boolean supportsFeature(String feature) {
        return isAnnounced() && controlFeatures.contains(feature);
    }

    /**
     * Sends an extension message (settings request, mark event) when the
     * control program announced the matching feature. Returns false when it
     * could not be sent, so callers can tell the player instead of waiting.
     */
    public boolean sendExtension(String feature, String type, JsonObject body) {
        if (!supportsFeature(feature)) return false;
        JsonObject message = envelope(type);
        for (var entry : body.entrySet()) {
            if (!entry.getKey().equals("type") && !entry.getKey().equals("companionId")) message.add(entry.getKey(), entry.getValue());
        }
        send(message);
        return true;
    }

    private boolean isConnected() {
        BridgeChannel current = socket;
        return current != null && current.isOpen();
    }

    private void send(JsonObject message) {
        BridgeChannel current = socket;
        if (current != null && announcedSocket == current && current.isOpen()) {
            current.sendText(GSON.toJson(message)).whenComplete((ignored, error) -> {
                if (error != null) scheduleReconnect(current);
            });
        }
    }

    private void sendChat(JsonObject message) {
        String messageId = message.get("messageId").getAsString();
        BridgeChannel current = socket;
        if (current == null || announcedSocket != current || !current.isOpen()) {
            chatOutbox.put(messageId, message.deepCopy());
            return;
        }
        current.sendText(GSON.toJson(message)).whenComplete((ignored, error) -> {
            if (error == null) return;
            chatOutbox.put(messageId, message.deepCopy());
            scheduleReconnect(current);
        });
    }

    private void flushChatOutbox(BridgeChannel connection) {
        if (socket != connection || announcedSocket != connection || !connection.isOpen()) return;
        for (JsonObject message : chatOutbox.drain()) sendChat(message);
        for (JsonObject event : gameEventOutbox.drain()) sendGameEvent(event, configurationGeneration);
    }

    private void sendTerminal(JsonObject message, String taskId) {
        BridgeChannel current = socket;
        if (current == null || announcedSocket != current || !current.isOpen()) {
            terminalOutbox.put(taskId, message.deepCopy());
            return;
        }
        current.sendText(GSON.toJson(message)).whenComplete((ignored, error) -> {
            if (error == null) return;
            terminalOutbox.put(taskId, message.deepCopy());
            scheduleReconnect(current);
        });
    }

    private void flushTerminalOutbox(BridgeChannel connection) {
        if (socket != connection || announcedSocket != connection || !connection.isOpen()) return;
        for (JsonObject message : terminalOutbox.drain()) {
            String taskId = message.has("taskId") ? message.get("taskId").getAsString() : "unknown";
            sendTerminal(message, taskId);
        }
    }

    private void scheduleReconnect(BridgeChannel failedConnection) {
        if (failedConnection != null && socket != failedConnection) return;
        if (failedConnection == null && socket != null) return;
        socket = null;
        if (announcedSocket == failedConnection || failedConnection == null) announcedSocket = null;
        reconnectAfterTick = ticks + 100;
    }

    private final class BlockingListener implements LoopbackWebSocketClient.Listener {
        private final long generation;

        private BlockingListener(long generation) {
            this.generation = generation;
        }

        @Override
        public void onOpen(BridgeChannel channel) {
            handleOpen(channel, generation);
        }

        @Override
        public void onText(BridgeChannel channel, String message) {
            if (generation != configurationGeneration || socket != channel || !sessionActive) return;
            try {
                handleCommand(channel, message);
            } catch (RuntimeException ignored) {
            }
        }

        @Override
        public void onClose(BridgeChannel channel, int statusCode, String reason) {
            if (generation != configurationGeneration || socket != channel) return;
            actor.connectionLost();
            scheduleReconnect(channel);
        }

        @Override
        public void onError(BridgeChannel channel, Throwable error) {
            if (generation != configurationGeneration || socket != channel) return;
            actor.connectionLost();
            scheduleReconnect(channel);
        }
    }

    private void handleOpen(BridgeChannel connection, long generation) {
        if (!sessionActive || generation != configurationGeneration) {
            connection.sendClose(1000, generation == configurationGeneration ? "session closed" : "stale bridge configuration");
            return;
        }
        socket = connection;
        announcedSocket = null;
        controlFeatures = java.util.Set.of();
        lastConnectionFailureCategory = "none";
        Minecraft.getInstance().execute(() -> sendHello(connection));
    }

    static String connectionFailureCategory(Throwable error) {
        Throwable current = error;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        if (current instanceof SocketTimeoutException) return "timeout";
        if (current instanceof ConnectException) return "connect-refused";
        if (current instanceof UnknownHostException) return "loopback-resolution";
        if (current instanceof SecurityException) return "access-denied";
        if (current instanceof IllegalArgumentException) return "invalid-config";
        if (current instanceof IOException) return "other-io";
        return "other";
    }

    int pendingChatCount() {
        return chatOutbox.size();
    }

    long connectionGenerationForFixture() {
        return configurationGeneration;
    }

    long connectingGenerationForFixture() {
        return connectingGeneration;
    }

    @FunctionalInterface
    public interface ActorFactory {
        CompanionActor create(CompanionActor.ProgressSink progressSink, CompanionActor.ResultSink resultSink, BridgeConfig config);
    }

    private static boolean classPresent(String name) {
        try {
            Class.forName(name, false, BridgeClient.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }
}
