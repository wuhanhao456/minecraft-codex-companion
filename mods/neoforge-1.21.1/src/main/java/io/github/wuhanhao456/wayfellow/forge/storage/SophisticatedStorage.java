package io.github.wuhanhao456.wayfellow.forge.storage;

import io.github.wuhanhao456.wayfellow.forge.machine.Reflect;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Sophisticated Storage and Sophisticated Backpacks (1.21.1), called reflectively.
 *
 * <p>The companion works on the same inventory a player's GUI shows ({@code getInventoryHandler}),
 * so memory slots, filters, stack upgrades and "locked" storages behave as they do for a player
 * moving items by hand. Upgrades are only read, never changed.
 */
public final class SophisticatedStorage {
    public static final String STORAGE_MOD = "sophisticatedstorage";
    public static final String BACKPACKS_MOD = "sophisticatedbackpacks";
    private static final String WRAPPER = "net.p3pp3rf1y.sophisticatedcore.api.IStorageWrapper";
    private static final String STORAGE_BLOCK_ENTITY = "net.p3pp3rf1y.sophisticatedstorage.block.StorageBlockEntity";
    private static final String TANK_BLOCK_ENTITY = "net.p3pp3rf1y.sophisticatedstorage.block.TankBlockEntity";
    private static final String BACKPACK_BLOCK_ENTITY = "net.p3pp3rf1y.sophisticatedbackpacks.backpack.BackpackBlockEntity";
    private static final String BACKPACK_ITEM = "net.p3pp3rf1y.sophisticatedbackpacks.backpack.BackpackItem";
    private static final String BACKPACK_WRAPPER = "net.p3pp3rf1y.sophisticatedbackpacks.backpack.wrapper.BackpackWrapper";

    private SophisticatedStorage() {
    }

    public static boolean anyLoaded() {
        ModList mods = ModList.get();
        return mods != null && (mods.isLoaded(STORAGE_MOD) || mods.isLoaded(BACKPACKS_MOD));
    }

    /** A Sophisticated chest, barrel, shulker box or placed backpack (not tanks, controllers or I/O blocks). */
    public static boolean isStorageBlock(@Nullable BlockEntity entity) {
        if (Reflect.isInstance(TANK_BLOCK_ENTITY, entity)) return false;
        if (Reflect.isInstance(BACKPACK_BLOCK_ENTITY, entity)) return true;
        if (!Reflect.isInstance(STORAGE_BLOCK_ENTITY, entity)) return false;
        // A double chest keeps its inventory in the main half; the other half is skipped so it is counted once.
        return !Boolean.FALSE.equals(Reflect.callOptional(entity, "isMainChest").orElse(null));
    }

    public static boolean isBackpack(ItemStack stack) {
        return !stack.isEmpty() && Reflect.isInstance(BACKPACK_ITEM, stack.getItem());
    }

    /** The storage wrapper behind a Sophisticated block entity. */
    public static Optional<Object> wrapper(@Nullable BlockEntity entity) {
        if (entity == null) return Optional.empty();
        String getter = Reflect.isInstance(STORAGE_BLOCK_ENTITY, entity) ? "getStorageWrapper"
            : Reflect.isInstance(BACKPACK_BLOCK_ENTITY, entity) ? "getBackpackWrapper" : null;
        return getter == null ? Optional.empty() : Reflect.callOptional(entity, getter);
    }

    /** The storage wrapper of a backpack item; the backpack keeps its contents in world data by UUID. */
    public static Optional<Object> wrapper(ItemStack backpack) {
        if (!isBackpack(backpack)) return Optional.empty();
        return Reflect.type(BACKPACK_WRAPPER).flatMap(type -> {
            try {
                return Optional.ofNullable(Reflect.callStatic(type, "fromStack", backpack));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return Optional.empty();
            }
        });
    }

    /** The inventory a player sees when opening the storage. */
    public static Optional<IItemHandler> inventory(Object wrapper) {
        return wrapperCall(wrapper, "getInventoryHandler")
            .filter(IItemHandler.class::isInstance)
            .map(IItemHandler.class::cast);
    }

    /** Installed upgrade item ids, in slot order. */
    public static List<String> upgrades(Object wrapper) {
        List<String> upgrades = new ArrayList<>();
        wrapperCall(wrapper, "getUpgradeHandler")
            .filter(IItemHandler.class::isInstance)
            .map(IItemHandler.class::cast)
            .ifPresent(handler -> {
                for (int slot = 0; slot < handler.getSlots(); slot++) {
                    ItemStack stack = handler.getStackInSlot(slot);
                    if (!stack.isEmpty()) upgrades.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
                }
            });
        return upgrades;
    }

    public static int upgradeSlots(Object wrapper) {
        return wrapperCall(wrapper, "getUpgradeHandler")
            .filter(IItemHandler.class::isInstance)
            .map(handler -> ((IItemHandler) handler).getSlots())
            .orElse(0);
    }

    public static String sortBy(Object wrapper) {
        return wrapperCall(wrapper, "getSortBy").map(value -> value.toString().toLowerCase(java.util.Locale.ROOT)).orElse("");
    }

    /** Runs the storage's own sort, the same as the sort button in its GUI. */
    public static boolean sort(Object wrapper) {
        return Reflect.type(WRAPPER).map(type -> {
            try {
                Reflect.call(type, wrapper, "sort");
                return true;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return false;
            }
        }).orElse(false);
    }

    /** One-line Chinese summary: slots used, stack multiplier, sort order and upgrades. */
    public static String describe(Object wrapper) {
        List<String> parts = new ArrayList<>();
        inventory(wrapper).ifPresent(handler -> {
            int used = 0;
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                if (!handler.getStackInSlot(slot).isEmpty()) used++;
            }
            parts.add("格子 " + used + "/" + handler.getSlots());
            if (handler.getSlots() > 0) parts.add("每格上限 " + handler.getSlotLimit(0));
        });
        String sort = sortBy(wrapper);
        if (!sort.isBlank()) parts.add("排序 " + sort);
        List<String> upgrades = upgrades(wrapper);
        int slots = upgradeSlots(wrapper);
        parts.add("升级 " + upgrades.size() + "/" + slots + (upgrades.isEmpty() ? "" : "：" + String.join("，", upgrades)));
        return String.join("；", parts);
    }

    private static Optional<Object> wrapperCall(Object wrapper, String name) {
        return Reflect.type(WRAPPER).flatMap(type -> {
            try {
                return Optional.ofNullable(Reflect.call(type, wrapper, name));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return Optional.empty();
            }
        });
    }
}
