package io.github.wuhanhao456.wayfellow.forge.magic;

import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Loader-free rules for companion spellcasting (Iron's Spells 'n Spellbooks and Ars Nouveau),
 * covered by unit tests: which spells the companion may cast, how they are cast, and which
 * spell it picks in a fight.
 */
public final class MagicSpellPolicy {
    public static final String IRONS = "irons_spellbooks";
    public static final String ARS = "ars_nouveau";
    /** Ticks between two automatic combat casts, so the companion still uses its weapon. */
    public static final int COMBAT_CAST_INTERVAL_TICKS = 30;
    /** A self buff is not recast by combat automation within this many ticks. */
    public static final int BUFF_REPEAT_TICKS = 20 * 30;
    /** A cast that never reports completion is abandoned after this many ticks. */
    public static final int MAX_CAST_TICKS = 20 * 30;
    public static final double DEFAULT_ATTACK_RANGE = 24.0D;
    public static final double MELEE_SPELL_RANGE = 4.0D;
    public static final double AREA_SPELL_RANGE = 7.0D;

    /** How a spell is used and who receives it. */
    public enum Role {
        /** Aimed at an enemy; cast through the owner's player identity. */
        ATTACK,
        /** Buff, heal or ward that lands on the caster; cast by the companion itself. */
        SELF,
        /** Heals or protects allies around the caster. */
        ALLY_AREA,
        /** Never cast automatically or on request (player-only mechanics, movement, portals). */
        BLOCKED
    }

    /** How a combat task or owner assist uses spells. */
    public enum Mode {
        OFF,
        /** Heals and self buffs only. */
        SUPPORT,
        /** Attack spells as well. */
        FULL;

        public static Mode parse(@Nullable String value, Mode fallback) {
            if (value == null || value.isBlank()) return fallback;
            return switch (value.trim().toLowerCase(Locale.ROOT)) {
                case "off", "none", "false" -> OFF;
                case "support" -> SUPPORT;
                case "full", "on", "true", "auto" -> FULL;
                default -> fallback;
            };
        }
    }

    /**
     * Server or world settings that limit casting. {@code blockAlteringSpells} marks more spells
     * as terrain changing; {@code trustedSpells} are spells the server owner checked and found
     * harmless to blocks. Entries are spell ids, Ars glyph ids or {@code namespace:*}.
     */
    public record Settings(
        boolean enabled,
        boolean allowBlockAltering,
        Set<String> blacklist,
        int maxSpellLevel,
        Set<String> blockAlteringSpells,
        Set<String> trustedSpells
    ) {
        public static final Settings DEFAULT = new Settings(true, false, Set.of(), 0);

        public Settings {
            blacklist = normalizeIds(blacklist);
            blockAlteringSpells = normalizeIds(blockAlteringSpells);
            trustedSpells = normalizeIds(trustedSpells);
        }

        public Settings(boolean enabled, boolean allowBlockAltering, Set<String> blacklist, int maxSpellLevel) {
            this(enabled, allowBlockAltering, blacklist, maxSpellLevel, Set.of(), Set.of());
        }
    }

    /** How the companion may use one spell from an Iron's Spells add-on. */
    record AddonSpell(Role role, boolean blockAltering, double range) {
    }

    /** One castable entry the companion found in its inventory. */
    public record Candidate(
        String mod,
        String spellId,
        int level,
        Role role,
        boolean blockAltering,
        boolean scroll,
        double manaCost,
        double manaAvailable,
        boolean onCooldown,
        double range
    ) {
    }

