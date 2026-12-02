package io.github.wuhanhao456.wayfellow.forge.magic;

import io.github.wuhanhao456.wayfellow.forge.WayfellowNpcEntity;
import io.github.wuhanhao456.wayfellow.forge.machine.Reflect;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.util.FakePlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Iron's Spells 'n Spellbooks 1.21.1 (3.x), called reflectively.
 *
 * <p>Attack spells go through {@code AbstractSpell.attemptInitiateCast} and {@code castSpell}
 * with the companion's FakePlayer, exactly the server path a player's cast key takes: mana,
 * cooldowns, {@code SpellPreCastEvent}/{@code SpellOnCastEvent} and the mod's own checks apply.
 * The FakePlayer is not in the level's player list, so this adapter advances its cast,
 * cooldowns and mana regeneration the way the mod's {@code MagicManager} does for players.
 * Self spells are cast by the NPC with {@code CastSource.MOB}, paid from the same mana pool.
 */
final class IronsSpellsAdapter implements MagicAdapter {
    private static final String PKG = "io.redspace.ironsspellbooks.";
    private static final int CONTINUOUS_INTERVAL = 10;
    private static final int MANA_REGEN_TICKS = 10;
    private static final String SLOT_ID = "mainhand";

    private final Class<?> magicData = require(PKG + "api.magic.MagicData");
    private final Class<?> spellType = require(PKG + "api.spells.AbstractSpell");
    private final Class<?> containerType = require(PKG + "api.spells.ISpellContainer");
    private final Class<?> slotType = require(PKG + "api.spells.SpellSlot");
    private final Class<?> registry = require(PKG + "api.registry.SpellRegistry");
    private final Class<?> manager = require(PKG + "capabilities.magic.MagicManager");
    private final Class<?> cooldownsType = require(PKG + "capabilities.magic.PlayerCooldowns");
    private final Class<?> recastsType = require(PKG + "capabilities.magic.PlayerRecasts");
    private final Class<?> castSourceType = require(PKG + "api.spells.CastSource");
    private final @Nullable Class<?> helper = Reflect.type(PKG + "api.magic.MagicHelper").orElse(null);

    private enum Path { PLAYER, NPC }

    private record State(Path path, Object spell, int level, Object source) {
    }

    IronsSpellsAdapter() {
        // Fails fast (and the adapter is skipped) when the core API moved.
        enumConstant("CastSource", "SPELLBOOK");
    }

    @Override
    public String modId() {
        return MagicSpellPolicy.IRONS;
    }

    @Override
    public String label() {
        return "铁魔法";
    }

    @Override
    public List<KnownSpell> spells(CompanionMagic magic) {
        WayfellowNpcEntity npc = magic.npc();
        FakePlayer caster = magic.caster();
        Object casterData = data(caster);
        List<KnownSpell> spells = new ArrayList<>();
        boolean griefing = spellGriefing();
        for (int slot = 0; slot < WayfellowNpcEntity.INVENTORY_SIZE; slot++) {
            ItemStack stack = npc.inventory().getStackInSlot(slot);
            if (stack.isEmpty() || !Boolean.TRUE.equals(staticCall(containerType, "isSpellContainer", stack))) continue;
            Object container = staticCall(containerType, "get", stack);
            if (container == null) continue;
            boolean scroll = Reflect.isInstance(PKG + "api.item.IScroll", stack.getItem());
            boolean book = Reflect.isInstance(PKG + "api.item.ISpellbook", stack.getItem());
            String source = scroll ? "SCROLL" : book ? "SPELLBOOK" : "SWORD";
            Object active = call(containerType, container, "getActiveSpells");
            if (!(active instanceof List<?> list)) continue;
            for (Object entry : list) {
                Object spell = call(slotType, entry, "getSpell");
                Object levelValue = call(slotType, entry, "getLevel");
                Object index = call(slotType, entry, "index");
                if (spell == null || !(levelValue instanceof Integer level)) continue;
                String id = String.valueOf(call(spellType, spell, "getSpellId"));
                if (id.endsWith(":none") || Boolean.FALSE.equals(call(spellType, spell, "isEnabled"))) continue;
                Object cost = call(spellType, spell, "getManaCost", level);
                Object cooldowns = call(magicData, casterData, "getPlayerCooldowns");
                boolean onCooldown = !scroll && Boolean.TRUE.equals(call(cooldownsType, cooldowns, "isOnCooldown", spell));
                String name = String.valueOf(call(spellType, spell, "getSpellName"));
                spells.add(new KnownSpell(
                    modId(), id, name, level, slot, index instanceof Integer value ? value : 0, scroll,
                    MagicSpellPolicy.ironsRole(id), MagicSpellPolicy.ironsBlockAltering(id, griefing),
                    scroll ? 0.0D : cost instanceof Number number ? number.doubleValue() : 0.0D,
                    onCooldown, MagicSpellPolicy.ironsRange(id), source));
            }
        }
        return spells;
    }

