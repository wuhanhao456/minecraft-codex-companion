package cn.codex.minecraftbridge.forge.machine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Generic layer: any block exposing NeoForge's item-handler capability.
 * Most AE2, Mekanism, Create and IE machines expose one, so this already
 * reads and moves their items before a dedicated adapter exists. Slot roles
 * are unknown at this layer; adapters refine them.
 */
final class ItemHandlerMachineAccess implements MachineAccess {
    private final ServerLevel level;
    private final BlockPos position;
    private final IItemHandler handler;

    private ItemHandlerMachineAccess(ServerLevel level, BlockPos position, IItemHandler handler) {
        this.level = level;
        this.position = position.immutable();
        this.handler = handler;
    }

    @Override
    public String providerId() {
        return "neoforge:item_handler";
    }

    @Override
    public ServerLevel level() {
        return level;
    }

    @Override
    public BlockPos position() {
        return position;
    }

    @Override
    public List<SlotView> slots() {
        List<SlotView> slots = new ArrayList<>(handler.getSlots());
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            slots.add(new SlotView(slot, handler.getStackInSlot(slot).copy(), SlotRole.UNKNOWN));
        }
        return slots;
    }

    @Override
    public ItemStack extract(Predicate<ItemStack> filter, int maxCount, boolean simulate) {
        ItemStack collected = ItemStack.EMPTY;
        for (int slot = 0; slot < handler.getSlots() && collected.getCount() < maxCount; slot++) {
            ItemStack present = handler.getStackInSlot(slot);
            if (present.isEmpty() || !filter.test(present)) continue;
            if (!collected.isEmpty() && !ItemStack.isSameItemSameComponents(collected, present)) continue;
            ItemStack taken = handler.extractItem(slot, maxCount - collected.getCount(), simulate);
            if (taken.isEmpty()) continue;
            if (collected.isEmpty()) collected = taken.copy();
            else collected.grow(taken.getCount());
        }
        return collected;
    }

    @Override
    public ItemStack insert(ItemStack stack, boolean simulate) {
        ItemStack remainder = stack.copy();
        for (int slot = 0; slot < handler.getSlots() && !remainder.isEmpty(); slot++) {
            remainder = handler.insertItem(slot, remainder, simulate);
        }
        return remainder;
    }

    static final class Provider implements MachineAccess.Provider {
        @Override
        public Optional<MachineAccess> open(ServerLevel level, BlockPos position, @Nullable Direction side) {
            if (!level.isLoaded(position)) return Optional.empty();
            IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, position, side);
            return handler == null ? Optional.empty() : Optional.of(new ItemHandlerMachineAccess(level, position, handler));
        }
    }
}
