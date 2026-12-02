package io.github.wuhanhao456.wayfellow.forge.equipment;

import io.github.wuhanhao456.wayfellow.forge.machine.Reflect;
import com.google.common.collect.LinkedHashMultimap;
import com.google.common.collect.Multimap;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.items.IItemHandlerModifiable;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Curios API (LGPL) read and written reflectively, so the bridge needs no build dependency on it.
 *
 * <p>The companion entity gets its own Curios slots from {@code data/wayfellow/curios/entities};
 * Curios then ticks those items on the NPC and applies their attribute modifiers to it like it
 * does for a player. Everything here degrades to "no slots" when Curios is missing or its API moved.
 */
public final class CuriosBridge {
    public static final String MOD_ID = "curios";
    /** Curios' catch-all slot type, which accepts any accessory. */
    public static final String GENERIC_SLOT = "curio";
    private static final String API = "top.theillusivec4.curios.api.";

    /** One item worn in a Curios slot. */
    public record Worn(String slot, int index, ItemStack stack) {
    }

    private static volatile @Nullable Api api;
    private static volatile boolean resolved;

    private record Api(
        Class<?> curiosApi,
        Class<?> itemHandler,
        Class<?> stacksHandler,
        Constructor<?> slotContext
    ) {
    }

    private CuriosBridge() {
    }

    public static boolean available() {
        return api() != null;
    }

