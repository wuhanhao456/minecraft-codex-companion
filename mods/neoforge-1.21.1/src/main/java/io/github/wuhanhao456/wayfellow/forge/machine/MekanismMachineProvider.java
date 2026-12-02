package io.github.wuhanhao456.wayfellow.forge.machine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Mekanism adapter (Mekanism 10.7 on NeoForge 1.21.1), reflection only.
 *
 * <p>Works on {@code IMekanismInventory#getInventorySlots(null)} with
 * {@code AutomationType.MANUAL}, i.e. the same access a player has in the machine GUI, so it
 * neither depends on nor changes the player's side configuration. Slot roles come from the
 * slot class ({@code OutputInventorySlot}, {@code InputInventorySlot}, ...). Fluids are read
 * through the generic tank view; chemical tanks are not reported yet.
 */
final class MekanismMachineProvider implements MachineAccess.Provider {
    static final String ID = "mekanism";
    private static final String INVENTORY = "mekanism.api.inventory.IMekanismInventory";
    private static final String SLOT = "mekanism.api.inventory.IInventorySlot";

    @Override
    public Optional<MachineAccess> open(ServerLevel level, BlockPos position, @Nullable Direction side) {
        if (!level.isLoaded(position)) return Optional.empty();
        BlockEntity blockEntity = level.getBlockEntity(position);
        if (!Reflect.isInstance(INVENTORY, blockEntity)) return Optional.empty();
        Object action = Reflect.enumConstant("mekanism.api.Action", "EXECUTE");
        Object simulateAction = Reflect.enumConstant("mekanism.api.Action", "SIMULATE");
        Object manual = Reflect.enumConstant("mekanism.api.AutomationType", "MANUAL");
        Optional<Class<?>> inventoryType = Reflect.type(INVENTORY);
        Optional<Class<?>> slotType = Reflect.type(SLOT);
        if (action == null || simulateAction == null || manual == null || inventoryType.isEmpty() || slotType.isEmpty()) {
            return Optional.empty();
        }
        try {
            Object hasInventory = Reflect.call(inventoryType.get(), blockEntity, "hasInventory");
            if (Boolean.FALSE.equals(hasInventory)) return Optional.empty();
            Object slots = Reflect.call(inventoryType.get(), blockEntity, "getInventorySlots", (Object) null);
            if (!(slots instanceof List<?> list) || list.isEmpty()) return Optional.empty();
            return Optional.of(new Access(level, position, blockEntity, List.copyOf(list), slotType.get(), action, simulateAction, manual));
        } catch (ReflectiveOperationException | RuntimeException incompatible) {
            return Optional.empty();
        }
    }

    private static final class Access implements MachineAccess {
        private final ServerLevel level;
        private final BlockPos position;
        private final BlockEntity blockEntity;
        private final List<?> slots;
        private final Class<?> slotType;
        private final Object execute;
        private final Object simulate;
        private final Object manual;

        private Access(
            ServerLevel level,
            BlockPos position,
            BlockEntity blockEntity,
            List<?> slots,
            Class<?> slotType,
            Object execute,
            Object simulate,
            Object manual
        ) {
            this.level = level;
            this.position = position.immutable();
            this.blockEntity = blockEntity;
            this.slots = slots;
            this.slotType = slotType;
            this.execute = execute;
            this.simulate = simulate;
            this.manual = manual;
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
            for (int index = 0; index < slots.size(); index++) {
                Object slot = slots.get(index);
                views.add(new SlotView(index, stack(slot).copy(), role(slot)));
            }
            return views;
        }

        @Override
        public ItemStack extract(Predicate<ItemStack> filter, int maxCount, boolean simulateOnly) {
            ItemStack collected = ItemStack.EMPTY;
            for (int pass = 0; pass <= 1 && collected.getCount() < maxCount; pass++) {
                for (Object slot : slots) {
                    if (collected.getCount() >= maxCount) break;
                    if (MachineSlotPolicy.extractionPass(role(slot)) != pass) continue;
                    ItemStack present = stack(slot);
                    if (present.isEmpty() || !filter.test(present)) continue;
                    if (!collected.isEmpty() && !ItemStack.isSameItemSameComponents(collected, present)) continue;
                    ItemStack taken = invokeStack(slot, "extractItem", maxCount - collected.getCount(), simulateOnly ? simulate : execute, manual);
                    if (taken.isEmpty()) continue;
                    if (collected.isEmpty()) collected = taken.copy();
                    else collected.grow(taken.getCount());
                }
            }
            if (!simulateOnly && !collected.isEmpty()) blockEntity.setChanged();
            return collected;
        }

        @Override
        public ItemStack insert(ItemStack stack, boolean simulateOnly) {
            ItemStack remainder = stack.copy();
            for (int pass = 0; pass <= 1 && !remainder.isEmpty(); pass++) {
                for (Object slot : slots) {
                    if (remainder.isEmpty()) break;
                    if (MachineSlotPolicy.insertionPass(role(slot)) != pass) continue;
                    ItemStack result = invokeStack(slot, "insertItem", remainder, simulateOnly ? simulate : execute, manual);
                    remainder = result;
                }
            }
            if (!simulateOnly && remainder.getCount() != stack.getCount()) blockEntity.setChanged();
            return remainder;
        }

        @Override
        public Optional<MachineStatus> status() {
            double progress = Reflect.callOptional(blockEntity, "getScaledProgress")
                .filter(Number.class::isInstance)
                .map(value -> ((Number) value).doubleValue())
                .orElse(-1.0D);
            boolean working = Reflect.callOptional(blockEntity, "getActive")
                .map(Boolean.TRUE::equals)
                .orElse(false);
            IEnergyStorage energy = level.getCapability(Capabilities.EnergyStorage.BLOCK, position, null);
            long stored = energy == null ? -1 : energy.getEnergyStored();
            long capacity = energy == null ? -1 : energy.getMaxEnergyStored();
            return Optional.of(new MachineStatus(working, progress, stored, capacity));
        }

        @Override
        public List<TankView> tanks() {
            return new HandlerMachineAccess(ID, level, position, List.of()).tanks();
        }

        private SlotRole role(Object slot) {
            return MachineSlotPolicy.mekanismRole(slot.getClass().getSimpleName());
        }

        private ItemStack stack(Object slot) {
            try {
                Object value = Reflect.call(slotType, slot, "getStack");
                return value instanceof ItemStack stack ? stack : ItemStack.EMPTY;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                return ItemStack.EMPTY;
            }
        }

        private ItemStack invokeStack(Object slot, String method, Object first, Object action, Object automation) {
            try {
                Object value = Reflect.call(slotType, slot, method, first, action, automation);
                if (value instanceof ItemStack stack) return stack;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Fall through: an extraction yields nothing, an insertion keeps the full stack.
            }
            return "insertItem".equals(method) && first instanceof ItemStack original ? original : ItemStack.EMPTY;
        }
    }
}
