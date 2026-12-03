package io.github.wuhanhao456.wayfellow.forge.machine;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Last-resort layer: builds the block entity's own server-side menu for a FakePlayer and
 * works on its machine slots, the way a player would with the GUI open.
 *
 * <p>Only block entities that provide their menu are used, so plain crafting stations (whose
 * menus return their grid to the player on close) are never touched. Slot roles come from
 * the menu: result slots and slots that refuse their own item are outputs. The menu is closed
 * after every operation and never sent to a client.
 */
final class MenuMachineProvider implements MachineAccess.Provider {
    static final String ID = "gui-menu";
    private static final GameProfile FALLBACK_PROFILE =
        new GameProfile(UUID.fromString("6f0b0b0e-3c7d-4a51-9c7b-5f8a7b2d1c11"), "[WayfellowCompanion]");

    @Override
    public Optional<MachineAccess> open(ServerLevel level, BlockPos position, @Nullable Direction side) {
        return open(level, position, side, null);
    }

    @Override
    public Optional<MachineAccess> open(ServerLevel level, BlockPos position, @Nullable Direction side, @Nullable ServerPlayer actor) {
        if (!level.isLoaded(position)) return Optional.empty();
        BlockEntity blockEntity = level.getBlockEntity(position);
        if (!(blockEntity instanceof MenuProvider)) return Optional.empty();
        GameProfile profile = actor == null ? FALLBACK_PROFILE : actor.getGameProfile();
        Access access = new Access(level, position, profile);
        return access.withMenu(menu -> !access.machineSlots(menu).isEmpty()) ? Optional.of(access) : Optional.empty();
    }

    private static final class Access implements MachineAccess {
        private final ServerLevel level;
        private final BlockPos position;
        private final GameProfile profile;

        private Access(ServerLevel level, BlockPos position, GameProfile profile) {
            this.level = level;
            this.position = position.immutable();
            this.profile = profile;
        }

        @Override
        public String providerId() {
            return ID;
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
            List<SlotView> views = new ArrayList<>();
            withMenu(menu -> {
                FakePlayer player = player();
                int index = 0;
                for (Slot slot : machineSlots(menu)) views.add(new SlotView(index++, slot.getItem().copy(), role(slot, player)));
                return true;
            });
            return views;
        }

        @Override
        public ItemStack extract(Predicate<ItemStack> filter, int maxCount, boolean simulate) {
            ItemStack[] collected = {ItemStack.EMPTY};
            withMenu(menu -> {
                FakePlayer player = player();
                for (int pass = 0; pass <= 1 && collected[0].getCount() < maxCount; pass++) {
                    for (Slot slot : machineSlots(menu)) {
                        if (collected[0].getCount() >= maxCount) break;
                        if (MachineSlotPolicy.extractionPass(role(slot, player)) != pass) continue;
                        ItemStack present = slot.getItem();
                        if (present.isEmpty() || !filter.test(present) || !slot.mayPickup(player)) continue;
                        if (!collected[0].isEmpty() && !ItemStack.isSameItemSameComponents(collected[0], present)) continue;
                        int amount = Math.min(present.getCount(), maxCount - collected[0].getCount());
                        ItemStack taken;
                        if (simulate) {
                            taken = present.copyWithCount(amount);
                        } else {
                            taken = slot.remove(amount);
                            if (!taken.isEmpty()) slot.onTake(player, taken.copy());
                        }
                        if (taken.isEmpty()) continue;
                        if (collected[0].isEmpty()) collected[0] = taken.copy();
                        else collected[0].grow(taken.getCount());
                    }
                }
                return true;
            });
            return collected[0];
        }

        @Override
        public ItemStack insert(ItemStack stack, boolean simulate) {
            ItemStack[] remainder = {stack.copy()};
            withMenu(menu -> {
                FakePlayer player = player();
                for (int pass = 0; pass <= 1 && !remainder[0].isEmpty(); pass++) {
                    for (Slot slot : machineSlots(menu)) {
                        if (remainder[0].isEmpty()) break;
                        if (!slot.mayPlace(remainder[0])) continue;
                        if (MachineSlotPolicy.insertionPass(insertRole(slot, player)) != pass) continue;
                        if (simulate) {
                            ItemStack present = slot.getItem();
                            int limit = slot.getMaxStackSize(remainder[0]);
                            int room = present.isEmpty()
                                ? limit
                                : ItemStack.isSameItemSameComponents(present, remainder[0]) ? limit - present.getCount() : 0;
                            if (room > 0) remainder[0] = remainder[0].copyWithCount(Math.max(0, remainder[0].getCount() - room));
                        } else {
                            remainder[0] = slot.safeInsert(remainder[0]);
                        }
                    }
                }
                return true;
            });
            return remainder[0];
        }

        private FakePlayer player() {
            FakePlayer player = FakePlayerFactory.get(level, profile);
            player.setPos(position.getX() + 0.5D, position.getY() + 1.0D, position.getZ() + 0.5D);
            return player;
        }

        /** Builds the menu, runs {@code action}, then closes it. Returns false when no menu could be built. */
        private boolean withMenu(java.util.function.Function<AbstractContainerMenu, Boolean> action) {
            BlockEntity blockEntity = level.getBlockEntity(position);
            if (!(blockEntity instanceof MenuProvider provider)) return false;
            FakePlayer player = player();
            AbstractContainerMenu menu;
            try {
                menu = provider.createMenu(Integer.MAX_VALUE, player.getInventory(), player);
            } catch (RuntimeException incompatible) {
                return false;
            }
            if (menu == null) return false;
            try {
                return Boolean.TRUE.equals(action.apply(menu));
            } finally {
                menu.removed(player);
                // Nothing the menu returned on close may stay in the shared FakePlayer inventory.
                player.getInventory().clearContent();
                BlockState state = level.getBlockState(position);
                level.sendBlockUpdated(position, state, state, 3);
                blockEntity.setChanged();
            }
        }

        private List<Slot> machineSlots(AbstractContainerMenu menu) {
            List<Slot> slots = new ArrayList<>();
            for (Slot slot : menu.slots) {
                if (slot.container instanceof Inventory) continue;
                if (!slot.isActive()) continue;
                slots.add(slot);
            }
            return slots;
        }

        private static SlotRole role(Slot slot, FakePlayer player) {
            if (MachineSlotPolicy.isResultSlotClass(slot.getClass().getSimpleName())) return SlotRole.OUTPUT;
            ItemStack present = slot.getItem();
            return MachineSlotPolicy.classify(!present.isEmpty(), slot.mayPickup(player), !present.isEmpty() && slot.mayPlace(present));
        }

        private static SlotRole insertRole(Slot slot, FakePlayer player) {
            if (MachineSlotPolicy.isResultSlotClass(slot.getClass().getSimpleName())) return SlotRole.OUTPUT;
            return slot.getItem().isEmpty() ? SlotRole.INPUT : role(slot, player);
        }
    }
}