    private static final Set<String> IRONS_SELF = Set.of(
        "heal", "greater_heal", "haste", "oakskin", "charge", "evasion", "invisibility", "abyssal_shroud",
        "fortify", "spider_aspect", "echoing_strikes", "cleanse", "fang_ward", "shield", "heartstop"
    );
    private static final Set<String> IRONS_ALLY_AREA = Set.of(
        "healing_circle", "blessing_of_life", "cloud_of_regeneration"
    );
    /** Player-only mechanics, movement the AI cannot steer safely, or spells needing the caster's own summons. */
    private static final Set<String> IRONS_BLOCKED = Set.of(
        "none", "recall", "portal", "pocket_dimension", "summon_ender_chest", "telekinesis", "sacrifice",
        "summon_horse", "teleport", "frost_step", "blood_step", "burning_dash", "thunder_step", "ascension",
        "angel_wing", "planar_sight", "gluttony", "wololo", "throw"
    );
    private static final Set<String> IRONS_BLOCK_ALTERING = Set.of("touch_dig");
    /**
     * Spells whose projectiles break blocks or start fires when Iron's own {@code spellGriefing}
     * server option is on (it is off by default).
     */
    private static final Set<String> IRONS_GRIEFING = Set.of(
        "fireball", "fire_arrow", "blaze_storm", "flaming_barrage", "black_hole", "fire_breath"
    );
    /**
     * Spells added to Iron's Spells by other mods, checked against their code and descriptions
     * (KaleidoCraftia modpack, 2026-12). Any add-on spell missing here is unverified: it may change
     * terrain, so it is treated as block altering until the server owner trusts it.
     */
    static final Map<String, AddonSpell> IRONS_ADDON_SPELLS = Map.ofEntries(
        // Alshanex's Familiars: Ice Age, Ice Chamber and End's Mayhem freeze water and lava into
        // ice and magma; Fire Fist explodes with mob griefing; Switcheroo swaps places with a familiar.
        addon("alshanex_familiars:end_mayhem", Role.ATTACK, true, DEFAULT_ATTACK_RANGE),
        addon("alshanex_familiars:fire_fist", Role.ATTACK, true, DEFAULT_ATTACK_RANGE),
        addon("alshanex_familiars:ice_age", Role.ATTACK, true, AREA_SPELL_RANGE),
        addon("alshanex_familiars:ice_chamber", Role.ATTACK, true, DEFAULT_ATTACK_RANGE),
        addon("alshanex_familiars:megido", Role.ATTACK, false, AREA_SPELL_RANGE),
        addon("alshanex_familiars:summon_shadows", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("alshanex_familiars:switcheroo", Role.BLOCKED, false, 0.0D),
        // Crystal Chronicles and Dark Doppelganger: portal travel.
        addon("crystal_chronicles:prismatic_portal", Role.BLOCKED, true, 0.0D),
        addon("darkdoppelganger:doppel_portal", Role.BLOCKED, false, 0.0D),
        addon("darkdoppelganger:summon_doppel_minion", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("gaze:soulward_shield", Role.SELF, false, 0.0D),
        // GTBC's Geomancy Plus: earth pillars, walls and boulders are entities, not placed blocks.
        addon("gtbcs_geomancy_plus:chunker", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("gtbcs_geomancy_plus:dripstone_bolt", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("gtbcs_geomancy_plus:eroding_boulder", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("gtbcs_geomancy_plus:fissure", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("gtbcs_geomancy_plus:geo_conductor", Role.SELF, false, 0.0D),
        addon("gtbcs_geomancy_plus:petrivise", Role.ATTACK, false, AREA_SPELL_RANGE),
        addon("gtbcs_geomancy_plus:pillar_of_the_resounding_earth", Role.ATTACK, false, AREA_SPELL_RANGE),
        addon("gtbcs_geomancy_plus:seismic_surf", Role.BLOCKED, false, 0.0D),
        addon("gtbcs_geomancy_plus:solar_beam", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("gtbcs_geomancy_plus:solar_storm", Role.SELF, false, 0.0D),
        addon("gtbcs_geomancy_plus:tremor_spike", Role.ATTACK, false, AREA_SPELL_RANGE),
        addon("gtbcs_geomancy_plus:tremor_step", Role.SELF, false, 0.0D),
        // Magic from the East: Anchoring Kunai hands the caster throwables, Magic Cloud is a mount.
        addon("iss_magicfromtheeast:anchoring_kunai", Role.BLOCKED, false, 0.0D),
        addon("iss_magicfromtheeast:ashigaru_squad", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("iss_magicfromtheeast:bagua_array_circle", Role.ATTACK, false, AREA_SPELL_RANGE),
        addon("iss_magicfromtheeast:bone_hands", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("iss_magicfromtheeast:calamity_cut", Role.ATTACK, false, MELEE_SPELL_RANGE),
        addon("iss_magicfromtheeast:cloud_ride", Role.BLOCKED, false, 0.0D),
        addon("iss_magicfromtheeast:dragon_glide", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("iss_magicfromtheeast:drapes_of_reflection", Role.SELF, false, 0.0D),
        addon("iss_magicfromtheeast:jade_bullet", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("iss_magicfromtheeast:jade_judgement", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("iss_magicfromtheeast:jiangshi_invoke", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("iss_magicfromtheeast:kitsune_pack", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("iss_magicfromtheeast:nephrite_slash", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("iss_magicfromtheeast:phantom_charge", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("iss_magicfromtheeast:punishing_heaven", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("iss_magicfromtheeast:revenant_of_honor", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("iss_magicfromtheeast:soul_burst", Role.ATTACK, false, AREA_SPELL_RANGE),
        addon("iss_magicfromtheeast:soul_catalyst", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("iss_magicfromtheeast:spirit_challenging", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("iss_magicfromtheeast:splitting_shuriken", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("iss_magicfromtheeast:sword_dance", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("iss_magicfromtheeast:underworld_aid", Role.ATTACK, false, AREA_SPELL_RANGE),
        // Touhou Little Maid: Spell. Star Rift Assault teleports the caster across its target.
        addon("touhou_little_maid_spell:companion_black_hole", Role.SELF, false, 0.0D),
        addon("touhou_little_maid_spell:magic_shotgun", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("touhou_little_maid_spell:spellbreaking_echo", Role.SELF, false, 0.0D),
        addon("touhou_little_maid_spell:star_shadow_strike", Role.ATTACK, false, MELEE_SPELL_RANGE),
        addon("touhou_little_maid_spell:starfall_modified", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("touhou_little_maid_spell:sword_prison", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("touhou_little_maid_spell:teleport_modified", Role.BLOCKED, false, 0.0D),
        addon("touhou_little_maid_spell:triple_star_arrow", Role.ATTACK, false, DEFAULT_ATTACK_RANGE),
        addon("touhou_little_maid_spell:void_phase", Role.SELF, false, 0.0D)
    );
    /** Words in an unknown add-on spell id that mean it moves or teleports the caster. */
    private static final List<String> MOVEMENT_WORDS = List.of(
        "teleport", "portal", "recall", "blink", "dash", "step", "warp", "swap", "switcheroo", "ride", "surf",
        "glide", "flight", "leap", "jump", "rift", "pocket"
    );
    private static final Set<String> IRONS_MELEE = Set.of(
        "flaming_strike", "shadow_slash", "blood_slash", "divine_smite", "stomp", "devour", "electrocute",
        "fire_breath", "poison_breath", "dragon_breath", "cone_of_cold", "ray_of_siphoning", "frostbite"
    );
    private static final Set<String> IRONS_AREA = Set.of(
        "thunderstorm", "shockwave", "heat_surge", "frostwave", "earthquake", "fang_swirl", "black_hole",
        "sonic_boom", "raise_hell", "blizzard"
    );

    /** Ars glyphs (path after {@code ars_nouveau:}) that break, place, move or transform blocks. */
    private static final Set<String> ARS_BLOCK_ALTERING = Set.of(
        "glyph_break", "glyph_place_block", "glyph_harvest", "glyph_exchange", "glyph_crush", "glyph_smelt",
        "glyph_ignite", "glyph_fell", "glyph_intangible", "glyph_phantom_block", "glyph_light", "glyph_freeze",
        "glyph_conjure_water", "glyph_evaporate", "glyph_rotate", "glyph_redstone_signal", "glyph_interact",
        "glyph_animate_block", "glyph_cut", "glyph_grow", "glyph_explosion", "glyph_earthshake", "glyph_rune",
        "glyph_craft", "glyph_wololo"
    );
    /** Ars glyphs whose effect the companion cannot control (teleports the caster, opens player inventories). */
    private static final Set<String> ARS_BLOCKED = Set.of(
        "glyph_blink", "glyph_ender_inventory", "glyph_summon_steed", "glyph_name"
    );
    private static final Set<String> ARS_SUPPORT_EFFECTS = Set.of(
        "glyph_heal", "glyph_dispel", "glyph_slowfall", "glyph_invisibility", "glyph_glide", "glyph_leap",
        "glyph_bounce", "glyph_summon_decoy", "glyph_sense_magic", "glyph_infuse"
    );

    private MagicSpellPolicy() {
    }

    private static Map.Entry<String, AddonSpell> addon(String id, Role role, boolean blockAltering, double range) {
        return Map.entry(id, new AddonSpell(role, blockAltering, range));
    }

    /** True for spells of Iron's Spells itself, as opposed to add-ons that register into its registry. */
    static boolean ironsCore(String spellId) {
        return namespace(spellId).equals(IRONS);
    }

    /** True when the companion knows what this spell does: Iron's own spells and the checked add-ons. */
    public static boolean ironsVerified(String spellId) {
        return ironsCore(spellId) || IRONS_ADDON_SPELLS.containsKey(spellId.toLowerCase(Locale.ROOT));
    }

    /**
     * Role of a spell from the Iron's Spells registry, such as {@code irons_spellbooks:fireball}
     * or an add-on's {@code iss_magicfromtheeast:jade_bullet}.
     */
    public static Role ironsRole(String spellId) {
        String path = path(spellId);
        if (!ironsCore(spellId)) {
            AddonSpell known = IRONS_ADDON_SPELLS.get(spellId.toLowerCase(Locale.ROOT));
            if (known != null) return known.role();
            return MOVEMENT_WORDS.stream().anyMatch(path::contains) ? Role.BLOCKED : Role.ATTACK;
        }
        if (IRONS_BLOCKED.contains(path)) return Role.BLOCKED;
        if (IRONS_SELF.contains(path)) return Role.SELF;
        if (IRONS_ALLY_AREA.contains(path)) return Role.ALLY_AREA;
        return Role.ATTACK;
    }

    public static boolean ironsBlockAltering(String spellId) {
        return ironsBlockAltering(spellId, false);
    }

    /**
     * True when the spell breaks, places or changes blocks. {@code spellGriefing} is Iron's own
     * server option that lets fire and explosion spells damage terrain. Unverified add-on spells
     * count as block altering.
     */
    public static boolean ironsBlockAltering(String spellId, boolean spellGriefing) {
        String path = path(spellId);
        if (ironsCore(spellId)) return IRONS_BLOCK_ALTERING.contains(path) || spellGriefing && IRONS_GRIEFING.contains(path);
        AddonSpell known = IRONS_ADDON_SPELLS.get(spellId.toLowerCase(Locale.ROOT));
        return known == null || known.blockAltering();
    }

    public static double ironsRange(String spellId) {
        String path = path(spellId);
        if (!ironsCore(spellId)) {
            AddonSpell known = IRONS_ADDON_SPELLS.get(spellId.toLowerCase(Locale.ROOT));
            return known != null && known.range() > 0.0D ? known.range() : DEFAULT_ATTACK_RANGE;
        }
        if (IRONS_MELEE.contains(path)) return MELEE_SPELL_RANGE;
        if (IRONS_AREA.contains(path)) return AREA_SPELL_RANGE;
        return DEFAULT_ATTACK_RANGE;
    }

    /**
     * Role of an Ars Nouveau spell from its glyph ids in order (cast form first). A {@code Self}
     * spell lands on the caster; a spell made only of support effects is treated as self too, so
     * the companion never fires heals at enemies.
     */
    public static Role arsRole(List<String> glyphIds) {
        if (glyphIds.isEmpty()) return Role.BLOCKED;
        for (String glyph : glyphIds) {
            if (ARS_BLOCKED.contains(path(glyph))) return Role.BLOCKED;
        }
        String form = path(glyphIds.get(0));
        boolean onlySupport = glyphIds.stream().skip(1).map(MagicSpellPolicy::path)
            .filter(id -> id.startsWith("glyph_") && !isArsAugment(id))
            .allMatch(ARS_SUPPORT_EFFECTS::contains);
        // A Self spell with a harmful or unknown effect (Self + Harm) would hit the companion itself.
        if ("glyph_self".equals(form)) return onlySupport ? Role.SELF : Role.BLOCKED;
        return onlySupport && glyphIds.size() > 1 ? Role.SELF : Role.ATTACK;
    }

    public static boolean arsBlockAltering(Collection<String> glyphIds) {
        return glyphIds.stream().map(MagicSpellPolicy::path).anyMatch(ARS_BLOCK_ALTERING::contains);
    }

    public static double arsRange(List<String> glyphIds) {
        if (glyphIds.isEmpty()) return 0.0D;
        return switch (path(glyphIds.get(0))) {
            case "glyph_touch" -> MELEE_SPELL_RANGE;
            case "glyph_projectile" -> DEFAULT_ATTACK_RANGE;
            case "glyph_self" -> 0.0D;
            default -> AREA_SPELL_RANGE;
        };
    }

    /** Why the companion may not cast {@code candidate} now, or empty when it may. */
    public static Optional<String> rejectReason(Candidate candidate, Settings settings, boolean creative) {
        if (!settings.enabled()) return Optional.of("服务器已关闭 NPC 施法");
        if (candidate.role() == Role.BLOCKED) return Optional.of(candidate.spellId() + " 是 NPC 无法安全使用的法术");
        if (blacklisted(candidate.spellId(), settings.blacklist())) return Optional.of(candidate.spellId() + " 在服务器禁用法术列表中");
        if (!settings.allowBlockAltering() && blockAltering(candidate, settings)) {
            if (IRONS.equals(candidate.mod()) && !ironsVerified(candidate.spellId())
                && !listed(candidate.spellId(), settings.blockAlteringSpells())) {
                return Optional.of(candidate.spellId() + " 是未核实的铁魔法附属法术，可能改动地形，服务器未允许"
                    + "（服务器可把它加入 trustedSpells 放行）");
            }
            return Optional.of(candidate.spellId() + " 会破坏或改变方块，服务器未允许");
        }
        if (settings.maxSpellLevel() > 0 && candidate.level() > settings.maxSpellLevel()) {
            return Optional.of(candidate.spellId() + " 等级 " + candidate.level() + " 超过服务器上限 " + settings.maxSpellLevel());
        }
        if (candidate.onCooldown()) return Optional.of(candidate.spellId() + " 正在冷却");
        if (!creative && candidate.manaCost() > candidate.manaAvailable() + 1.0E-6D) {
            return Optional.of("法力不足：需要 " + Math.round(candidate.manaCost()) + "，当前 " + Math.round(candidate.manaAvailable()));
        }
        return Optional.empty();
    }

    /**
     * Picks the spell for one combat step. Heals come first when the companion is hurt; in
     * {@link Mode#FULL} an attack spell in range is used otherwise. Scrolls are single-use and
     * are only spent when {@code allowScrolls} is set.
     */
    public static Optional<Candidate> chooseForCombat(
        List<Candidate> candidates,
        Mode mode,
        double distanceToTarget,
        float healthFraction,
        Set<String> recentlyUsedBuffs,
        Settings settings,
        boolean allowScrolls,
        boolean creative
    ) {
        if (mode == Mode.OFF) return Optional.empty();
        List<Candidate> usable = candidates.stream()
            .filter(candidate -> allowScrolls || !candidate.scroll())
            .filter(candidate -> rejectReason(candidate, settings, creative).isEmpty())
            .toList();
        Comparator<Candidate> preference = Comparator
            .comparing(Candidate::scroll)
            .thenComparing(Comparator.comparingInt(Candidate::level).reversed())
            .thenComparingDouble(Candidate::manaCost);
        if (healthFraction < 0.5F) {
            Optional<Candidate> heal = usable.stream()
                .filter(candidate -> candidate.role() == Role.SELF || candidate.role() == Role.ALLY_AREA)
                .filter(candidate -> isHeal(candidate.spellId()))
                .min(preference);
            if (heal.isPresent()) return heal;
        }
        Optional<Candidate> buff = usable.stream()
            .filter(candidate -> candidate.role() == Role.SELF && !isHeal(candidate.spellId()))
            .filter(candidate -> !recentlyUsedBuffs.contains(candidate.spellId()))
            .min(preference);
        if (buff.isPresent()) return buff;
        if (mode != Mode.FULL) return Optional.empty();
        return usable.stream()
            .filter(candidate -> candidate.role() == Role.ATTACK)
            .filter(candidate -> distanceToTarget <= candidate.range())
            .min(preference);
    }

    /**
     * Whether the candidate changes blocks under these settings: its own flag or the server's
     * {@code blockAlteringSpells} list, unless the server listed it in {@code trustedSpells}.
     */
    static boolean blockAltering(Candidate candidate, Settings settings) {
        if (listed(candidate.spellId(), settings.blockAlteringSpells())) return true;
        if (trusted(candidate.spellId(), settings.trustedSpells())) return false;
        return candidate.blockAltering();
    }

    /**
     * Trusted as harmless to blocks: the exact spell id or its namespace, or for an Ars recipe
     * every block-altering glyph in it trusted one by one (trusting Break does not trust Explosion).
     */
    static boolean trusted(String spellId, Set<String> ids) {
        if (ids.isEmpty()) return false;
        String id = spellId.toLowerCase(Locale.ROOT);
        if (ids.contains(id) || ids.contains(namespace(id) + ":*")) return true;
        if (!id.startsWith(ARS + ":")) return false;
        List<String> altering = List.of(id.substring(id.indexOf('/') + 1).split("\\+")).stream()
            .map(MagicSpellPolicy::path)
            .filter(ARS_BLOCK_ALTERING::contains)
            .toList();
        return !altering.isEmpty() && altering.stream().allMatch(glyph -> ids.contains(ARS + ":" + glyph));
    }

    /** Matches a spell id, or for Ars Nouveau any glyph id (such as {@code ars_nouveau:glyph_explosion}) it contains. */
    static boolean blacklisted(String spellId, Set<String> blacklist) {
        return listed(spellId, blacklist);
    }

    /**
     * True when {@code ids} names the spell: its exact id, {@code namespace:*}, or for Ars
     * Nouveau any glyph id (such as {@code ars_nouveau:glyph_explosion}) it contains.
     */
    static boolean listed(String spellId, Set<String> ids) {
        if (ids.isEmpty()) return false;
        String id = spellId.toLowerCase(Locale.ROOT);
        if (ids.contains(id) || ids.contains(namespace(id) + ":*")) return true;
        if (!id.startsWith(ARS + ":")) return false;
        String recipe = id.substring(id.indexOf('/') + 1);
        List<String> glyphs = List.of(recipe.split("\\+"));
        return ids.stream().anyMatch(entry -> entry.startsWith(ARS + ":") && glyphs.contains(path(entry)));
    }

    static Set<String> normalizeIds(Collection<String> ids) {
        return ids.stream()
            .filter(id -> id != null && !id.isBlank())
            .map(id -> id.trim().toLowerCase(Locale.ROOT))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    static String namespace(String id) {
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(0, colon).toLowerCase(Locale.ROOT) : "minecraft";
    }

    static boolean isHeal(String spellId) {
        String path = path(spellId);
        return path.contains("heal") || path.equals("cloud_of_regeneration") || path.equals("blessing_of_life");
    }

    private static boolean isArsAugment(String path) {
        return switch (path) {
            case "glyph_amplify", "glyph_dampen", "glyph_extend_time", "glyph_duration_down", "glyph_aoe",
                "glyph_pierce", "glyph_split", "glyph_accelerate", "glyph_decelerate", "glyph_sensitive",
                "glyph_randomize", "glyph_extract", "glyph_fortune", "glyph_delay" -> true;
            default -> false;
        };
    }

    static String path(String id) {
        int colon = id.indexOf(':');
        return (colon >= 0 ? id.substring(colon + 1) : id).toLowerCase(Locale.ROOT);
    }

    /** Spell id used for an Ars Nouveau book slot, for logs, blacklists and the protocol. */
    public static String arsSpellId(int bookSlot, List<String> glyphIds) {
        return ARS + ":slot" + bookSlot + "/" + String.join("+", glyphIds.stream().map(MagicSpellPolicy::path).toList());
    }
}
