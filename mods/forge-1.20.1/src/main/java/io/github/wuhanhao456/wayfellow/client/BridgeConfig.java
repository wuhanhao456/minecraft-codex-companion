package io.github.wuhanhao456.wayfellow.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public final class BridgeConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE_NAME = "wayfellow.json";

    public String serverUrl = "ws://127.0.0.1:8765/bridge";
    public String token = "";
    public String companionId = "wayfellow-forge";
    public String name = "Codex";
    public String ownerName = "";
    public boolean autoReconnect = true;
    public int snapshotIntervalTicks = 10;
    public int observeRadius = 32;
    public boolean allowPvp = false;
    public boolean allowBreakingContainers = false;
    public List<String> hostileEntityAllowlist = new ArrayList<>();
    public boolean npcAutoSpawn = true;
    public int npcRecallDistance = 48;
    public int npcRecoveryTicks = 200;
    /** Number of ordinary safe food items the NPC keeps in its backpack. Set to 0 to disable. */
    public int npcFoodReserveCount = 8;
    /** NPC resources are survival by default even when the owner observes in creative mode. */
    public String npcMaterialMode = "survival";
    public String npcSkinPath = "config/wayfellow-skin.png";
    /**
     * Custom companion model (NeoForge only): a folder or .zip name inside
     * config/wayfellow/models. Empty keeps the built-in look.
     */
    public String npcModel = "";
    public boolean keepSingleplayerRunningInBackground = true;

    public static BridgeConfig load() {
        Path path = path();
        Optional<BridgeConfig> loaded = read(path, false);
        if (loaded.isPresent()) return loaded.get();
        BridgeConfig created = new BridgeConfig();
        created.save();
        return created;
    }

    static Optional<BridgeConfig> readReady(Path path) {
        return read(path, true);
    }

    private static Optional<BridgeConfig> read(Path path, boolean requireReady) {
        if (!Files.isRegularFile(path)) return Optional.empty();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            BridgeConfig loaded = GSON.fromJson(reader, BridgeConfig.class);
            if (loaded == null) return Optional.empty();
            loaded.normalize();
            return !requireReady || loaded.isReady() ? Optional.of(loaded) : Optional.empty();
        } catch (IOException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    public void save() {
        normalize();
        Path path = path();
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                GSON.toJson(this, writer);
            }
        } catch (IOException ignored) {
        }
    }

    public boolean setFoodReserveCount(int count) {
        try {
            FoodReserveConfigStore.update(path(), count);
            npcFoodReserveCount = count;
            return true;
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    /** Saves only {@code npcModel}, keeping every other field the launcher wrote. */
    public boolean setNpcModel(String model) {
        String value = model == null ? "" : model.trim();
        Path file = path();
        try {
            com.google.gson.JsonObject json = Files.isRegularFile(file)
                ? com.google.gson.JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject()
                : GSON.toJsonTree(this).getAsJsonObject();
            json.addProperty("npcModel", value);
            Files.createDirectories(file.toAbsolutePath().getParent());
            Path temporary = Files.createTempFile(file.toAbsolutePath().getParent(), "npc-model-", ".tmp");
            try {
                Files.writeString(temporary, GSON.toJson(json), StandardCharsets.UTF_8);
                try {
                    Files.move(temporary, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                    Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
            npcModel = value;
            return true;
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    /**
     * Saves the given fields from the in-game settings screen, keeping every
     * other field (including ones the launcher wrote). Values are normalized
     * the same way as on load.
     */
    public boolean saveFields(com.google.gson.JsonObject changes) {
        Path file = path();
        try {
            com.google.gson.JsonObject json = Files.isRegularFile(file)
                ? com.google.gson.JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject()
                : GSON.toJsonTree(this).getAsJsonObject();
            changes.entrySet().forEach(entry -> json.add(entry.getKey(), entry.getValue()));
            BridgeConfig merged = GSON.fromJson(json, BridgeConfig.class);
            merged.normalize();
            com.google.gson.JsonObject normalized = GSON.toJsonTree(merged).getAsJsonObject();
            for (String key : changes.keySet()) if (normalized.has(key)) json.add(key, normalized.get(key));
            Files.createDirectories(file.toAbsolutePath().getParent());
            Path temporary = Files.createTempFile(file.toAbsolutePath().getParent(), "bridge-config-", ".tmp");
            try {
                Files.writeString(temporary, GSON.toJson(json), StandardCharsets.UTF_8);
                try {
                    Files.move(temporary, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                    Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
            return true;
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    /** Reads the file even when it has no usable connection settings yet. */
    static Optional<BridgeConfig> readAny(Path path) {
        return read(path, false);
    }

    /** Copies everything except where and as whom the bridge connects (url, token, companion id). */
    void applyLocalSettingsFrom(BridgeConfig source) {
        String keepUrl = serverUrl;
        String keepToken = token;
        String keepCompanion = companionId;
        applyFrom(source);
        serverUrl = keepUrl;
        token = keepToken;
        companionId = keepCompanion;
    }

    /**
     * Independent copy for one NPC. On a multiplayer server every companion
     * keeps its own name, material mode and food reserve instead of mutating
     * the server-wide defaults.
     */
    public BridgeConfig copy() {
        BridgeConfig copy = new BridgeConfig();
        copy.applyFrom(this);
        return copy;
    }

    public boolean isReady() {
        return isSupportedBridgeUrl(serverUrl) && token != null && token.length() >= 16;
    }

    boolean sameValues(BridgeConfig other) {
        return other != null
            && Objects.equals(serverUrl, other.serverUrl)
            && Objects.equals(token, other.token)
            && Objects.equals(companionId, other.companionId)
            && Objects.equals(name, other.name)
            && Objects.equals(ownerName, other.ownerName)
            && autoReconnect == other.autoReconnect
            && snapshotIntervalTicks == other.snapshotIntervalTicks
            && observeRadius == other.observeRadius
            && allowPvp == other.allowPvp
            && allowBreakingContainers == other.allowBreakingContainers
            && Objects.equals(hostileEntityAllowlist, other.hostileEntityAllowlist)
            && npcAutoSpawn == other.npcAutoSpawn
            && npcRecallDistance == other.npcRecallDistance
            && npcRecoveryTicks == other.npcRecoveryTicks
            && npcFoodReserveCount == other.npcFoodReserveCount
            && Objects.equals(npcMaterialMode, other.npcMaterialMode)
            && Objects.equals(npcSkinPath, other.npcSkinPath)
            && Objects.equals(npcModel, other.npcModel)
            && keepSingleplayerRunningInBackground == other.keepSingleplayerRunningInBackground;
    }

    boolean connectionSettingsDiffer(BridgeConfig other) {
        return other == null
            || !Objects.equals(serverUrl, other.serverUrl)
            || !Objects.equals(token, other.token)
            || !Objects.equals(companionId, other.companionId)
            || !Objects.equals(name, other.name)
            || !Objects.equals(ownerName, other.ownerName);
    }

    void applyFrom(BridgeConfig source) {
        source.normalize();
        serverUrl = source.serverUrl;
        token = source.token;
        companionId = source.companionId;
        name = source.name;
        ownerName = source.ownerName;
        autoReconnect = source.autoReconnect;
        snapshotIntervalTicks = source.snapshotIntervalTicks;
        observeRadius = source.observeRadius;
        allowPvp = source.allowPvp;
        allowBreakingContainers = source.allowBreakingContainers;
        hostileEntityAllowlist = new ArrayList<>(source.hostileEntityAllowlist);
        npcAutoSpawn = source.npcAutoSpawn;
        npcRecallDistance = source.npcRecallDistance;
        npcRecoveryTicks = source.npcRecoveryTicks;
        npcFoodReserveCount = source.npcFoodReserveCount;
        npcMaterialMode = source.npcMaterialMode;
        npcSkinPath = source.npcSkinPath;
        npcModel = source.npcModel;
        keepSingleplayerRunningInBackground = source.keepSingleplayerRunningInBackground;
    }

    /**
     * The bridge endpoint may be the local control program (ws://127.0.0.1:8765/bridge)
     * or a control program on another machine, for example one on the same LAN
     * (ws://192.168.1.20:8766/bridge) or behind a TLS proxy (wss://host/bridge).
     * The bridge token in the hello message authenticates either way.
     */
    static boolean isSupportedBridgeUrl(String value) {
        if (value == null || value.isBlank()) return false;
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            if (!"ws".equalsIgnoreCase(scheme) && !"wss".equalsIgnoreCase(scheme)) return false;
            if (uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) return false;
            if (!"/bridge".equals(uri.getPath())) return false;
            if (uri.getPort() == 0 || uri.getPort() < -1 || uri.getPort() > 65535) return false;
            String host = LoopbackWebSocketClient.connectionHost(uri);
            return host != null && !host.isBlank();
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    static boolean isLoopbackBridgeUrl(String value) {
        if (value == null || value.isBlank()) return false;
        try {
            URI uri = URI.create(value);
            if (!"ws".equalsIgnoreCase(uri.getScheme())) return false;
            if (uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) return false;
            if (!"/bridge".equals(uri.getPath())) return false;
            if (uri.getPort() == 0 || uri.getPort() < -1 || uri.getPort() > 65535) return false;
            String host = LoopbackWebSocketClient.connectionHost(uri);
            return "127.0.0.1".equals(host) || "::1".equals(host) || "localhost".equalsIgnoreCase(host);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    public String backend() {
        return isNeoForge() ? "neoforge-1.21.1" : "forge-1.20.1";
    }

    public String gameVersion() {
        return isNeoForge() ? "1.21.1" : "1.20.1";
    }

    public String loader() {
        return isNeoForge() ? "NeoForge 21.1.182" : "Forge 47.4.21";
    }

    private void normalize() {
        if (snapshotIntervalTicks < 2) snapshotIntervalTicks = 2;
        if (observeRadius < 8) observeRadius = 8;
        if (observeRadius > 96) observeRadius = 96;
        if (npcRecallDistance < 16) npcRecallDistance = 16;
        if (npcRecallDistance > 256) npcRecallDistance = 256;
        if (npcRecoveryTicks < 40) npcRecoveryTicks = 40;
        if (npcRecoveryTicks > 1200) npcRecoveryTicks = 1200;
        if (npcFoodReserveCount < 0) npcFoodReserveCount = 0;
        if (npcFoodReserveCount > 64) npcFoodReserveCount = 64;
        if (!List.of("owner", "survival", "creative").contains(npcMaterialMode)) npcMaterialMode = "survival";
        if (npcSkinPath == null || npcSkinPath.isBlank()) npcSkinPath = "config/wayfellow-skin.png";
        npcModel = npcModel == null ? "" : npcModel.trim();
        if (hostileEntityAllowlist == null) hostileEntityAllowlist = new ArrayList<>();
        if (companionId == null || companionId.isBlank()) companionId = "wayfellow-forge";
        name = normalizeName(name);
        if (ownerName == null) ownerName = "";
    }

    static Path path() {
        return Path.of("config").resolve(FILE_NAME);
    }

    static String normalizeName(String value) {
        if (value == null || value.isBlank() || value.matches("^(?:\\?|？|\\uFFFD)+$")) return "Codex";
        return value;
    }

    private static boolean isNeoForge() {
        try {
            Class.forName("net.neoforged.fml.loading.FMLLoader", false, BridgeConfig.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }
}
