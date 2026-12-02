package io.github.wuhanhao456.wayfellow.forge.machine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.ModList;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Ordered machine providers. Mod adapters register with a lower priority value
 * than the generic capability provider so they win when both apply; the GUI
 * fallback runs last.
 */
public final class MachineAccessRegistry {
    /** Priority used by mod-specific adapters (AE2, Mekanism, Create, IE). */
    public static final int MOD_ADAPTER_PRIORITY = 100;
    /** Priority of the built-in NeoForge item-handler capability provider. */
    public static final int CAPABILITY_PRIORITY = 1_000;
    /** Priority of the last-resort GUI/FakePlayer provider. */
    public static final int GUI_FALLBACK_PRIORITY = 10_000;

    private static final List<Entry> PROVIDERS = new ArrayList<>();

    static {
        register(CapabilityMachineProvider.ID, CAPABILITY_PRIORITY, new CapabilityMachineProvider());
        register(MenuMachineProvider.ID, GUI_FALLBACK_PRIORITY, new MenuMachineProvider());
        registerIfLoaded("ae2", Ae2MachineProvider.ID, MOD_ADAPTER_PRIORITY, new Ae2MachineProvider());
        registerIfLoaded("mekanism", MekanismMachineProvider.ID, MOD_ADAPTER_PRIORITY + 10, new MekanismMachineProvider());
        registerIfLoaded("create", CreateMachineProvider.ID, MOD_ADAPTER_PRIORITY + 20, new CreateMachineProvider());
        registerIfLoaded(
            "immersiveengineering",
            ImmersiveEngineeringMachineProvider.ID,
            MOD_ADAPTER_PRIORITY + 30,
            new ImmersiveEngineeringMachineProvider()
        );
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
        return open(level, position, side, null);
    }

    /**
     * Same as {@link #open(ServerLevel, BlockPos, Direction)} for a companion working for {@code actor};
     * AE2 checks that player's access and the GUI fallback uses that player's profile.
     */
    public static Optional<MachineAccess> open(
        ServerLevel level,
        BlockPos position,
        @Nullable Direction side,
        @Nullable ServerPlayer actor
    ) {
        List<Entry> snapshot;
        synchronized (MachineAccessRegistry.class) {
            snapshot = List.copyOf(PROVIDERS);
        }
        for (Entry entry : snapshot) {
            Optional<MachineAccess> access;
            try {
                access = entry.provider.open(level, position, side, actor);
            } catch (RuntimeException | LinkageError incompatible) {
                // A mod adapter that no longer matches the installed mod must not break the task.
                continue;
            }
            if (access.isPresent()) return access;
        }
        return Optional.empty();
    }

    private static void registerIfLoaded(String modId, String id, int priority, MachineAccess.Provider provider) {
        ModList mods = ModList.get();
        if (mods != null && mods.isLoaded(modId)) register(id, priority, provider);
    }

    private record Entry(String id, int priority, MachineAccess.Provider provider) {
    }
}
