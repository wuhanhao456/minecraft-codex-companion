package io.github.wuhanhao456.wayfellow.forge.machine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Create adapter (Create 6.x on NeoForge 1.21.1), reflection only.
 *
 * <p>Create exposes most of its blocks through the item-handler capability already (depot,
 * belt segment, saw, mechanical crafter), so the generic layer covers them. This adapter only
 * splits the machines whose capability merges inputs and outputs into one handler, so the
 * companion takes products without emptying the ingredients:
 * <ul>
 *   <li>basin: {@code inputInventory} / {@code outputInventory};</li>
 *   <li>millstone: {@code inputInv} / {@code outputInv}.</li>
 * </ul>
 * Products that Create drops into the world (crushing wheels, encased fans) are picked up by
 * the {@code machine-collect} task around the machine, not by this provider.
 */
final class CreateMachineProvider implements MachineAccess.Provider {
    static final String ID = "create";

    private record Layout(String blockEntityClass, String inputField, String outputField) {
    }

    private static final List<Layout> LAYOUTS = List.of(
        new Layout("BasinBlockEntity", "inputInventory", "outputInventory"),
        new Layout("MillstoneBlockEntity", "inputInv", "outputInv")
    );

    @Override
    public Optional<MachineAccess> open(ServerLevel level, BlockPos position, @Nullable Direction side) {
        if (!level.isLoaded(position)) return Optional.empty();
        BlockEntity blockEntity = level.getBlockEntity(position);
        if (blockEntity == null || !blockEntity.getClass().getName().startsWith("com.simibubi.create.")) return Optional.empty();
        for (Layout layout : LAYOUTS) {
            if (!Reflect.hasClassNamed(blockEntity, layout.blockEntityClass())) continue;
            List<HandlerMachineAccess.Endpoint> endpoints = new ArrayList<>();
            Reflect.field(blockEntity, layout.outputField())
                .filter(IItemHandler.class::isInstance)
                .ifPresent(handler -> endpoints.add(new HandlerMachineAccess.Endpoint((IItemHandler) handler, MachineAccess.SlotRole.OUTPUT)));
            Reflect.field(blockEntity, layout.inputField())
                .filter(IItemHandler.class::isInstance)
                .ifPresent(handler -> endpoints.add(new HandlerMachineAccess.Endpoint((IItemHandler) handler, MachineAccess.SlotRole.INPUT)));
            if (endpoints.size() == 2) {
                return Optional.of(new HandlerMachineAccess(ID, level, position, endpoints));
            }
        }
        return Optional.empty();
    }
}
