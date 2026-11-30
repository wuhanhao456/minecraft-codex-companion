package cn.codex.minecraftbridge.forge.machine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Ordered machine providers. Mod adapters register with a lower priority value
 * than the generic capability provider so they win when both apply.
 */
public final class MachineAccessRegistry {
    /** Priority used by mod-specific adapters (AE2, Mekanism, Create, IE). */
    public static final int MOD_ADAPTER_PRIORITY = 100;
    /** Priority of the built-in NeoForge item-handler capability provider. */
    public static final int CAPABILITY_PRIORITY = 1_000;
    /** Priority reserved for a last-resort GUI/FakePlayer provider. */
    public static final int GUI_FALLBACK_PRIORITY = 10_000;

    private static final List<Entry> PROVIDERS = new ArrayList<>();

    static {
        register("neoforge:item_handler", CAPABILITY_PRIORITY, new ItemHandlerMachineAccess.Provider());
    }

    private MachineAccessRegistry() {
    }

    public static synchronized void register(String id, int priority, MachineAccess.Provider provider) {
        PROVIDERS.removeIf(entry -> entry.id.equals(id));
        PROVIDERS.add(new Entry(id, priority, provider));
        PROVIDERS.sort((left, right) -> Integer.compare(left.priority, right.priority));
    }

    public static synchronized List<String> providerIds() {
        return PROVIDERS.stream().map(Entry::id).toList();
    }

    /** First provider that can read the block at {@code position}, or empty for plain blocks. */
    public static Optional<MachineAccess> open(ServerLevel level, BlockPos position, @Nullable Direction side) {
        List<Entry> snapshot;
        synchronized (MachineAccessRegistry.class) {
            snapshot = List.copyOf(PROVIDERS);
        }
        for (Entry entry : snapshot) {
            Optional<MachineAccess> access = entry.provider.open(level, position, side);
            if (access.isPresent()) return access;
        }
        return Optional.empty();
    }

    private record Entry(String id, int priority, MachineAccess.Provider provider) {
    }
}
