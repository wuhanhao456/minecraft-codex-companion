package io.github.wuhanhao456.wayfellow.forge.equipment;

import io.github.wuhanhao456.wayfellow.forge.WayfellowNpcEntity;
import io.github.wuhanhao456.wayfellow.forge.machine.Reflect;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandlerModifiable;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What the companion wears beyond vanilla armor: its Curios slots and, for Iron's Spells, the
 * spellbook it carries.
 *
 * <p>A player casts Iron's spells from the book in their {@code spellbook} Curios slot, and that
 * book's bonuses (spell power, max mana, cooldown reduction...) apply while it is worn. The
 * companion casts from books in its inventory instead, so the book it is casting from (or, when
 * idle, the first book it carries) counts as worn in a virtual {@code spellbook} slot.
 */
public final class CompanionEquipment {
    public static final String SPELLBOOK_SLOT = "spellbook";
    private static final String IRONS_SPELLBOOK = "io.redspace.ironsspellbooks.api.item.ISpellbook";

    private CompanionEquipment() {
    }

    public static boolean isSpellbook(ItemStack stack) {
        return !stack.isEmpty() && Reflect.isInstance(IRONS_SPELLBOOK, stack.getItem());
    }

    /**
     * The Iron's spellbook that counts as worn: {@code casting} when it is a spellbook, else the
     * first spellbook in the main hand, off hand or backpack. Empty when the NPC already wears a
     * book in a real {@code spellbook} Curios slot or carries none.
     */
    public static ItemStack wornSpellbook(WayfellowNpcEntity npc, @Nullable ItemStack casting) {
        for (CuriosBridge.Worn worn : CuriosBridge.worn(npc)) {
            if (SPELLBOOK_SLOT.equals(worn.slot())) return ItemStack.EMPTY;
        }
        if (casting != null && isSpellbook(casting)) return casting;
        int[] order = new int[WayfellowNpcEntity.BACKPACK_SIZE + 2];
        order[0] = WayfellowNpcEntity.MAIN_HAND_SLOT;
        order[1] = WayfellowNpcEntity.OFF_HAND_SLOT;
        for (int slot = 0; slot < WayfellowNpcEntity.BACKPACK_SIZE; slot++) order[slot + 2] = slot;
        for (int slot : order) {
            ItemStack stack = npc.inventory().getStackInSlot(slot);
            if (isSpellbook(stack)) return stack;
        }
        return ItemStack.EMPTY;
    }

    /** The companion's Curios items plus the virtual spellbook slot. */
    public static List<CuriosBridge.Worn> worn(WayfellowNpcEntity npc, @Nullable ItemStack casting) {
        List<CuriosBridge.Worn> worn = new ArrayList<>(CuriosBridge.worn(npc));
        ItemStack book = wornSpellbook(npc, casting);
        if (!book.isEmpty()) worn.add(new CuriosBridge.Worn(SPELLBOOK_SLOT, 0, book));
        return worn;
    }

    /**
     * Puts copies of {@code worn} into {@code target}'s matching Curios slots and empties the rest,
     * so mods that look at what a caster wears (Iron's affinity rings, Ars Nouveau discount rings
     * and foci) see the companion's accessories. Only changed slots are written.
     */
    public static void copyCurios(List<CuriosBridge.Worn> worn, LivingEntity target) {
        Map<String, IItemHandlerModifiable> slots = CuriosBridge.slots(target);
        Map<String, ItemStack[]> wanted = new java.util.LinkedHashMap<>();
        slots.forEach((id, handler) -> {
            ItemStack[] stacks = new ItemStack[handler.getSlots()];
            java.util.Arrays.fill(stacks, ItemStack.EMPTY);
            wanted.put(id, stacks);
        });
        List<CuriosBridge.Worn> homeless = new ArrayList<>();
        for (CuriosBridge.Worn item : worn) {
            ItemStack[] stacks = wanted.get(item.slot());
            if (stacks != null && item.index() < stacks.length && stacks[item.index()].isEmpty()) stacks[item.index()] = item.stack();
            else homeless.add(item);
        }
        // Accessories in a slot the target lacks (the NPC's catch-all slot, extra slots) go into any free slot that takes them.
        for (CuriosBridge.Worn item : homeless) {
            placing:
            for (Map.Entry<String, ItemStack[]> entry : wanted.entrySet()) {
                ItemStack[] stacks = entry.getValue();
                for (int index = 0; index < stacks.length; index++) {
                    if (stacks[index].isEmpty() && CuriosBridge.accepts(target, entry.getKey(), index, item.stack())) {
                        stacks[index] = item.stack();
                        break placing;
                    }
                }
            }
        }
        slots.forEach((id, handler) -> {
            ItemStack[] stacks = wanted.get(id);
            for (int index = 0; index < stacks.length; index++) {
                try {
                    if (!ItemStack.matches(handler.getStackInSlot(index), stacks[index])) handler.setStackInSlot(index, stacks[index].copy());
                } catch (RuntimeException | LinkageError ignored) {
                    // A slot that refuses the copy only loses the "worn item" checks, not the attributes.
                }
            }
        });
    }

    /**
     * Transient attribute modifiers copied onto an entity; remembers what it added so it removes
     * exactly those and never a modifier the entity got elsewhere.
     */
    public static final class Mirror {
        private record Applied(Holder<Attribute> attribute, ResourceLocation id) {
        }

        private final List<Applied> applied = new ArrayList<>();

        public void clear(LivingEntity entity) {
            for (Applied entry : applied) {
                AttributeInstance instance = entity.getAttribute(entry.attribute());
                if (instance != null) instance.removeModifier(entry.id());
            }
            applied.clear();
        }

        /** Adds {@code modifier} unless the entity lacks the attribute or already has a modifier with that id. */
        public void add(LivingEntity entity, Holder<Attribute> attribute, AttributeModifier modifier) {
            AttributeInstance instance = entity.getAttribute(attribute);
            if (instance == null || instance.hasModifier(modifier.id())) return;
            instance.addTransientModifier(modifier);
            applied.add(new Applied(attribute, modifier.id()));
        }

        /** Adds the Curios modifiers of every item in {@code worn}, computed for {@code wearer}. */
        public void addCurios(LivingEntity wearer, List<CuriosBridge.Worn> worn) {
            for (CuriosBridge.Worn item : worn) {
                CuriosBridge.modifiers(wearer, item.slot(), item.index(), item.stack())
                    .forEach((attribute, modifier) -> add(wearer, attribute, modifier));
            }
        }

        public boolean isEmpty() {
            return applied.isEmpty();
        }
    }
}
