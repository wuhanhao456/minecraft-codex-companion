package io.github.wuhanhao456.wayfellow.forge.machine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Generic layer: any block exposing NeoForge's item-handler capability.
 *
 * <p>Without a side it uses the unsided handler when the block offers one; otherwise it
 * collects every face, because machines with side configuration (Mekanism, many tech mods)
 * only allow extraction through the faces the player configured as outputs.
 */
public final class CapabilityMachineProvider implements MachineAccess.Provider {
    public static final String ID = "neoforge:item_handler";

    @Override
    public Optional<MachineAccess> open(ServerLevel level, BlockPos position, @Nullable Direction side) {
        List<HandlerMachineAccess.Endpoint> endpoints = endpoints(level, position, side);
        return endpoints.isEmpty()
            ? Optional.empty()
            : Optional.of(new HandlerMachineAccess(ID, level, position, endpoints));
    }

    static List<HandlerMachineAccess.Endpoint> endpoints(ServerLevel level, BlockPos position, @Nullable Direction side) {
        if (!level.isLoaded(position)) return List.of();
        List<HandlerMachineAccess.Endpoint> endpoints = new ArrayList<>();
        if (side != null) {
            IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, position, side);
            if (handler != null) endpoints.add(new HandlerMachineAccess.Endpoint(handler, null));
            return endpoints;
        }
        IItemHandler unsided = level.getCapability(Capabilities.ItemHandler.BLOCK, position, null);
        if (unsided != null) endpoints.add(new HandlerMachineAccess.Endpoint(unsided, null));
        for (Direction direction : Direction.values()) {
            IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, position, direction);
            if (handler != null && handler != unsided) endpoints.add(new HandlerMachineAccess.Endpoint(handler, null));
        }
        return endpoints;
    }
}
