package io.github.wuhanhao456.wayfellow.forge.machine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Immersive Engineering adapter (IE 12 on NeoForge 1.21.1), no IE classes needed.
 *
 * <p>IE multiblocks (crusher, metal press, arc furnace, coke oven, ...) expose item handlers
 * only on their input and output port blocks, not on the block the player looks at. This
 * provider walks the connected blocks of the same multiblock (same block type, bounded) and
 * gathers the handlers of every port, so the companion can feed and empty the machine from
 * any of its blocks. Products a multiblock pushes into the world are collected by the
 * {@code machine-collect} task around the machine.
 */
final class ImmersiveEngineeringMachineProvider implements MachineAccess.Provider {
    static final String ID = "immersiveengineering";
    private static final String NAMESPACE = "immersiveengineering";
    /** The arc furnace and excavator are the largest IE multiblocks (about 5x5x5 and 3x3x7). */
    static final int MAX_PARTS = 160;

    @Override
    public Optional<MachineAccess> open(ServerLevel level, BlockPos position, @Nullable Direction side) {
        if (!level.isLoaded(position)) return Optional.empty();
        Block block = level.getBlockState(position).getBlock();
        if (!NAMESPACE.equals(BuiltInRegistries.BLOCK.getKey(block).getNamespace())) return Optional.empty();
        BlockEntity blockEntity = level.getBlockEntity(position);
        if (blockEntity == null || !isMultiblockPart(block, blockEntity)) return Optional.empty();

        List<HandlerMachineAccess.Endpoint> endpoints = new ArrayList<>();
        List<BlockPos> ports = new ArrayList<>();
        for (BlockPos part : sameInstance(level, position, connectedParts(level, position, block))) {
            List<HandlerMachineAccess.Endpoint> found = CapabilityMachineProvider.endpoints(level, part, null);
            if (found.isEmpty()) continue;
            endpoints.addAll(found);
            ports.add(part);
        }
        if (endpoints.isEmpty()) return Optional.empty();
        ports.add(0, position);
        return Optional.of(new HandlerMachineAccess(ID, level, position, endpoints, ports));
    }

    private static boolean isMultiblockPart(Block block, BlockEntity blockEntity) {
        String blockClass = block.getClass().getName().toLowerCase(java.util.Locale.ROOT);
        String entityClass = blockEntity.getClass().getName().toLowerCase(java.util.Locale.ROOT);
        return blockClass.contains("multiblock") || entityClass.contains("multiblock");
    }

    /**
     * Two machines of the same type that touch form one connected component. IE 12 gives every
     * multiblock instance exactly one master block entity ({@code MultiblockBlockEntityMaster});
     * when the component holds several masters, keep only the parts closest to the master the
     * clicked block belongs to. Without recognisable masters the whole component is used.
     */
    static List<BlockPos> sameInstance(ServerLevel level, BlockPos start, List<BlockPos> parts) {
        List<BlockPos> masters = new ArrayList<>();
        for (BlockPos part : parts) {
            BlockEntity blockEntity = level.getBlockEntity(part);
            if (blockEntity != null && blockEntity.getClass().getSimpleName().contains("Master")) masters.add(part);
        }
        return MachineSlotPolicy.partsOfInstance(start, parts, masters);
    }

    private static List<BlockPos> connectedParts(ServerLevel level, BlockPos start, Block block) {
        List<BlockPos> parts = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        queue.add(start.immutable());
        seen.add(start.immutable());
        while (!queue.isEmpty() && parts.size() < MAX_PARTS) {
            BlockPos current = queue.poll();
            parts.add(current);
            for (Direction direction : Direction.values()) {
                BlockPos next = current.relative(direction);
                if (seen.contains(next) || !level.isLoaded(next)) continue;
                seen.add(next);
                if (level.getBlockState(next).getBlock() == block) queue.add(next);
            }
        }
        return parts;
    }
}
