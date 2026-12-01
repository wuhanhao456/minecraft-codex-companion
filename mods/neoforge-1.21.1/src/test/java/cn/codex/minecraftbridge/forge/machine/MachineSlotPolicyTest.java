package cn.codex.minecraftbridge.forge.machine;

import cn.codex.minecraftbridge.forge.machine.MachineAccess.SlotRole;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class MachineSlotPolicyTest {
    @Test
    void emptySlotsHaveNoKnownRole() {
        assertEquals(SlotRole.UNKNOWN, MachineSlotPolicy.classify(false, false, false));
        assertEquals(SlotRole.UNKNOWN, MachineSlotPolicy.classify(false, true, true));
    }

    @Test
    void extractableSlotThatRefusesItsOwnItemIsAnOutput() {
        assertEquals(SlotRole.OUTPUT, MachineSlotPolicy.classify(true, true, false));
    }

    @Test
    void extractableSlotThatAcceptsItsOwnItemIsShared() {
        assertEquals(SlotRole.INPUT_OUTPUT, MachineSlotPolicy.classify(true, true, true));
    }

    @Test
    void lockedSlotThatAcceptsItsOwnItemIsAnInput() {
        assertEquals(SlotRole.INPUT, MachineSlotPolicy.classify(true, false, true));
    }

    @Test
    void outputsAreDrainedFirstAndInputsNever() {
        assertEquals(0, MachineSlotPolicy.extractionPass(SlotRole.OUTPUT));
        assertEquals(1, MachineSlotPolicy.extractionPass(SlotRole.INPUT_OUTPUT));
        assertEquals(1, MachineSlotPolicy.extractionPass(SlotRole.UNKNOWN));
        assertEquals(-1, MachineSlotPolicy.extractionPass(SlotRole.INPUT));
    }

    @Test
    void insertionNeverTargetsOutputs() {
        assertEquals(0, MachineSlotPolicy.insertionPass(SlotRole.INPUT));
        assertEquals(1, MachineSlotPolicy.insertionPass(SlotRole.INPUT_OUTPUT));
        assertEquals(-1, MachineSlotPolicy.insertionPass(SlotRole.OUTPUT));
    }

    @Test
    void mekanismSlotClassesMapToRoles() {
        assertEquals(SlotRole.OUTPUT, MachineSlotPolicy.mekanismRole("OutputInventorySlot"));
        assertEquals(SlotRole.INPUT, MachineSlotPolicy.mekanismRole("InputInventorySlot"));
        assertEquals(SlotRole.INPUT, MachineSlotPolicy.mekanismRole("FactoryInputInventorySlot"));
        assertEquals(SlotRole.INPUT, MachineSlotPolicy.mekanismRole("EnergyInventorySlot"));
        assertEquals(SlotRole.INPUT, MachineSlotPolicy.mekanismRole("ChemicalInventorySlot"));
        assertEquals(SlotRole.INPUT, MachineSlotPolicy.mekanismRole("FluidInventorySlot"));
        assertEquals(SlotRole.INPUT_OUTPUT, MachineSlotPolicy.mekanismRole("BasicInventorySlot"));
        assertEquals(SlotRole.INPUT_OUTPUT, MachineSlotPolicy.mekanismRole(null));
    }

    @Test
    void resultSlotClassesAreRecognised() {
        assertTrue(MachineSlotPolicy.isResultSlotClass("FurnaceResultSlot"));
        assertTrue(MachineSlotPolicy.isResultSlotClass("ResultSlot"));
        assertTrue(MachineSlotPolicy.isResultSlotClass("OutputSlot"));
        assertFalse(MachineSlotPolicy.isResultSlotClass("Slot"));
        assertFalse(MachineSlotPolicy.isResultSlotClass("FurnaceFuelSlot"));
    }
}
