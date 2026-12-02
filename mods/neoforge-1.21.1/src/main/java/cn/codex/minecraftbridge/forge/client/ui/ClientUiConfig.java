package cn.codex.minecraftbridge.forge.client.ui;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Client-only preferences for the companion key and marks, stored in
 * {@code config/minecraft-codex-companion-client.json}. Kept apart from the
 * bridge config because the launcher rewrites that file on every start.
 */
public final class ClientUiConfig {
    public static final String FILE_NAME = "minecraft-codex-companion-client.json";
    public static final List<String> NOTIFY_VALUES = List.of("off", "always");
    public static final List<String> HUD_VALUES = List.of("top-left", "top-right", "off");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static volatile ClientUiConfig current;

    /** How long the key must be held before the target under the crosshair is marked. */
    public int markHoldMillis = 350;
    /** How far the crosshair reaches when marking, in blocks. */
    public int markRange = 64;
    /** Marks kept at once; marking more drops the oldest. */
    public int maxMarks = 8;
    /** "always" = each new mark is also sent to the AI as a short notice it answers; "off" = marks only ride along as context. */
    public String markNotifyAi = "off";
    /** Marks older than this many minutes disappear; 0 keeps them until cleared. */
    public int markExpireMinutes = 0;
    public boolean showMarkLabels = true;
    public boolean labelsThroughWalls = true;
    /** Where the list of marks is drawn: "top-left", "top-right" or "off". */
    public String markListHud = "top-left";
    public boolean markSounds = true;
    /** Also mark fluids (water, lava) the crosshair passes through. */
    public boolean markFluids = false;

    public static ClientUiConfig get() {
        ClientUiConfig value = current;
        if (value != null) return value;
        synchronized (ClientUiConfig.class) {
            if (current == null) current = load(path());
            return current;
        }
    }

    public static Path path() {
        return Path.of("config").resolve(FILE_NAME);
    }

    static ClientUiConfig load(Path path) {
        if (Files.isRegularFile(path)) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                ClientUiConfig loaded = GSON.fromJson(reader, ClientUiConfig.class);
                if (loaded != null) {
                    loaded.normalize();
                    return loaded;
                }
            } catch (IOException | RuntimeException ignored) {
                // A broken file falls back to defaults and is rewritten on the next save.
            }
        }
        ClientUiConfig defaults = new ClientUiConfig();
        defaults.normalize();
        return defaults;
    }

    public ClientUiConfig copy() {
        ClientUiConfig copy = GSON.fromJson(GSON.toJson(this), ClientUiConfig.class);
        copy.normalize();
        return copy;
    }

    public JsonObject toJson() {
        return GSON.toJsonTree(this).getAsJsonObject();
    }

    /** Saves and makes this the live configuration. */
    public static boolean install(ClientUiConfig config) {
        config.normalize();
        Path path = path();
        try {
            Files.createDirectories(path.toAbsolutePath().getParent());
            Files.writeString(path, GSON.toJson(config), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
        synchronized (ClientUiConfig.class) {
            current = config;
        }
        return true;
    }

    public void normalize() {
        markHoldMillis = clamp(markHoldMillis, 100, 2000);
        markRange = clamp(markRange, 8, 256);
        maxMarks = clamp(maxMarks, 1, 16);
        markExpireMinutes = clamp(markExpireMinutes, 0, 1440);
        markNotifyAi = markNotifyAi == null ? "off" : markNotifyAi.trim().toLowerCase(Locale.ROOT);
        if (!NOTIFY_VALUES.contains(markNotifyAi)) markNotifyAi = "off";
        markListHud = markListHud == null ? "top-left" : markListHud.trim().toLowerCase(Locale.ROOT);
        if (!HUD_VALUES.contains(markListHud)) markListHud = "top-left";
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
