package io.github.wuhanhao456.wayfellow.forge.client.viewer;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Reads recipes through EMI's public API using reflection, so the bridge has
 * no build-time dependency on EMI. Only stable API names are used
 * ({@code EmiApi.getRecipeManager}, {@code EmiRecipe.getInputs/getOutputs/getCatalysts},
 * {@code EmiStack.getKey/getAmount/getChance}); any mismatch disables EMI
 * enrichment instead of failing the query.
 */
final class EmiRecipeViewer {
    private EmiRecipeViewer() {
    }

    /** Returns null when EMI is not ready or its API cannot be reached. */
    static List<JsonObject> lookup(ItemStack stack, boolean output, int limit) throws ReflectiveOperationException {
        Class<?> api = Class.forName("dev.emi.emi.api.EmiApi");
        Class<?> emiStackClass = Class.forName("dev.emi.emi.api.stack.EmiStack");
        Class<?> managerClass = Class.forName("dev.emi.emi.api.recipe.EmiRecipeManager");
        Class<?> recipeClass = Class.forName("dev.emi.emi.api.recipe.EmiRecipe");
        Class<?> ingredientClass = Class.forName("dev.emi.emi.api.stack.EmiIngredient");
        Class<?> categoryClass = Class.forName("dev.emi.emi.api.recipe.EmiRecipeCategory");
        Object manager = api.getMethod("getRecipeManager").invoke(null);
        if (manager == null) return null;
        Object focus = emiStackClass.getMethod("of", ItemStack.class).invoke(null, stack);
        Method byStack = managerClass.getMethod(output ? "getRecipesByOutput" : "getRecipesByInput", emiStackClass);
        List<?> recipes = (List<?>) byStack.invoke(manager, focus);
        if (recipes == null) return List.of();
        Method getCategory = recipeClass.getMethod("getCategory");
        Method getId = recipeClass.getMethod("getId");
        Method getInputs = recipeClass.getMethod("getInputs");
        Method getOutputs = recipeClass.getMethod("getOutputs");
        Method getCatalysts = recipeClass.getMethod("getCatalysts");
        Method categoryId = categoryClass.getMethod("getId");
        Method getWorkstations = managerClass.getMethod("getWorkstations", categoryClass);
        Method getEmiStacks = ingredientClass.getMethod("getEmiStacks");
        Method getAmount = ingredientClass.getMethod("getAmount");
        Method getChance = ingredientClass.getMethod("getChance");
        Method getKey = emiStackClass.getMethod("getKey");
        Stacks stacks = new Stacks(getEmiStacks, getAmount, getChance, getKey);

        List<JsonObject> entries = new ArrayList<>();
        int index = 0;
        for (Object recipe : recipes) {
            if (entries.size() >= limit) break;
            Object category = getCategory.invoke(recipe);
            String categoryName = String.valueOf(categoryId.invoke(category));
            Object id = getId.invoke(recipe);
            String recipeId = id != null && !String.valueOf(id).startsWith("emi:/")
                ? String.valueOf(id)
                : "viewer:" + categoryName + "/" + index;
            index++;
            JsonObject entry = RecipeViewers.entry(recipeId, categoryName, "emi", RecipeViewers.viewerExecutor(categoryName));
            JsonArray inputs = entry.getAsJsonArray("inputs");
            for (Object ingredient : (List<?>) getInputs.invoke(recipe)) {
                JsonObject slot = stacks.ingredient(ingredient);
                if (slot != null && inputs.size() < 64) inputs.add(slot);
            }
            JsonArray outputs = entry.getAsJsonArray("outputs");
            for (Object result : (List<?>) getOutputs.invoke(recipe)) {
                JsonObject out = stacks.output(result);
                if (out != null && outputs.size() < 32) outputs.add(out);
            }
            JsonArray stations = entry.getAsJsonArray("workstations");
            List<Object> stationSources = new ArrayList<>((List<?>) getCatalysts.invoke(recipe));
            stationSources.addAll((List<?>) getWorkstations.invoke(manager, category));
            for (Object station : stationSources) {
                for (String stationId : stacks.ids(station)) {
                    var primitive = new com.google.gson.JsonPrimitive(stationId);
                    if (!stations.contains(primitive) && stations.size() < 16) stations.add(primitive);
                }
            }
            entries.add(entry);
        }
        return entries;
    }

    private record Stacks(Method getEmiStacks, Method getAmount, Method getChance, Method getKey) {
        JsonObject ingredient(Object ingredient) throws ReflectiveOperationException {
            List<?> members = (List<?>) getEmiStacks.invoke(ingredient);
            Set<String> ids = new LinkedHashSet<>();
            String kind = "item";
            for (Object member : members) {
                Key key = key(member);
                if (key == null) continue;
                if (ids.isEmpty()) kind = key.kind();
                ids.add(key.id());
            }
            if (ids.isEmpty()) return null;
            long amount = ((Number) getAmount.invoke(ingredient)).longValue();
            float chance = ((Number) getChance.invoke(ingredient)).floatValue();
            return RecipeViewers.ingredient(kind, ids.stream().limit(16).toList(), ids.size() > 16, Math.max(0, amount), chance);
        }

        JsonObject output(Object stack) throws ReflectiveOperationException {
            Key key = key(stack);
            if (key == null) return null;
            long amount = ((Number) getAmount.invoke(stack)).longValue();
            float chance = ((Number) getChance.invoke(stack)).floatValue();
            return RecipeViewers.output(key.kind(), key.id(), Math.max(0, amount), chance);
        }

        List<String> ids(Object ingredient) throws ReflectiveOperationException {
            List<String> ids = new ArrayList<>();
            for (Object member : (List<?>) getEmiStacks.invoke(ingredient)) {
                Key key = key(member);
                if (key != null && key.kind().equals("item")) ids.add(key.id());
                if (ids.size() >= 8) break;
            }
            return ids;
        }

        private Key key(Object stack) throws ReflectiveOperationException {
            Object key = getKey.invoke(stack);
            if (key instanceof Item item) {
                ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
                return id.getPath().equals("air") ? null : new Key("item", id.toString());
            }
            if (key instanceof Fluid fluid) return new Key("fluid", BuiltInRegistries.FLUID.getKey(fluid).toString());
            if (key == null) return null;
            Method id = stack.getClass().getMethod("getId");
            String kind = key.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT).contains("chemical")
                ? "chemical"
                : "other";
            return new Key(kind, String.valueOf(id.invoke(stack)));
        }
    }

    private record Key(String kind, String id) {
    }
}
