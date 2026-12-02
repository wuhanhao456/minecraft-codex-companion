package cn.codex.minecraftbridge.forge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Rules that only apply when the companion runs on a dedicated multiplayer
 * server. Single-player and LAN worlds keep the original behaviour: the host's
 * own bridge config decides everything.
 *
 * <p>The server owner edits {@code config/minecraft-codex-companion-server.json}.
 * Each player still runs their own control service and AI on their own PC;
 * their client sends the companion name, material mode and food reserve, and
 * this policy clamps those requests.
 */
public final class CompanionServerPolicy {
    public static final String FILE_NAME = "minecraft-codex-companion-server.json";
    static final int MAX_NAME_LENGTH = 32;
    static final int OP_PERMISSION_LEVEL = 2;
    static final int DEFAULT_MAX_MODEL_BYTES = 16 * 1024 * 1024;
    static final int HARD_MAX_MODEL_BYTES = 64 * 1024 * 1024;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static volatile CompanionServerPolicy loaded;

    /** Player names allowed to own a companion. Empty means every player. */
    public List<String> allowedPlayers = new ArrayList<>();
    /** Companions that may exist at the same time on the server. 0 disables the limit. */
    public int maxCompanions = 8;
    /** Who may switch a companion to creative materials: "ops", "never" or "all". */
    public String creativeMaterials = "ops";
    /** Minimum ticks between two task starts from the same player. */
    public int taskCooldownTicks = 20;
    /** Other players within this many blocks of the NPC see its chat. 0 keeps chat private to the owner. */
    public int speechBroadcastRadius = 24;
    /** Whether a busy companion may force-load the chunk it works in. */
    public boolean forceLoadTaskChunks = true;
    /** Live test fixtures run commands; on a server only operators may trigger them. */
    public boolean liveFixturesRequireOp = true;
    /** Whether companions may cast spells from magic mods (Iron's Spells, Ars Nouveau). */
    public boolean allowSpellcasting = true;
    /** Whether companions may cast spells that break, place or change blocks. */
    public boolean allowBlockAlteringSpells = false;
    /** Spell ids (such as "irons_spellbooks:teleport") or Ars glyph ids companions never cast. */
    public List<String> spellBlacklist = new ArrayList<>();
    /** Highest spell level companions may cast. 0 disables the limit. */
    public int maxSpellLevel = 0;
    /**
     * More spells (ids, Ars glyph ids or "namespace:*") that count as changing blocks, so they
     * follow {@link #allowBlockAlteringSpells}.
     */
    public List<String> blockAlteringSpells = new ArrayList<>();
    /**
     * Spells the server owner checked and found harmless to blocks. Iron's Spells add-on spells
     * the companion does not know yet count as block altering until they are listed here.
     */
    public List<String> trustedSpells = new ArrayList<>();
    /**
     * Who the companion acts as while its owner is offline: "owner" keeps the owner's identity,
     * so claim mods (FTB Chunks, Open Parties and Claims) apply the owner's team and party
     * permissions; "companion" uses the companion's own id, which claims treat as a stranger.
     */
    public String offlineOwnerIdentity = "owner";
    /** Who may give their companion a custom model (Bedrock or YSM): "all", "ops" or "never". */
    public String customModels = "all";
    /** Largest model bundle a player may upload, in bytes (after this mod packs it). */
    public int maxModelBytes = DEFAULT_MAX_MODEL_BYTES;
    /** How far (blocks from the eyes) a player may mark a block or entity and get its details. */
    public int markInspectRange = 64;
    /** Who sees container contents of a marked block: "all", "ops" or "never". */
    public String markContainerContents = "all";
    /** Container contents are only shown when the player can actually see the marked block. */
    public boolean markRequireLineOfSight = true;

    private final transient Map<UUID, Long> lastTaskTick = new ConcurrentHashMap<>();

    public static CompanionServerPolicy get() {
        CompanionServerPolicy current = loaded;
        if (current != null) return current;
        synchronized (CompanionServerPolicy.class) {
            if (loaded == null) loaded = load(Path.of("config").resolve(FILE_NAME));
            return loaded;
        }
    }

