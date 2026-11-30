package cn.codex.minecraftbridge.forge.machine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Server-side view of one modded or vanilla machine for the companion NPC.
 *
 * <p>This is the extension point for AE2, Mekanism, Create and Immersive
 * Engineering adapters. Providers are tried in {@link MachineAccessRegistry}
 * order: explicit mod adapters first, then the generic NeoForge capability
 * provider. A GUI/FakePlayer fallback can be added as a last provider.
 */
public interface MachineAccess {
    /** Provider id that produced this view, for snapshots and diagnostics (for example {@code neoforge:item_handler}). */
    String providerId();

    ServerLevel level();

    BlockPos position();

    /** Snapshot of the item slots the provider exposes, in provider order. */
    List<SlotView> slots();

    /**
     * Extracts up to {@code maxCount} items matching {@code filter} from output-like slots.
     * With {@code simulate} the machine is not changed.
     */
    ItemStack extract(Predicate<ItemStack> filter, int maxCount, boolean simulate);

    /** Inserts {@code stack} into input-like slots and returns the remainder. */
    ItemStack insert(ItemStack stack, boolean simulate);

    /** Machine progress and energy when the provider knows them. */
    default Optional<MachineStatus> status() {
        return Optional.empty();
    }

    record SlotView(int index, ItemStack stack, SlotRole role) {
    }

    enum SlotRole {
        INPUT,
        OUTPUT,
        INPUT_OUTPUT,
        UNKNOWN
    }

    record MachineStatus(boolean working, double progress, long energyStored, long energyCapacity) {
    }

    /** Creates a {@link MachineAccess} for a block position, or returns empty when the provider does not apply. */
    @FunctionalInterface
    interface Provider {
        Optional<MachineAccess> open(ServerLevel level, BlockPos position, @Nullable Direction side);
    }
}