    /** Iron's own {@code spellGriefing} server option: fire and explosion spells may then damage terrain. */
    private boolean spellGriefing() {
        try {
            Object value = Reflect.type(PKG + "config.ServerConfigs")
                .flatMap(type -> {
                    try {
                        return Optional.ofNullable(type.getField("SPELL_GREIFING").get(null));
                    } catch (ReflectiveOperationException | RuntimeException error) {
                        return Optional.empty();
                    }
                })
                .map(config -> {
                    try {
                        return config.getClass().getMethod("get").invoke(config);
                    } catch (ReflectiveOperationException | RuntimeException error) {
                        return null;
                    }
                })
                .orElse(null);
            // Unknown means "might grief": the spell then needs the server's block-altering permission.
            return !(value instanceof Boolean enabled) || enabled;
        } catch (RuntimeException | LinkageError error) {
            return true;
        }
    }

    @Override
    public Mana mana(CompanionMagic magic) {
        FakePlayer caster = magic.caster();
        Object mana = call(magicData, data(caster), "getMana");
        double max = attribute("max_mana").map(caster::getAttributeValue).orElse(100.0D);
        return new Mana(mana instanceof Number number ? number.doubleValue() : 0.0D, max);
    }

    @Override
    public Optional<String> begin(CompanionMagic magic, KnownSpell known, Aim aim) {
        Object spell = staticCall(registry, "getSpell", known.spellId());
        if (spell == null) return Optional.of("找不到法术 " + known.spellId());
        ServerLevel level = magic.level();
        ItemStack carrier = magic.npc().inventory().getStackInSlot(known.inventorySlot());
        Object source = enumConstant("CastSource", known.source());
        if (known.role() == MagicSpellPolicy.Role.SELF) return beginAsNpc(magic, known, spell, source, aim);

        FakePlayer caster = magic.prepareCaster(carrier, aim);
        Object levelFor = call(spellType, spell, "getLevelFor", known.level(), caster);
        int spellLevel = levelFor instanceof Integer value ? value : known.level();
        Object casterData = data(caster);
        if (Boolean.TRUE.equals(call(magicData, casterData, "isCasting"))) {
            call(magicData, casterData, "resetCastingState");
        }
        Object started = magic.resolving(() -> call(spellType, spell, "attemptInitiateCast",
            ItemStack.EMPTY, spellLevel, level, caster, source, Boolean.TRUE, SLOT_ID));
        if (!Boolean.TRUE.equals(started)) {
            return Optional.of(known.displayName() + " 未能施放（法力、冷却、需先学会或没有可用目标）");
        }
        magic.adapterState = new State(Path.PLAYER, spell, spellLevel, source);
        return Optional.empty();
    }

