package io.github.wuhanhao456.wayfellow.forge.storage;

import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;

import java.util.HashMap;
import java.util.Map;

/**
 * A vanilla {@link Container} view of a storage that only exposes an {@link IItemHandler},
 * such as a Sophisticated chest or barrel, so the companion's store, retrieve and provisioning
 * code can use it.
 *
 * <p>Every change goes through the handler's own insert and extract, so filters, memory slots
 * and stack upgrades apply. {@link #getItem} returns a copy; a caller that changes that copy in
 * place must call {@link #setItem} or {@link #setChanged} afterwards, which writes the
 * difference back. Items the handler refuses are dropped at the block, never deleted.
 * New code should prefer {@link #insert} and {@link #extract}.
 */
public final class ItemHandlerContainer implements Container {
    private final IItemHandler handler;
    private final Level level;
    private final BlockPos position;
    private final Runnable changed;
    private final Map<Integer, View> views = new HashMap<>();

    private record View(ItemStack snapshot, ItemStack live) {
    }

    public ItemHandlerContainer(IItemHandler handler, Level level, BlockPos position, Runnable changed) {
        this.handler = handler;
        this.level = level;
        this.position = position.immutable();
        this.changed = changed;
    }

    public IItemHandler handler() {
        return handler;
    }

    /** Inserts up to {@code count} of {@code stack} wherever it fits; returns how many were accepted. */
    public int insert(ItemStack stack, int count) {
        if (stack.isEmpty() || count <= 0) return 0;
        flushAll();
        ItemStack leftover = ItemHandlerHelper.insertItemStacked(handler, stack.copyWithCount(count), false);
        changed.run();
        return count - leftover.getCount();
    }

    /** Takes up to {@code count} items from {@code slot}. */
    public ItemStack extract(int slot, int count) {
        if (count <= 0) return ItemStack.EMPTY;
        flushAll();
        ItemStack taken = handler.extractItem(slot, count, false);
        changed.run();
        return taken;
    }

    /** Puts back items taken with {@link #extract} that did not fit elsewhere. */
    public void giveBack(ItemStack stack) {
        if (stack.isEmpty()) return;
        ItemStack leftover = ItemHandlerHelper.insertItemStacked(handler, stack, false);
        if (!leftover.isEmpty()) Block.popResource(level, position, leftover);
        changed.run();
    }

    /**
     * True when some slot can take more items. Stack upgrades raise the per-slot limit above a
     * normal stack, so this uses the handler's slot limit instead of the item's stack size.
     */
    public boolean hasSpace() {
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (stack.isEmpty()) return true;
            int limit = stack.getMaxStackSize() <= 1 ? 1 : Math.max(stack.getMaxStackSize(), handler.getSlotLimit(slot));
            if (stack.getCount() < limit) return true;
        }
        return false;
    }

    @Override
    public int getContainerSize() {
        return handler.getSlots();
    }

    @Override
    public boolean isEmpty() {
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            if (!getItem(slot).isEmpty()) return false;
        }
        return true;
    }

    @Override
    public ItemStack getItem(int slot) {
        if (slot < 0 || slot >= handler.getSlots()) return ItemStack.EMPTY;
        View view = views.get(slot);
        if (view == null) {
            ItemStack current = handler.getStackInSlot(slot).copy();
            view = new View(current.copy(), current);
            views.put(slot, view);
        }
        return view.live();
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        return extract(slot, amount);
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        flush(slot);
        return extract(slot, handler.getStackInSlot(slot).getCount());
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        if (slot < 0 || slot >= handler.getSlots()) return;
        views.remove(slot);
        apply(slot, stack);
        changed.run();
    }

    @Override
    public boolean canPlaceItem(int slot, ItemStack stack) {
        if (stack.isEmpty() || !handler.isItemValid(slot, stack)) return false;
        return handler.insertItem(slot, stack.copyWithCount(1), true).isEmpty();
    }

    @Override
    public void setChanged() {
        flushAll();
        changed.run();
    }

    @Override
    public boolean stillValid(Player player) {
        return true;
    }

    @Override
    public void clearContent() {
        // Not supported: a storage view never deletes its contents in bulk.
    }

    private void flushAll() {
        if (views.isEmpty()) return;
        for (Integer slot : views.keySet().toArray(Integer[]::new)) flush(slot);
    }

    private void flush(int slot) {
        View view = views.remove(slot);
        if (view == null || ItemStack.matches(view.snapshot(), view.live())) return;
        apply(slot, view.live());
    }

    /** Makes {@code slot} hold {@code desired} using only insert and extract. */
    private void apply(int slot, ItemStack desired) {
        ItemStack current = handler.getStackInSlot(slot);
        if (!current.isEmpty() && ItemStack.isSameItemSameComponents(current, desired)) {
            int difference = desired.getCount() - current.getCount();
            if (difference > 0) spill(handler.insertItem(slot, desired.copyWithCount(difference), false));
            else if (difference < 0) handler.extractItem(slot, -difference, false);
            return;
        }
        // The caller already holds whatever was in the slot (it read it before replacing it).
        for (int guard = 0; guard < 64 && !handler.getStackInSlot(slot).isEmpty(); guard++) {
            if (handler.extractItem(slot, handler.getStackInSlot(slot).getCount(), false).isEmpty()) break;
        }
        if (desired.isEmpty()) return;
        ItemStack leftover = handler.insertItem(slot, desired.copy(), false);
        if (!leftover.isEmpty()) leftover = ItemHandlerHelper.insertItemStacked(handler, leftover, false);
        spill(leftover);
    }

    private void spill(ItemStack leftover) {
        if (!leftover.isEmpty()) Block.popResource(level, position, leftover);
    }
}
