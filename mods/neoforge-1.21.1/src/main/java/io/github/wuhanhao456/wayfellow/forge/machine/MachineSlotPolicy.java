package io.github.wuhanhao456.wayfellow.forge.machine;

import io.github.wuhanhao456.wayfellow.forge.machine.MachineAccess.SlotRole;

import java.util.Locale;

/** Pure rules for slot roles and multiblock parts, shared by every provider and covered by unit tests. */
public final class MachineSlotPolicy {
    private MachineSlotPolicy() {
    }

    /**
     * Classifies a slot from what an automation probe could observe.
     *
     * @param occupied the slot holds an item
     * @param extractable a simulated extraction of that item succeeded
     * @param acceptsOwnItem the handler reports the held item as valid for the slot
     */
    public static SlotRole classify(boolean occupied, boolean extractable, boolean acceptsOwnItem) {
        if (!occupied) return SlotRole.UNKNOWN;
        if (extractable && !acceptsOwnItem) return SlotRole.OUTPUT;
        if (extractable) return SlotRole.INPUT_OUTPUT;
        if (acceptsOwnItem) return SlotRole.INPUT;
        return SlotRole.UNKNOWN;
    }

    /** Extraction passes: 0 drains outputs, 1 drains shared and unknown slots, -1 never drains. */
    public static int extractionPass(SlotRole role) {
        return switch (role) {
            case OUTPUT -> 0;
            case INPUT_OUTPUT, UNKNOWN -> 1;
            case INPUT -> -1;
        };
    }

    /** Insertion goes to inputs first, then shared or unknown slots, never to outputs. */
    public static int insertionPass(SlotRole role) {
        return switch (role) {
            case INPUT -> 0;
            case INPUT_OUTPUT, UNKNOWN -> 1;
            case OUTPUT -> -1;
        };
    }

    /**
     * Mekanism names its slot classes by purpose ({@code OutputInventorySlot},
     * {@code InputInventorySlot}, {@code EnergyInventorySlot}, ...). Energy, chemical and fluid
     * slots hold containers the player put there on purpose, so they are treated as inputs and
     * never drained.
     */
    public static SlotRole mekanismRole(String slotClassSimpleName) {
        String name = slotClassSimpleName == null ? "" : slotClassSimpleName.toLowerCase(Locale.ROOT);
        if (name.contains("output")) return SlotRole.OUTPUT;
        if (name.contains("input")) return SlotRole.INPUT;
        if (name.contains("energy") || name.contains("chemical") || name.contains("fluid")
            || name.contains("fuel") || name.contains("upgrade") || name.contains("config")) {
            return SlotRole.INPUT;
        }
        return SlotRole.INPUT_OUTPUT;
    }

    /**
     * Keeps the multiblock parts that belong to the same instance as {@code start}: each part
     * goes to its nearest master (ties to the first listed). With fewer than two masters every
     * part is kept.
     */
    public static java.util.List<net.minecraft.core.BlockPos> partsOfInstance(
        net.minecraft.core.BlockPos start,
        java.util.List<net.minecraft.core.BlockPos> parts,
        java.util.List<net.minecraft.core.BlockPos> masters
    ) {
        if (masters.size() < 2) return parts;
        net.minecraft.core.BlockPos own = nearest(start, masters);
        java.util.List<net.minecraft.core.BlockPos> kept = new java.util.ArrayList<>();
        for (net.minecraft.core.BlockPos part : parts) {
            if (nearest(part, masters).equals(own)) kept.add(part);
        }
        return kept;
    }

    private static net.minecraft.core.BlockPos nearest(
        net.minecraft.core.BlockPos from,
        java.util.List<net.minecraft.core.BlockPos> candidates
    ) {
        net.minecraft.core.BlockPos best = candidates.get(0);
        for (net.minecraft.core.BlockPos candidate : candidates) {
            if (candidate.distSqr(from) < best.distSqr(from)) best = candidate;
        }
        return best;
    }

    /** Slot class names that vanilla and most mods use for result slots in menus. */
    public static boolean isResultSlotClass(String slotClassSimpleName) {
        String name = slotClassSimpleName == null ? "" : slotClassSimpleName.toLowerCase(Locale.ROOT);
        return name.contains("result") || name.contains("output");
    }
}
