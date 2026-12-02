package io.github.wuhanhao456.wayfellow.forge.machine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Server-side view of one modded or vanilla machine for the companion NPC.
 *
 * <p>Providers are tried in {@link MachineAccessRegistry} order:
 * <ol>
 *   <li>mod adapters (AE2, Mekanism, Create, Immersive Engineering), which know slot roles,
 *       networks and multiblock ports;</li>
 *   <li>the generic NeoForge capability provider (item, fluid and energy handlers on any face);</li>
 *   <li>a GUI fallback that builds the block's server-side menu and works on its slots.</li>
 * </ol>
 */
public interface MachineAccess {
    /** Provider id that produced this view, for snapshots and diagnostics (for example {@code neoforge:item_handler}). */
    String providerId();

    ServerLevel level();

    BlockPos position();

    /** Snapshot of the item slots the provider exposes, in provider order. */
    List<SlotView> slots();

    /**
     * Extracts up to {@code maxCount} items matching {@code filter}. Output slots are drained
     * before shared slots; slots classified as pure inputs are never drained.
     * With {@code simulate} the machine is not changed. The result holds one item type.
     */
    ItemStack extract(Predicate<ItemStack> filter, int maxCount, boolean simulate);

    /** Inserts {@code stack} into input-like slots and returns the remainder. */
    ItemStack insert(ItemStack stack, boolean simulate);

    /** Machine progress and energy when the provider knows them. */
    default Optional<MachineStatus> status() {
        return Optional.empty();
    }

    /** Fluid or chemical tanks, read only. */
    default List<TankView> tanks() {
        return List.of();
    }

    /** Present when the machine can craft missing items on request (for example an AE2 network). */
    default Optional<CraftingSupport> crafting() {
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

    /**
     * @param progress 0..1, or a negative value when unknown
     * @param energyStored energy units as reported by the provider, or -1 when unknown
     */
    record MachineStatus(boolean working, double progress, long energyStored, long energyCapacity) {
    }

    record TankView(String contentId, long amount, long capacity) {
    }

    /** Asynchronous crafting on behalf of the companion, polled once per task tick. */
    interface CraftingSupport {
        boolean canCraft(ItemStack prototype);

        CraftRequest request(ItemStack prototype, int count, @Nullable ServerPlayer actor);

        /**
         * Re-attaches to a crafting job for {@code prototype} that an earlier request submitted
         * before the world was saved and reloaded, so it is not ordered a second time.
         */
        default Optional<CraftRequest> resume(ItemStack prototype) {
            return Optional.empty();
        }
    }

    interface CraftRequest {
        CraftState poll();

        /** Human-readable reason when {@link #poll()} returns {@link CraftState#FAILED}. */
        String detail();

        void cancel();
    }

    enum CraftState {
        CALCULATING,
        RUNNING,
        DONE,
        FAILED
    }

    /** Creates a {@link MachineAccess} for a block position, or returns empty when the provider does not apply. */
    @FunctionalInterface
    interface Provider {
        Optional<MachineAccess> open(ServerLevel level, BlockPos position, @Nullable Direction side);

        /** Variant that knows the player the companion works for (AE2 action source, FakePlayer profile). */
        default Optional<MachineAccess> open(
            ServerLevel level,
            BlockPos position,
            @Nullable Direction side,
            @Nullable ServerPlayer actor
        ) {
            return open(level, position, side);
        }
    }
}
