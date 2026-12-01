package cn.codex.minecraftbridge.forge.machine;

import cn.codex.minecraftbridge.forge.machine.MachineAccess.SlotRole;

import java.util.Locale;

/** Loader-free rules for slot roles, shared by every provider and covered by unit tests. */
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

    /** Slot class names that vanilla and most mods use for result slots in menus. */
    public static boolean isResultSlotClass(String slotClassSimpleName) {
        String name = slotClassSimpleName == null ? "" : slotClassSimpleName.toLowerCase(Locale.ROOT);
        return name.contains("result") || name.contains("output");
    }
}
