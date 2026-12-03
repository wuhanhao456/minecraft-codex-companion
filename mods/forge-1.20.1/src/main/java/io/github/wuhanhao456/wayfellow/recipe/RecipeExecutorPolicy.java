package io.github.wuhanhao456.wayfellow.recipe;

import java.util.List;

/**
 * Classifies a recipe type by who can run it today and which workstation it
 * needs. The NPC executor currently crafts at a crafting table and cooks in
 * furnaces, blast furnaces and smokers; other vanilla stations need a player,
 * and modded recipe types need a machine adapter.
 */
public final class RecipeExecutorPolicy {
    public enum Executor {
        NPC("npc"),
        MACHINE("machine"),
        MANUAL("manual"),
        UNKNOWN("unknown");

        private final String wire;

        Executor(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }
    }

    public record Classification(Executor executor, List<String> workstations) {
    }

    private RecipeExecutorPolicy() {
    }

    /**
     * @param recipeTypeId the RecipeManager type id, for example {@code minecraft:crafting}
     * @param fitsCraftingGrid whether a crafting recipe fits in a 3x3 grid
     * @param special whether the recipe is a dynamic "special" recipe (map cloning, dyeing)
     */
    public static Classification classify(String recipeTypeId, boolean fitsCraftingGrid, boolean special) {
        if (recipeTypeId == null || recipeTypeId.isBlank()) return new Classification(Executor.UNKNOWN, List.of());
        return switch (recipeTypeId) {
            case "minecraft:crafting" -> new Classification(
                fitsCraftingGrid && !special ? Executor.NPC : Executor.MANUAL,
                List.of("minecraft:crafting_table")
            );
            case "minecraft:smelting" -> new Classification(Executor.NPC, List.of("minecraft:furnace"));
            case "minecraft:blasting" -> new Classification(Executor.NPC, List.of("minecraft:blast_furnace"));
            case "minecraft:smoking" -> new Classification(Executor.NPC, List.of("minecraft:smoker"));
            case "minecraft:campfire_cooking" -> new Classification(Executor.MANUAL, List.of("minecraft:campfire"));
            case "minecraft:stonecutting" -> new Classification(Executor.MANUAL, List.of("minecraft:stonecutter"));
            case "minecraft:smithing" -> new Classification(Executor.MANUAL, List.of("minecraft:smithing_table"));
            default -> recipeTypeId.startsWith("minecraft:")
                ? new Classification(Executor.MANUAL, List.of())
                : new Classification(Executor.MACHINE, List.of());
        };
    }
}