    private static @Nullable Api api() {
        if (resolved) return api;
        synchronized (CuriosBridge.class) {
            if (resolved) return api;
            try {
                ModList mods = ModList.get();
                if (mods != null && mods.isLoaded(MOD_ID)) {
                    Class<?> curiosApi = Reflect.type(API + "CuriosApi").orElse(null);
                    Class<?> itemHandler = Reflect.type(API + "type.capability.ICuriosItemHandler").orElse(null);
                    Class<?> stacksHandler = Reflect.type(API + "type.inventory.ICurioStacksHandler").orElse(null);
                    Class<?> context = Reflect.type(API + "SlotContext").orElse(null);
                    if (curiosApi != null && itemHandler != null && stacksHandler != null && context != null) {
                        api = new Api(curiosApi, itemHandler, stacksHandler,
                            context.getConstructor(String.class, LivingEntity.class, int.class, boolean.class, boolean.class));
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                api = null;
            }
            resolved = true;
            return api;
        }
    }

    /** The entity's Curios slots by identifier (only the functional, non-cosmetic stacks). */
    public static Map<String, IItemHandlerModifiable> slots(LivingEntity entity) {
        Api curios = api();
        Map<String, IItemHandlerModifiable> result = new LinkedHashMap<>();
        if (curios == null) return result;
        try {
            Object inventory = Reflect.callStatic(curios.curiosApi(), "getCuriosInventory", entity);
            if (!(inventory instanceof Optional<?> optional) || optional.isEmpty()) return result;
            Object map = Reflect.call(curios.itemHandler(), optional.get(), "getCurios");
            if (!(map instanceof Map<?, ?> handlers)) return result;
            IItemHandlerModifiable generic = null;
            for (Map.Entry<?, ?> entry : handlers.entrySet()) {
                if (!(entry.getKey() instanceof String id) || entry.getValue() == null) continue;
                Object stacks = Reflect.call(curios.stacksHandler(), entry.getValue(), "getStacks");
                if (!(stacks instanceof IItemHandlerModifiable handler)) continue;
                if (GENERIC_SLOT.equals(id)) generic = handler;
                else result.put(id, handler);
            }
            // The catch-all slot comes last, so a ring goes to the ring slot as it would for a player.
            if (generic != null) result.put(GENERIC_SLOT, generic);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // Curios changed its API: the entity is treated as having no slots.
        }
        return result;
    }

    /** Non-empty items in the entity's active Curios slots. */
    public static List<Worn> worn(LivingEntity entity) {
        List<Worn> worn = new ArrayList<>();
        Api curios = api();
        if (curios == null) return worn;
        Map<String, NonNullList<Boolean>> active = activeStates(curios, entity);
        slots(entity).forEach((id, handler) -> {
            NonNullList<Boolean> states = active.get(id);
            for (int index = 0; index < handler.getSlots(); index++) {
                ItemStack stack = handler.getStackInSlot(index);
                if (stack.isEmpty()) continue;
                if (states != null && states.size() > index && !states.get(index)) continue;
                worn.add(new Worn(id, index, stack));
            }
        });
        return worn;
    }

    private static Map<String, NonNullList<Boolean>> activeStates(Api curios, LivingEntity entity) {
        Map<String, NonNullList<Boolean>> result = new LinkedHashMap<>();
        try {
            Object inventory = Reflect.callStatic(curios.curiosApi(), "getCuriosInventory", entity);
            if (!(inventory instanceof Optional<?> optional) || optional.isEmpty()) return result;
            Object map = Reflect.call(curios.itemHandler(), optional.get(), "getCurios");
            if (!(map instanceof Map<?, ?> handlers)) return result;
            for (Map.Entry<?, ?> entry : handlers.entrySet()) {
                if (!(entry.getKey() instanceof String id) || entry.getValue() == null) continue;
                Object states = Reflect.call(curios.stacksHandler(), entry.getValue(), "getActiveStates");
                if (states instanceof NonNullList<?> list && !list.isEmpty() && list.get(0) instanceof Boolean) {
                    @SuppressWarnings("unchecked")
                    NonNullList<Boolean> booleans = (NonNullList<Boolean>) list;
                    result.put(id, booleans);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // Older Curios without active states: every slot counts as active.
        }
        return result;
    }

    /**
     * Attribute modifiers {@code stack} grants when worn in {@code slot}/{@code index} by
     * {@code wearer}, the same map Curios applies on equip (item component, {@code ICurio} and
     * {@code CurioAttributeModifierEvent}). Slot-size modifiers are left out.
     */
    public static Multimap<Holder<Attribute>, AttributeModifier> modifiers(LivingEntity wearer, String slot, int index, ItemStack stack) {
        Multimap<Holder<Attribute>, AttributeModifier> result = LinkedHashMultimap.create();
        Api curios = api();
        if (curios == null || stack.isEmpty()) return result;
        try {
            Object context = curios.slotContext().newInstance(slot, wearer, index, false, true);
            Object id = Reflect.callStatic(curios.curiosApi(), "getSlotId", context);
            if (!(id instanceof ResourceLocation location)) return result;
            Object map = Reflect.callStatic(curios.curiosApi(), "getAttributeModifiers", context, location, stack);
            if (!(map instanceof Multimap<?, ?> modifiers)) return result;
            for (Map.Entry<?, ?> entry : modifiers.entries()) {
                if (!(entry.getKey() instanceof Holder<?> holder) || !(entry.getValue() instanceof AttributeModifier modifier)) continue;
                if (!(holder.value() instanceof Attribute) || Reflect.hasClassNamed(holder.value(), "SlotAttribute")) continue;
                @SuppressWarnings("unchecked")
                Holder<Attribute> attribute = (Holder<Attribute>) holder;
                result.put(attribute, modifier);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // An item whose modifiers cannot be computed simply grants none here.
        }
        return result;
    }

    /** True when Curios would accept {@code stack} in that slot of {@code entity} (validators, tags, canEquip, events). */
    public static boolean accepts(LivingEntity entity, String slot, int index, ItemStack stack) {
        IItemHandlerModifiable handler = slots(entity).get(slot);
        if (handler == null || index < 0 || index >= handler.getSlots()) return false;
        try {
            return handler.isItemValid(index, stack);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** True when Curios lets the item in that slot be taken out (curses and mods can forbid it). */
    public static boolean removable(LivingEntity entity, String slot, int index) {
        IItemHandlerModifiable handler = slots(entity).get(slot);
        if (handler == null || index < 0 || index >= handler.getSlots()) return false;
        ItemStack present = handler.getStackInSlot(index);
        if (present.isEmpty()) return false;
        try {
            return handler.extractItem(index, present.getCount(), true).getCount() == present.getCount();
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }
}
