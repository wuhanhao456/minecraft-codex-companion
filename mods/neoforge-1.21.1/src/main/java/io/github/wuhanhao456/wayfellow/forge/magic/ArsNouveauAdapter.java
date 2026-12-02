package io.github.wuhanhao456.wayfellow.forge.magic;

import io.github.wuhanhao456.wayfellow.forge.WayfellowNpcEntity;
import io.github.wuhanhao456.wayfellow.forge.machine.Reflect;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.util.FakePlayer;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static io.github.wuhanhao456.wayfellow.forge.magic.IronsSpellsAdapter.call;
import static io.github.wuhanhao456.wayfellow.forge.magic.IronsSpellsAdapter.staticCall;

/**
 * Ars Nouveau 1.21.1 (5.x), called reflectively.
 *
 * <p>Spells are cast with {@code AbstractCaster.castSpell} by the companion's FakePlayer holding
 * a copy of the NPC's spell book, the same call a player's right click makes: the player's mana
 * capability pays, and Ars's resolver events, validators and fake-player block rules apply.
 * Spells that start with {@code Self} are resolved with the NPC as caster so it receives the
 * effect; their cost is taken from the same FakePlayer mana pool. The FakePlayer never ticks,
 * so this adapter applies Ars's own max-mana and regeneration formulas once per second.
 */
final class ArsNouveauAdapter implements MagicAdapter {
    private static final String PKG = "com.hollingsworth.arsnouveau.";
    private static final Set<String> NOT_CASTABLE = Set.of("ars_nouveau:spell_parchment", "ars_nouveau:scry_caster");
    private static final int REGEN_TICKS = 20;

    private final Class<?> capabilities = require(PKG + "setup.registry.CapabilityRegistry");
    private final Class<?> manaCap = require(PKG + "common.capability.ManaCap");
    private final Class<?> manaUtil = require(PKG + "api.util.ManaUtil");
    private final Class<?> casterRegistry = require(PKG + "api.registry.SpellCasterRegistry");
    private final Class<?> casterType = require(PKG + "api.spell.AbstractCaster");
    private final Class<?> slotMapType = require(PKG + "api.spell.SpellSlotMap");
    private final Class<?> spellType = require(PKG + "api.spell.Spell");
    private final Class<?> partType = require(PKG + "api.spell.AbstractSpellPart");
    private final Class<?> resolverType = require(PKG + "api.spell.SpellResolver");
    private final Constructor<?> contextConstructor;
    private final Constructor<?> livingCasterConstructor;
    private final Constructor<?> entityResolverConstructor;

    ArsNouveauAdapter() {
        try {
            Class<?> context = require(PKG + "api.spell.SpellContext");
            Class<?> wrapped = require(PKG + "api.spell.wrapped_caster.IWrappedCaster");
            contextConstructor = context.getConstructor(Level.class, spellType, LivingEntity.class, wrapped);
            livingCasterConstructor = require(PKG + "api.spell.wrapped_caster.LivingCaster").getConstructor(LivingEntity.class);
            entityResolverConstructor = require(PKG + "api.spell.EntitySpellResolver").getConstructor(context);
        } catch (NoSuchMethodException missing) {
            throw new IllegalStateException(missing);
        }
    }

    @Override
    public String modId() {
        return MagicSpellPolicy.ARS;
    }

    @Override
    public String label() {
        return "新生魔艺";
    }