    private Optional<String> beginAsNpc(CompanionMagic magic, KnownSpell known, Object spell, Object source, Aim aim) {
        WayfellowNpcEntity npc = magic.npc();
        ServerLevel level = magic.level();
        FakePlayer caster = magic.caster();
        Object casterData = data(caster);
        Object npcData = data(npc);
        magic.faceNpc(aim);
        boolean paysMana = !magic.creative() && !known.scroll();
        double mana = paysMana ? number(call(magicData, casterData, "getMana")) : 0.0D;
        if (paysMana && mana < known.manaCost()) return Optional.of("法力不足");
        boolean ready = Boolean.TRUE.equals(magic.resolving(() ->
            call(spellType, spell, "checkPreCastConditions", level, known.level(), npc, npcData)));
        if (!ready) return Optional.of(known.displayName() + " 当前没有可作用的目标");
        // Charge mana only once the spell can actually start.
        if (paysMana) call(magicData, casterData, "setMana", (float) (mana - known.manaCost()));
        Object castTime = call(spellType, spell, "getEffectiveCastTime", known.level(), npc);
        Object mob = enumConstant("CastSource", "MOB");
        call(magicData, npcData, "initiateCast", spell, known.level(), castTime instanceof Integer value ? value : 0, mob, SLOT_ID);
        magic.resolving(() -> call(spellType, spell, "onServerPreCast", level, known.level(), npc, npcData));
        if (!known.scroll()) {
            Object cooldown = staticCall(manager, "getEffectiveSpellCooldown", spell, caster, source);
            Object cooldowns = call(magicData, casterData, "getPlayerCooldowns");
            if (cooldown instanceof Integer ticks && ticks > 0) call(cooldownsType, cooldowns, "addCooldown", spell, ticks);
        }
        magic.adapterState = new State(Path.NPC, spell, known.level(), mob);
        return Optional.empty();
    }

    @Override
    public boolean tickCast(CompanionMagic magic, KnownSpell known, Aim aim) {
        if (!(magic.adapterState instanceof State state)) return false;
        ServerLevel level = magic.level();
        Object spell = state.spell();
        int spellLevel = state.level();
        String castType = String.valueOf(call(spellType, spell, "getCastType"));
        if (state.path() == Path.NPC) {
            WayfellowNpcEntity npc = magic.npc();
            Object data = data(npc);
            if (!Boolean.TRUE.equals(call(magicData, data, "isCasting"))) return false;
            magic.faceNpc(aim);
            call(magicData, data, "handleCastDuration");
            int remaining = integer(call(magicData, data, "getCastDurationRemaining"));
            magic.resolving(() -> {
                if (Boolean.TRUE.equals(call(magicData, data, "isCasting"))) {
                    call(spellType, spell, "onServerCastTick", level, spellLevel, npc, data);
                }
                if (remaining <= 0) {
                    if (!"CONTINUOUS".equals(castType)) {
                        call(spellType, spell, "onCast", level, spellLevel, npc, state.source(), data);
                    }
                    call(spellType, spell, "onServerCastComplete", level, spellLevel, npc, data, Boolean.FALSE);
                } else if ("CONTINUOUS".equals(castType) && (remaining + 1) % CONTINUOUS_INTERVAL == 0) {
                    call(spellType, spell, "onCast", level, spellLevel, npc, state.source(), data);
                }
            });
            return Boolean.TRUE.equals(call(magicData, data, "isCasting"));
        }

        ItemStack carrier = magic.npc().inventory().getStackInSlot(known.inventorySlot());
        FakePlayer caster = magic.prepareCaster(carrier, aim);
        Object data = data(caster);
        if (!Boolean.TRUE.equals(call(magicData, data, "isCasting"))) return false;
        int remaining = integer(call(magicData, data, "getCastDurationRemaining"));
        Object source = call(magicData, data, "getCastSource");
        magic.resolving(() -> {
            if ("LONG".equals(castType) || "INSTANT".equals(castType)) {
                if (remaining <= 0) {
                    call(spellType, spell, "castSpell", level, spellLevel, caster, source, Boolean.TRUE);
                    call(spellType, spell, "onServerCastComplete", level, spellLevel, caster, data, Boolean.FALSE);
                }
            } else if ("CONTINUOUS".equals(castType) && remaining % CONTINUOUS_INTERVAL == 0) {
                double mana = number(call(magicData, data, "getMana"));
                double cost = number(call(spellType, spell, "getManaCost", spellLevel));
                boolean consumes = Boolean.TRUE.equals(call(castSourceType, source, "consumesMana"));
                if (remaining <= 0 || consumes && mana - cost * 2 < 0) {
                    call(spellType, spell, "castSpell", level, spellLevel, caster, source, Boolean.TRUE);
                    call(spellType, spell, "onServerCastComplete", level, spellLevel, caster, data, Boolean.FALSE);
                } else {
                    call(spellType, spell, "castSpell", level, spellLevel, caster, source, Boolean.FALSE);
                }
            }
            call(magicData, data, "handleCastDuration");
            if (Boolean.TRUE.equals(call(magicData, data, "isCasting"))) {
                call(spellType, spell, "onServerCastTick", level, spellLevel, caster, data);
            }
        });
        return Boolean.TRUE.equals(call(magicData, data, "isCasting"));
    }

