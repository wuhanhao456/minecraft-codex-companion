package io.github.wuhanhao456.wayfellow.recipe;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RecipePolicyTest {
    @Test
    void itemSearchPrefersExactIdThenNameThenPartial() {
        int exactId = ItemSearchPolicy.score("minecraft:iron_ingot", "minecraft:iron_ingot", "铁锭");
        int exactName = ItemSearchPolicy.score("铁锭", "minecraft:iron_ingot", "铁锭");
        int partialName = ItemSearchPolicy.score("锭", "minecraft:iron_ingot", "铁锭");
        assertTrue(exactId < exactName);
        assertTrue(exactName < partialName);
        assertEquals(ItemSearchPolicy.NO_MATCH, ItemSearchPolicy.score("钻石", "minecraft:iron_ingot", "铁锭"));
    }

    @Test
    void itemSearchMatchesEnglishWordsAndUnderscores() {
        assertTrue(ItemSearchPolicy.score("iron ingot", "minecraft:iron_ingot", "Iron Ingot") < 2000);
        assertTrue(ItemSearchPolicy.score("iron_ingot", "minecraft:iron_ingot", "Iron Ingot") < 1000);
        int vanilla = ItemSearchPolicy.score("ingot", "minecraft:iron_ingot", "Iron Ingot");
        int modded = ItemSearchPolicy.score("ingot", "mekanism:ingot_osmium", "Osmium Ingot");
        assertTrue(vanilla < modded);
    }

    @Test
    void executorPolicyMatchesNpcCapabilities() {
        assertEquals(RecipeExecutorPolicy.Executor.NPC,
            RecipeExecutorPolicy.classify("minecraft:crafting", true, false).executor());
        assertEquals(RecipeExecutorPolicy.Executor.MANUAL,
            RecipeExecutorPolicy.classify("minecraft:crafting", true, true).executor());
        assertEquals(List.of("minecraft:blast_furnace"),
            RecipeExecutorPolicy.classify("minecraft:blasting", true, false).workstations());
        assertEquals(RecipeExecutorPolicy.Executor.MANUAL,
            RecipeExecutorPolicy.classify("minecraft:stonecutting", true, false).executor());
        assertEquals(RecipeExecutorPolicy.Executor.MACHINE,
            RecipeExecutorPolicy.classify("create:mixing", true, false).executor());
    }

    @Test
    void signatureIgnoresSlotAndOptionOrder() {
        String left = RecipeSignature.of("minecraft:crafting",
            List.of(List.of("minecraft:oak_planks", "minecraft:birch_planks"), List.of("minecraft:stick")),
            List.of(new RecipeSignature.Output("minecraft:wooden_pickaxe", 1)));
        String right = RecipeSignature.of("minecraft:crafting",
            List.of(List.of("minecraft:stick"), List.of("minecraft:birch_planks", "minecraft:oak_planks")),
            List.of(new RecipeSignature.Output("minecraft:wooden_pickaxe", 1)));
        String changed = RecipeSignature.of("minecraft:crafting",
            List.of(List.of("minecraft:stick"), List.of("minecraft:iron_ingot")),
            List.of(new RecipeSignature.Output("minecraft:wooden_pickaxe", 1)));
        assertEquals(left, right);
        assertNotEquals(left, changed);
    }

    @Test
    void modificationPolicyDistinguishesKubejsDatapackAndMod() {
        assertEquals(new RecipeModificationPolicy.Verdict("added", "kubejs"),
            RecipeModificationPolicy.classify("kubejs", false, null, "mod", null, "mod", "x", false));
        assertEquals(new RecipeModificationPolicy.Verdict("added", "mod"),
            RecipeModificationPolicy.classify("create", false, null, "mod", null, "mod", "x", false));
        assertEquals(new RecipeModificationPolicy.Verdict("unchanged", "mod"),
            RecipeModificationPolicy.classify("minecraft", true, "a", "mod", "a", "mod", "a", true));
        assertEquals(new RecipeModificationPolicy.Verdict("modified", "kubejs"),
            RecipeModificationPolicy.classify("minecraft", true, "a", "mod", "a", "mod", "b", true));
        assertEquals(new RecipeModificationPolicy.Verdict("modified", "datapack"),
            RecipeModificationPolicy.classify("minecraft", true, "a", "mod", "b", "datapack", "b", false));
        assertEquals(new RecipeModificationPolicy.Verdict("added", "datapack"),
            RecipeModificationPolicy.classify("mypack", true, "a", "datapack", "a", "datapack", "a", false));
        assertEquals("kubejs", RecipeModificationPolicy.packOrigin("KubeJS Data"));
        assertEquals("datapack", RecipeModificationPolicy.packOrigin("file/my_tweaks.zip"));
        assertEquals("mod", RecipeModificationPolicy.packOrigin("mod/create"));
    }
}