    @Override
    public List<KnownSpell> spells(CompanionMagic magic) {
        WayfellowNpcEntity npc = magic.npc();
        List<KnownSpell> spells = new ArrayList<>();
        for (int slot = 0; slot < WayfellowNpcEntity.INVENTORY_SIZE; slot++) {
            ItemStack stack = npc.inventory().getStackInSlot(slot);
            if (stack.isEmpty() || NOT_CASTABLE.contains(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString())) continue;
            Object caster = staticCall(casterRegistry, "from", stack);
            if (caster == null) continue;
            Object slots = call(slotMapType, call(casterType, caster, "getSpells"), "slots");
            if (!(slots instanceof Map<?, ?> map)) continue;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof Integer bookSlot) || entry.getValue() == null) continue;
                Object spell = entry.getValue();
                if (Boolean.TRUE.equals(call(spellType, spell, "isEmpty"))
                    || !Boolean.TRUE.equals(call(spellType, spell, "isValid"))) continue;
                List<String> glyphs = glyphs(spell);
                if (glyphs.isEmpty()) continue;
                String id = MagicSpellPolicy.arsSpellId(bookSlot, glyphs);
                Object named = call(casterType, caster, "getSpellName", bookSlot);
                String name = named == null || String.valueOf(named).isBlank()
                    ? "新生魔艺#" + bookSlot
                    : String.valueOf(named);
                Object cost = call(spellType, spell, "getCost");
                spells.add(new KnownSpell(
                    modId(), id, name, Math.max(1, glyphs.size() - 1), slot, bookSlot, false,
                    MagicSpellPolicy.arsRole(glyphs), MagicSpellPolicy.arsBlockAltering(glyphs),
                    cost instanceof Number number ? number.doubleValue() : 0.0D,
                    false, MagicSpellPolicy.arsRange(glyphs), "BOOK"));
            }
        }
        return spells;
    }

    private List<String> glyphs(Object spell) {
        Object parts = call(spellType, spell, "unsafeList");
        List<String> ids = new ArrayList<>();
        if (!(parts instanceof List<?> list)) return ids;
        for (Object part : list) {
            Object id = call(partType, part, "getRegistryName");
            if (id instanceof ResourceLocation location) ids.add(location.toString());
        }
        return ids;
    }

    @Override
    public Mana mana(CompanionMagic magic) {
        Object cap = cap(magic.caster());
        if (cap == null) return Mana.NONE;
        return new Mana(number(call(manaCap, cap, "getCurrentMana")), number(call(manaCap, cap, "getMaxMana")));
    }

    @Override
    public Optional<String> begin(CompanionMagic magic, KnownSpell known, Aim aim) {
        ItemStack book = magic.npc().inventory().getStackInSlot(known.inventorySlot());
        Object caster = staticCall(casterRegistry, "from", book);
        if (caster == null) return Optional.of("法术书已不在原来的格子里");
        Object slots = call(slotMapType, call(casterType, caster, "getSpells"), "slots");
        Object spell = slots instanceof Map<?, ?> map ? map.get(known.bookSlot()) : null;
        if (spell == null) return Optional.of("法术书第 " + known.bookSlot() + " 格没有法术");
        FakePlayer player = magic.prepareCaster(book, aim);
        Object cap = cap(player);
        double before = cap == null ? 0.0D : number(call(manaCap, cap, "getCurrentMana"));
        if (!magic.creative() && before < known.manaCost()) return Optional.of("法力不足");
        ServerLevel level = magic.level();

        if (known.role() == MagicSpellPolicy.Role.SELF) {
            WayfellowNpcEntity npc = magic.npc();
            try {
                Object living = livingCasterConstructor.newInstance(npc);
                Object context = contextConstructor.newInstance(level, spell, npc, living);
                Object resolver = entityResolverConstructor.newInstance(context);
                Object cast = magic.resolving(() -> call(resolverType, resolver, "onCast", book.copy(), level));
                if (!Boolean.TRUE.equals(cast)) return Optional.of(known.displayName() + " 未能生效");
            } catch (ReflectiveOperationException failure) {
                return Optional.of("新生魔艺施法接口不兼容：" + failure.getClass().getSimpleName());
            }
            if (!magic.creative() && cap != null) call(manaCap, cap, "removeMana", known.manaCost());
            return Optional.empty();
        }

        Object result = magic.resolving(() -> call(casterType, caster, "castSpell",
            level, player, InteractionHand.MAIN_HAND, (Component) null, spell));
        boolean consumed = result instanceof InteractionResultHolder<?> holder
            && holder.getResult().consumesAction();
        double after = cap == null ? 0.0D : number(call(manaCap, cap, "getCurrentMana"));
        if (!consumed || !magic.creative() && known.manaCost() > 0 && after >= before) {
            return Optional.of(known.displayName() + " 未能施放（法力不足、无效法术或瞄准了方块实体）");
        }
        return Optional.empty();
    }

    @Override
    public boolean resolvesImmediately() {
        return true;
    }

    @Override
    public boolean tickCast(CompanionMagic magic, KnownSpell spell, Aim aim) {
        // Ars Nouveau resolves the whole spell in castSpell; delayed glyphs run on their own.
        return false;
    }

    @Override
    public void cancel(CompanionMagic magic) {
        // Nothing to cancel: casts resolve immediately.
    }

    @Override
    public void tickResources(CompanionMagic magic, long gameTime) {
        if (gameTime % REGEN_TICKS != 0) return;
        FakePlayer player = magic.caster();
        Object cap = cap(player);
        if (cap == null) return;
        Object max = staticCall(manaUtil, "getMaxMana", player);
        if (max instanceof Integer value) call(manaCap, cap, "setMaxMana", value);
        double current = number(call(manaCap, cap, "getCurrentMana"));
        double ceiling = number(call(manaCap, cap, "getMaxMana"));
        if (current < ceiling) {
            Object regen = staticCall(manaUtil, "getManaRegen", player);
            if (regen instanceof Double perSecond && perSecond > 0) call(manaCap, cap, "addMana", perSecond);
        }
    }

    @Override
    public void save(FakePlayer caster, CompoundTag tag) {
        Object cap = cap(caster);
        if (cap != null) tag.putDouble("ArsMana", number(call(manaCap, cap, "getCurrentMana")));
    }

    @Override
    public void restore(FakePlayer player, CompoundTag tag) {
        if (!tag.contains("ArsMana")) return;
        Object cap = cap(player);
        if (cap == null) return;
        Object max = staticCall(manaUtil, "getMaxMana", player);
        if (max instanceof Integer value) call(manaCap, cap, "setMaxMana", value);
        call(manaCap, cap, "setMana", tag.getDouble("ArsMana"));
    }

    private @Nullable Object cap(LivingEntity entity) {
        return staticCall(capabilities, "getMana", entity);
    }

    private static Class<?> require(String name) {
        return Reflect.type(name).orElseThrow(() -> new IllegalStateException("missing " + name));
    }

    private static double number(@Nullable Object value) {
        return value instanceof Number number ? number.doubleValue() : 0.0D;
    }
}