    @Override
    public void cancel(CompanionMagic magic) {
        if (!(magic.adapterState instanceof State state)) return;
        LivingEntity entity = state.path() == Path.NPC ? magic.npc() : magic.caster();
        Object data = data(entity);
        if (Boolean.TRUE.equals(call(magicData, data, "isCasting"))) {
            magic.resolving(() -> call(spellType, state.spell(), "onServerCastComplete",
                magic.level(), state.level(), entity, data, Boolean.TRUE));
        }
    }

    @Override
    public void tickResources(CompanionMagic magic, long gameTime) {
        FakePlayer caster = magic.caster();
        Object data = data(caster);
        call(cooldownsType, call(magicData, data, "getPlayerCooldowns"), "tick", 1);
        call(recastsType, call(magicData, data, "getPlayerRecasts"), "tick", 2);
        if (gameTime % MANA_REGEN_TICKS != 0 || helper == null) return;
        Object instance = staticField(helper, "MAGIC_MANAGER");
        if (instance != null && manager.isInstance(instance)) call(manager, instance, "regenPlayerMana", caster, data);
    }

    @Override
    public void save(FakePlayer caster, CompoundTag tag) {
        Object data = data(caster);
        tag.putFloat("IronsMana", (float) number(call(magicData, data, "getMana")));
        // Remaining spell cooldowns survive reloads and caster replacement (dimension travel).
        Object cooldowns = call(magicData, data, "getPlayerCooldowns");
        if (cooldowns != null && call(cooldownsType, cooldowns, "saveNBTData") instanceof ListTag list) {
            tag.put("IronsCooldowns", list);
        }
    }

    @Override
    public void restore(FakePlayer caster, CompoundTag tag) {
        Object data = data(caster);
        if (tag.contains("IronsMana")) call(magicData, data, "setMana", tag.getFloat("IronsMana"));
        if (tag.contains("IronsCooldowns", Tag.TAG_LIST)) {
            Object cooldowns = call(magicData, data, "getPlayerCooldowns");
            if (cooldowns != null) call(cooldownsType, cooldowns, "loadNBTData", tag.getList("IronsCooldowns", Tag.TAG_COMPOUND));
        }
    }

    // ---------------------------------------------------------------- reflection helpers

    private Object data(LivingEntity entity) {
        Object value = staticCall(magicData, "getPlayerMagicData", entity);
        if (value == null) throw new IllegalStateException("Iron's Spells MagicData unavailable");
        return value;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Optional<Holder<Attribute>> attribute(String path) {
        return BuiltInRegistries.ATTRIBUTE.getHolder(ResourceLocation.fromNamespaceAndPath(MagicSpellPolicy.IRONS, path))
            .map(holder -> (Holder<Attribute>) (Holder) holder);
    }

    private static Class<?> require(String name) {
        return Reflect.type(name).orElseThrow(() -> new IllegalStateException("missing " + name));
    }

    private static Object enumConstant(String simpleName, String constant) {
        Object value = Reflect.enumConstant(PKG + "api.spells." + simpleName, constant);
        if (value == null) throw new IllegalStateException("missing " + simpleName + "." + constant);
        return value;
    }

    private static @Nullable Object staticField(Class<?> owner, String name) {
        try {
            return owner.getField(name).get(null);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    static @Nullable Object call(Class<?> owner, @Nullable Object target, String name, Object... args) {
        if (target == null) return null;
        try {
            return Reflect.call(owner, target, name, args);
        } catch (java.lang.reflect.InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException(cause);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    static @Nullable Object staticCall(Class<?> owner, String name, Object... args) {
        try {
            return Reflect.callStatic(owner, name, args);
        } catch (java.lang.reflect.InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException(cause);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static double number(@Nullable Object value) {
        return value instanceof Number number ? number.doubleValue() : 0.0D;
    }

    private static int integer(@Nullable Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }
}
