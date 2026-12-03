package io.github.wuhanhao456.wayfellow.forge.storage;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.Container;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

/**
 * Storage blocks the companion may store into and take from: vanilla-style containers, plus
 * Sophisticated Storage chests, barrels, shulker boxes and placed Sophisticated Backpacks.
 */
public final class StorageContainers {
    private StorageContainers() {
    }

    /** The block's inventory as a {@link Container}, or null when it is not item storage. */
    public static @Nullable Container of(Level level, BlockPos position, @Nullable BlockEntity entity) {
        if (entity == null || entity instanceof AbstractFurnaceBlockEntity) return null;
        if (SophisticatedStorage.isStorageBlock(entity)) {
            return SophisticatedStorage.wrapper(entity)
                .flatMap(SophisticatedStorage::inventory)
                .map(handler -> (Container) new ItemHandlerContainer(handler, level, position, entity::setChanged))
                .orElse(null);
        }
        return entity instanceof Container container ? container : null;
    }

    /** True for chests, barrels, shulker boxes and Sophisticated storages: the blocks used as home storage. */
    public static boolean isHomeStorage(Level level, BlockPos position, @Nullable BlockEntity entity) {
        if (entity == null || entity instanceof AbstractFurnaceBlockEntity) return false;
        if (SophisticatedStorage.isStorageBlock(entity)) return true;
        if (!(entity instanceof Container)) return false;
        String id = BuiltInRegistries.BLOCK.getKey(level.getBlockState(position).getBlock()).toString();
        return id.endsWith("chest") || id.endsWith("barrel") || id.endsWith("shulker_box");
    }

    /** True when the companion must use the storage's own sort instead of rewriting its slots. */
    public static boolean managesOwnLayout(Container container) {
        return container instanceof ItemHandlerContainer;
    }
}