    static CompanionServerPolicy load(Path path) {
        if (Files.isRegularFile(path)) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                CompanionServerPolicy policy = GSON.fromJson(reader, CompanionServerPolicy.class);
                if (policy != null) {
                    policy.normalize();
                    return policy;
                }
            } catch (IOException | RuntimeException ignored) {
                // A broken file must not take the server down; fall back to safe defaults.
            }
        }
        CompanionServerPolicy defaults = new CompanionServerPolicy();
        defaults.normalize();
        return defaults;
    }

    /** Writes the defaults once so the server owner can find and edit them. */
    static void writeDefaultsIfMissing(Path path) {
        if (Files.exists(path)) return;
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                CompanionServerPolicy defaults = new CompanionServerPolicy();
                defaults.normalize();
                GSON.toJson(defaults, writer);
            }
        } catch (IOException ignored) {
        }
    }

    public static void prepareDedicatedServer() {
        writeDefaultsIfMissing(Path.of("config").resolve(FILE_NAME));
        synchronized (CompanionServerPolicy.class) {
            loaded = null;
        }
    }

    void normalize() {
        if (allowedPlayers == null) allowedPlayers = new ArrayList<>();
        allowedPlayers.removeIf(name -> name == null || name.isBlank());
        if (maxCompanions < 0) maxCompanions = 0;
        if (maxCompanions > 256) maxCompanions = 256;
        creativeMaterials = creativeMaterials == null ? "ops" : creativeMaterials.trim().toLowerCase(Locale.ROOT);
        if (!List.of("ops", "never", "all").contains(creativeMaterials)) creativeMaterials = "ops";
        if (taskCooldownTicks < 0) taskCooldownTicks = 0;
        if (taskCooldownTicks > 1200) taskCooldownTicks = 1200;
        if (speechBroadcastRadius < 0) speechBroadcastRadius = 0;
        if (speechBroadcastRadius > 128) speechBroadcastRadius = 128;
        if (spellBlacklist == null) spellBlacklist = new ArrayList<>();
        spellBlacklist.removeIf(id -> id == null || id.isBlank());
        if (maxSpellLevel < 0) maxSpellLevel = 0;
        if (blockAlteringSpells == null) blockAlteringSpells = new ArrayList<>();
        blockAlteringSpells.removeIf(id -> id == null || id.isBlank());
        if (trustedSpells == null) trustedSpells = new ArrayList<>();
        trustedSpells.removeIf(id -> id == null || id.isBlank());
        offlineOwnerIdentity = offlineOwnerIdentity == null ? "owner" : offlineOwnerIdentity.trim().toLowerCase(Locale.ROOT);
        if (!List.of("owner", "companion").contains(offlineOwnerIdentity)) offlineOwnerIdentity = "owner";
        customModels = customModels == null ? "all" : customModels.trim().toLowerCase(Locale.ROOT);
        if (!List.of("ops", "never", "all").contains(customModels)) customModels = "all";
        if (maxModelBytes <= 0) maxModelBytes = DEFAULT_MAX_MODEL_BYTES;
        if (maxModelBytes > HARD_MAX_MODEL_BYTES) maxModelBytes = HARD_MAX_MODEL_BYTES;
        if (markInspectRange < 8) markInspectRange = 8;
        if (markInspectRange > 256) markInspectRange = 256;
        markContainerContents = markContainerContents == null ? "all" : markContainerContents.trim().toLowerCase(Locale.ROOT);
        if (!List.of("ops", "never", "all").contains(markContainerContents)) markContainerContents = "all";
    }

    /** Whether a player may see what is inside a container they marked. */
    public boolean mayReadMarkedContainer(boolean operator) {
        return switch (markContainerContents) {
            case "all" -> true;
            case "ops" -> operator;
            default -> false;
        };
    }

    /** Independent copy for editing; transient counters are not copied. */
    CompanionServerPolicy copy() {
        CompanionServerPolicy copy = GSON.fromJson(GSON.toJson(this), CompanionServerPolicy.class);
        copy.normalize();
        return copy;
    }

    /**
     * Saves an edited policy from the in-game settings screen and makes it the
     * live one. The file is replaced atomically so a crash never leaves half a file.
     */
    static void install(CompanionServerPolicy policy, Path path) throws IOException {
        policy.normalize();
        Path parent = path.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, "companion-server-", ".tmp");
        try {
            Files.writeString(temporary, GSON.toJson(policy), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, path, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        CompanionServerPolicy previous = loaded;
        if (previous != null) policy.lastTaskTick.putAll(previous.lastTaskTick);
        synchronized (CompanionServerPolicy.class) {
            loaded = policy;
        }
    }

    /** Single-player and LAN worlds always allow custom models; servers follow {@link #customModels}. */
    public boolean mayUseCustomModel(boolean operator, boolean dedicated) {
        if (!dedicated) return true;
        return switch (customModels) {
            case "all" -> true;
            case "ops" -> operator;
            default -> false;
        };
    }

    public long effectiveMaxModelBytes(boolean dedicated) {
        return dedicated ? maxModelBytes : HARD_MAX_MODEL_BYTES;
    }

    /** Whether the companion keeps acting as its owner while the owner is offline. */
    public boolean actAsOwnerWhileOffline() {
        return "owner".equals(offlineOwnerIdentity);
    }

    /**
     * On a dedicated server the allowlist wins; the legacy single
     * {@code ownerName} from the bridge config is only used when no allowlist
     * is configured.
     */
    public boolean mayOwnCompanion(String playerName, String legacyOwnerName, boolean dedicated) {
        if (playerName == null || playerName.isBlank()) return false;
        if (dedicated && !allowedPlayers.isEmpty()) {
            return allowedPlayers.stream().anyMatch(name -> name.trim().equalsIgnoreCase(playerName));
        }
        return legacyOwnerName == null || legacyOwnerName.isBlank() || playerName.equalsIgnoreCase(legacyOwnerName);
    }

    public boolean mayCreateCompanion(int companionsOwnedByOthers, boolean dedicated) {
        return !dedicated || maxCompanions == 0 || companionsOwnedByOthers < maxCompanions;
    }

    /** Clamps the material mode a player asked for. */
    public String effectiveMaterialMode(String requested, boolean operator, boolean dedicated) {
        String mode = requested == null ? "survival" : requested.trim().toLowerCase(Locale.ROOT);
        if (!List.of("owner", "survival", "creative").contains(mode)) mode = "survival";
        if (!dedicated) return mode;
        boolean creativeAllowed = switch (creativeMaterials) {
            case "all" -> true;
            case "ops" -> operator;
            default -> false;
        };
        if (creativeAllowed) return mode;
        // "owner" follows the player's creative flag, which counts as creative materials too.
        return "survival";
    }

    /** Keeps a requested companion name printable and short; falls back when unusable. */
    public static String sanitizeName(String requested, String fallback) {
        if (requested == null) return fallback;
        StringBuilder clean = new StringBuilder();
        int[] codePoints = requested.codePoints().toArray();
        for (int index = 0; index < codePoints.length; index++) {
            int codePoint = codePoints[index];
            if (codePoint == '§') {
                index++; // drop the formatting code together with its argument
                continue;
            }
            if (!Character.isISOControl(codePoint)) clean.appendCodePoint(codePoint);
        }
        String value = clean.toString().trim();
        if (value.isEmpty() || value.matches("^(?:\\?|？|\\uFFFD)+$")) return fallback;
        if (value.codePointCount(0, value.length()) > MAX_NAME_LENGTH) {
            value = value.substring(0, value.offsetByCodePoints(0, MAX_NAME_LENGTH));
        }
        return value;
    }

    /** Returns true and records the start when the player may start another task now. */
    public boolean tryStartTask(UUID player, long gameTick, boolean dedicated) {
        if (!dedicated || taskCooldownTicks == 0) return true;
        Long previous = lastTaskTick.get(player);
        if (previous != null && gameTick - previous < taskCooldownTicks && gameTick >= previous) return false;
        lastTaskTick.put(player, gameTick);
        return true;
    }

    public void forget(UUID player) {
        lastTaskTick.remove(player);
    }

    public boolean mayRunLiveFixture(boolean operator, boolean dedicated) {
        return !dedicated || !liveFixturesRequireOp || operator;
    }

    public int speechRadius(boolean dedicated) {
        return dedicated ? speechBroadcastRadius : 0;
    }

    public boolean mayForceLoadChunks(boolean dedicated) {
        return !dedicated || forceLoadTaskChunks;
    }
}
