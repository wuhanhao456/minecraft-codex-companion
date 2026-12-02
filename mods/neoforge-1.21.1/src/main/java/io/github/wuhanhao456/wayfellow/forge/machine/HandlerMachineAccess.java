package io.github.wuhanhao456.wayfellow.forge.machine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Machine view over one or more NeoForge item handlers.
 *
 * <p>Used by the generic capability layer (one handler per exposed face) and by adapters that
 * know which handler holds inputs and which holds outputs (Create basin, IE multiblock ports).
 * Slot roles come from the adapter when known, otherwise from {@link MachineSlotPolicy}.
 */
public class HandlerMachineAccess implements MachineAccess {
    /** One item handler plus the role an adapter assigned to all of its slots, if any. */
    public record Endpoint(IItemHandler handler, @Nullable SlotRole fixedRole) {
    }

    private final String providerId;
    private final ServerLevel level;
    private final BlockPos position;
    private final List<Endpoint> endpoints;
    private final List<BlockPos> probePositions;

    public HandlerMachineAccess(String providerId, ServerLevel level, BlockPos position, List<Endpoint> endpoints) {
        this(providerId, level, position, endpoints, List.of(position));
    }

    public HandlerMachineAccess(
        String providerId,
        ServerLevel level,
        BlockPos position,
        List<Endpoint> endpoints,
        List<BlockPos> probePositions
    ) {
        this.providerId = providerId;
        this.level = level;
        this.position = position.immutable();
        this.endpoints = List.copyOf(endpoints);
        this.probePositions = List.copyOf(probePositions);
    }

    @Override
    public String providerId() {
        return providerId;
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
        List<SlotView> slots = new ArrayList<>();
        int index = 0;
        for (Endpoint endpoint : distinctEndpoints()) {
            IItemHandler handler = endpoint.handler();
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                slots.add(new SlotView(index++, handler.getStackInSlot(slot).copy(), role(endpoint, slot)));
            }
        }
        return slots;
    }

    @Override
    public ItemStack extract(Predicate<ItemStack> filter, int maxCount, boolean simulate) {
        ItemStack collected = ItemStack.EMPTY;
        if (maxCount <= 0) return collected;
        for (int pass = 0; pass <= 1 && collected.getCount() < maxCount; pass++) {
            for (Endpoint endpoint : endpoints) {
                IItemHandler handler = endpoint.handler();
                for (int slot = 0; slot < handler.getSlots() && collected.getCount() < maxCount; slot++) {
                    ItemStack present = handler.getStackInSlot(slot);
                    if (present.isEmpty() || !filter.test(present)) continue;
                    if (!collected.isEmpty() && !ItemStack.isSameItemSameComponents(collected, present)) continue;
                    if (MachineSlotPolicy.extractionPass(role(endpoint, slot)) != pass) continue;
                    ItemStack taken = handler.extractItem(slot, maxCount - collected.getCount(), simulate);
                    if (taken.isEmpty()) continue;
                    if (collected.isEmpty()) collected = taken.copy();
                    else collected.grow(taken.getCount());
                }
                // A simulated extraction does not change the slots, so another face of the same
                // inventory would count the same items again.
                if (simulate && !collected.isEmpty()) return collected;
            }
        }
        if (!simulate && !collected.isEmpty()) markChanged();
        return collected;
    }

    @Override
    public ItemStack insert(ItemStack stack, boolean simulate) {
        ItemStack remainder = stack.copy();
        for (int pass = 0; pass <= 1 && !remainder.isEmpty(); pass++) {
            for (Endpoint endpoint : endpoints) {
                IItemHandler handler = endpoint.handler();
                for (int slot = 0; slot < handler.getSlots() && !remainder.isEmpty(); slot++) {
                    SlotRole role = endpoint.fixedRole() != null ? endpoint.fixedRole() : insertRole(handler, slot, remainder);
                    if (MachineSlotPolicy.insertionPass(role) != pass) continue;
                    remainder = handler.insertItem(slot, remainder, simulate);
                }
                if (simulate && remainder.getCount() < stack.getCount()) return remainder;
            }
        }
        if (!simulate && remainder.getCount() != stack.getCount()) markChanged();
        return remainder;
    }

    /** Handlers read from block-entity fields do not always mark the chunk dirty themselves. */
    private void markChanged() {
        net.minecraft.world.level.block.entity.BlockEntity blockEntity = level.getBlockEntity(position);
        if (blockEntity != null) blockEntity.setChanged();
    }

    @Override
    public Optional<MachineStatus> status() {
        IEnergyStorage energy = null;
        for (BlockPos probe : probePositions) {
            energy = firstCapability(probe, Capabilities.EnergyStorage.BLOCK);
            if (energy != null) break;
        }
        if (energy == null) return Optional.empty();
        return Optional.of(new MachineStatus(false, -1.0D, energy.getEnergyStored(), energy.getMaxEnergyStored()));
    }

    @Override
    public List<TankView> tanks() {
        for (BlockPos probe : probePositions) {
            IFluidHandler fluids = firstCapability(probe, Capabilities.FluidHandler.BLOCK);
            if (fluids == null) continue;
            List<TankView> tanks = new ArrayList<>();
            for (int tank = 0; tank < fluids.getTanks(); tank++) {
                FluidStack fluid = fluids.getFluidInTank(tank);
                String id = fluid.isEmpty() ? "minecraft:empty" : BuiltInRegistries.FLUID.getKey(fluid.getFluid()).toString();
                tanks.add(new TankView(id, fluid.getAmount(), fluids.getTankCapacity(tank)));
            }
            return tanks;
        }
        return List.of();
    }

    private <T> @Nullable T firstCapability(BlockPos probe, net.neoforged.neoforge.capabilities.BlockCapability<T, @Nullable Direction> capability) {
        T found = level.getCapability(capability, probe, null);
        if (found != null) return found;
        for (Direction direction : Direction.values()) {
            found = level.getCapability(capability, probe, direction);
            if (found != null) return found;
        }
        return null;
    }

    /** Endpoints with the largest slot count first and duplicate handler objects removed. */
    private List<Endpoint> distinctEndpoints() {
        Set<IItemHandler> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Endpoint> distinct = new ArrayList<>();
        for (Endpoint endpoint : endpoints) {
            if (seen.add(endpoint.handler())) distinct.add(endpoint);
        }
        return distinct;
    }

    static SlotRole role(Endpoint endpoint, int slot) {
        if (endpoint.fixedRole() != null) return endpoint.fixedRole();
        IItemHandler handler = endpoint.handler();
        ItemStack present = handler.getStackInSlot(slot);
        if (present.isEmpty()) return SlotRole.UNKNOWN;
        boolean extractable = !handler.extractItem(slot, 1, true).isEmpty();
        return MachineSlotPolicy.classify(true, extractable, handler.isItemValid(slot, present));
    }

    private static SlotRole insertRole(IItemHandler handler, int slot, ItemStack candidate) {
        ItemStack present = handler.getStackInSlot(slot);
        if (!present.isEmpty()) {
            boolean extractable = !handler.extractItem(slot, 1, true).isEmpty();
            return MachineSlotPolicy.classify(true, extractable, handler.isItemValid(slot, present));
        }
        return handler.isItemValid(slot, candidate) ? SlotRole.INPUT : SlotRole.OUTPUT;
    }
}
