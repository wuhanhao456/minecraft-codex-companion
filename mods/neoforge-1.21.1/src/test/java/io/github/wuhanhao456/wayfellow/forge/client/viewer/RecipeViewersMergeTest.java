package io.github.wuhanhao456.wayfellow.forge.client.viewer;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RecipeViewersMergeTest {
    private static JsonObject recipe(String id, JsonObject... inputs) {
        JsonObject json = RecipeViewers.entry(id, "mod:mixing", "server", "machine");
        for (JsonObject input : inputs) json.getAsJsonArray("inputs").add(input);
        return json;
    }

    private static JsonObject result(JsonObject... recipes) {
        JsonObject json = new JsonObject();
        JsonArray array = new JsonArray();
        for (JsonObject recipe : recipes) array.add(recipe);
        json.add("recipes", array);
        return json;
    }

    @Test
    void addsViewerInputsTheServerCouldNotRead() {
        JsonObject server = recipe("mod:alloy", RecipeViewers.ingredient("item", List.of("minecraft:iron_ingot"), false, 1, null));
        JsonObject viewer = recipe(
            "mod:alloy",
            RecipeViewers.ingredient("item", List.of("minecraft:iron_ingot", "mod:steel_dust"), false, 1, null),
            RecipeViewers.ingredient("fluid", List.of("minecraft:lava"), false, 250, null)
        );
        JsonObject result = result(server);
        RecipeViewers.merge(result, List.of(viewer), "jei", 0, 20, id -> true);

        JsonArray recipes = result.getAsJsonArray("recipes");
        assertEquals(1, recipes.size());
        JsonArray inputs = recipes.get(0).getAsJsonObject().getAsJsonArray("inputs");
        assertEquals(2, inputs.size());
        assertEquals(List.of("minecraft:iron_ingot"), List.of(inputs.get(0).getAsJsonObject().getAsJsonArray("options").get(0).getAsString()));
        assertEquals("fluid", inputs.get(1).getAsJsonObject().get("kind").getAsString());
    }

    @Test
    void pagesViewerOnlyRecipesAfterServerRecipes() {
        List<JsonObject> viewer = List.of(recipe("viewer:a"), recipe("viewer:b"), recipe("viewer:c"));
        JsonObject first = result(recipe("mod:server"));
        first.addProperty("total", 1);
        RecipeViewers.merge(first, viewer, "jei", 0, 2, id -> false);
        assertEquals(List.of("mod:server", "viewer:a"), ids(first));
        assertEquals(4, first.get("total").getAsInt());

        JsonObject second = result();
        second.addProperty("total", 1);
        RecipeViewers.merge(second, viewer, "jei", 2, 2, id -> false);
        assertEquals(List.of("viewer:b", "viewer:c"), ids(second));
    }

    private static List<String> ids(JsonObject result) {
        List<String> ids = new java.util.ArrayList<>();
        result.getAsJsonArray("recipes").forEach(element -> ids.add(element.getAsJsonObject().get("id").getAsString()));
        return ids;
    }

    @Test
    void keepsViewerOnlyRecipesTheServerDoesNotIndex() {
        JsonObject result = result();
        RecipeViewers.merge(result, List.of(recipe("create:fan_washing/gravel")), "jei", 0, 20, id -> false);
        assertEquals(1, result.getAsJsonArray("recipes").size());
        JsonObject paged = result();
        RecipeViewers.merge(paged, List.of(recipe("mod:indexed")), "jei", 0, 20, id -> true);
        assertEquals(0, paged.getAsJsonArray("recipes").size());
    }
}
