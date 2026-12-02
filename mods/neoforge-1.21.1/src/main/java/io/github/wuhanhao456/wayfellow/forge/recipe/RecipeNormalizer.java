package io.github.wuhanhao456.wayfellow.forge.recipe;

import io.github.wuhanhao456.wayfellow.recipe.RecipeExecutorPolicy;
import io.github.wuhanhao456.wayfellow.recipe.RecipeSignature;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.neoforged.neoforge.fluids.FluidStack;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns any loaded recipe into the loader-neutral wire shape used by the
 * control plane. Vanilla-style recipes are read through
 * {@link Recipe#getIngredients()} and {@link Recipe#getResultItem}; modded
 * recipes whose result item is empty (Mekanism, Create processing, ...) fall
 * back to well-known output accessors found by reflection.
 */
public final class RecipeNormalizer {
    static final int MAX_OPTIONS = 16;
    private static final List<String> OUTPUT_ACCESSORS = List.of(
        "getOutputDefinition",
        "getRollableResults",
        "getItemOutputs",
        "getResults",
        "getOutputs",
        "getOutput",
        "getResult"
    );

    private RecipeNormalizer() {
    }

    public record Slot(String kind, List<String> options, boolean truncated, String tag, double count, Double chance) {
    }

    public record Output(String kind, String id, double count, Double chance) {
    }

    public record Normalized(
        ResourceLocation id,
        String type,
        List<Slot> inputs,
        List<Output> outputs,
        RecipeExecutorPolicy.Classification classification
    ) {
        public String signature() {
            List<List<String>> options = new ArrayList<>();
            for (Slot slot : inputs) {
                List<String> repeated = slot.tag() != null ? List.of("#" + slot.tag()) : slot.options();
                for (int i = 0; i < Math.max(1, (int) Math.round(slot.count())); i++) options.add(repeated);
            }
            List<RecipeSignature.Output> results = new ArrayList<>();
            for (Output output : outputs) results.add(new RecipeSignature.Output(output.id(), output.count()));
            return RecipeSignature.of(type, options, results);
        }

        public JsonObject toJson() {
            JsonObject json = new JsonObject();
            json.addProperty("id", id.toString());
            json.addProperty("type", type);
            json.addProperty("source", "server");
            JsonArray stations = new JsonArray();
            classification.workstations().forEach(stations::add);
            json.add("workstations", stations);
            JsonArray inputJson = new JsonArray();
            for (Slot slot : inputs) {
                JsonObject entry = new JsonObject();
                entry.addProperty("kind", slot.kind());
                JsonArray options = new JsonArray();
                slot.options().forEach(options::add);
                entry.add("options", options);
                entry.addProperty("truncated", slot.truncated());
                if (slot.tag() != null) entry.addProperty("tag", "#" + slot.tag());
                entry.addProperty("count", slot.count());
                if (slot.chance() != null) entry.addProperty("chance", slot.chance());
                inputJson.add(entry);
            }
            json.add("inputs", inputJson);
            JsonArray outputJson = new JsonArray();
            for (Output output : outputs) {
                JsonObject entry = new JsonObject();
                entry.addProperty("kind", output.kind());
                entry.addProperty("id", output.id());
                entry.addProperty("count", output.count());
                if (output.chance() != null) entry.addProperty("chance", output.chance());
                outputJson.add(entry);
            }
            json.add("outputs", outputJson);
            json.addProperty("executor", classification.executor().wire());
            return json;
        }
    }

    public static Normalized normalize(RecipeHolder<?> holder, HolderLookup.Provider registries) {
        return normalize(holder.id(), holder.value(), registries);
    }

    public static Normalized normalize(ResourceLocation id, Recipe<?> recipe, HolderLookup.Provider registries) {
        ResourceLocation typeKey = BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType());
        String type = typeKey == null ? "unknown" : typeKey.toString();
        Map<String, Slot> merged = new LinkedHashMap<>();
        List<Ingredient> ingredients;
        try {
            ingredients = recipe.getIngredients();
        } catch (RuntimeException error) {
            ingredients = List.of();
        }
        for (Ingredient ingredient : ingredients) {
            if (ingredient == null || ingredient.isEmpty()) continue;
            Slot slot = slot(ingredient);
            if (slot == null) continue;
            String key = slot.tag() != null ? "#" + slot.tag() : String.join("|", slot.options());
            Slot previous = merged.get(key);
            merged.put(key, previous == null ? slot : new Slot(
                slot.kind(), slot.options(), slot.truncated(), slot.tag(), previous.count() + slot.count(), null
            ));
        }
        List<Output> outputs = new ArrayList<>();
        ItemStack result;
        try {
            result = recipe.getResultItem(registries);
        } catch (RuntimeException error) {
            result = ItemStack.EMPTY;
        }
        if (result != null && !result.isEmpty()) outputs.add(itemOutput(result, null));
        else outputs.addAll(reflectiveOutputs(recipe));
        boolean fits;
        boolean special;
        try {
            fits = recipe.canCraftInDimensions(3, 3);
            special = recipe.isSpecial();
        } catch (RuntimeException error) {
            fits = false;
            special = true;
        }
        return new Normalized(
            id,
            type,
            List.copyOf(merged.values()),
            List.copyOf(outputs),
            RecipeExecutorPolicy.classify(type, fits, special)
        );
    }

    /** Item ids the server index files a normalized recipe under as an output. */
    public static Set<String> outputIndexIds(Normalized entry) {
        Set<String> ids = new LinkedHashSet<>();
        for (Output output : entry.outputs()) {
            if (output.kind().equals("item")) ids.add(output.id());
        }
        return ids;
    }

    /** Item ids the server index files a recipe under as an input. */
    public static Set<String> inputIndexIds(Recipe<?> recipe) {
        Set<String> ids = new LinkedHashSet<>();
        try {
            for (Ingredient ingredient : recipe.getIngredients()) {
                if (ingredient == null || ingredient.isEmpty()) continue;
                ids.addAll(ingredientItemIds(ingredient, 4096));
            }
        } catch (RuntimeException ignored) {
            // Recipes with broken ingredients are still listed by output.
        }
        return ids;
    }

    /** Item ids an ingredient accepts (bounded), used for the input index. */
    public static List<String> ingredientItemIds(Ingredient ingredient, int limit) {
        Set<String> ids = new LinkedHashSet<>();
        for (ItemStack stack : ingredient.getItems()) {
            if (stack.isEmpty()) continue;
            ids.add(itemId(stack));
            if (ids.size() >= limit) break;
        }
        return List.copyOf(ids);
    }

    private static Slot slot(Ingredient ingredient) {
        ItemStack[] items = ingredient.getItems();
        Set<String> ids = new LinkedHashSet<>();
        int count = 1;
        for (ItemStack stack : items) {
            if (stack.isEmpty()) continue;
            if (ids.isEmpty()) count = Math.max(1, stack.getCount());
            ids.add(itemId(stack));
        }
        if (ids.isEmpty()) return null;
        String tag = null;
        if (!ingredient.isCustom()) {
            Ingredient.Value[] values = ingredient.getValues();
            if (values.length == 1 && values[0] instanceof Ingredient.TagValue tagValue) {
                tag = tagValue.tag().location().toString();
            }
        }
        List<String> options = ids.stream().limit(MAX_OPTIONS).toList();
        return new Slot("item", options, ids.size() > MAX_OPTIONS, tag, count, null);
    }

    static String itemId(ItemStack stack) {
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return key.toString();
    }

    private static Output itemOutput(ItemStack stack, Double chance) {
        return new Output("item", itemId(stack), stack.getCount(), chance);
    }

    /**
     * Best-effort output extraction for recipe classes that do not report a
     * result item. Every accessor is optional; failures yield no outputs.
     */
    static List<Output> reflectiveOutputs(Object recipe) {
        for (String name : OUTPUT_ACCESSORS) {
            Method method = publicNoArg(recipe.getClass(), name);
            if (method == null) continue;
            try {
                Object value = method.invoke(recipe);
                List<Output> outputs = new ArrayList<>();
                collectOutputs(value, null, outputs, 0);
                if (!outputs.isEmpty()) return outputs.stream().limit(32).toList();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                // Try the next accessor.
            }
        }
        return List.of();
    }

    private static void collectOutputs(Object value, Double chance, List<Output> sink, int depth) {
        if (value == null || depth > 3 || sink.size() >= 32) return;
        if (value instanceof ItemStack stack) {
            if (!stack.isEmpty()) sink.add(itemOutput(stack, chance));
            return;
        }
        if (value instanceof FluidStack fluid) {
            if (!fluid.isEmpty()) {
                ResourceLocation key = BuiltInRegistries.FLUID.getKey(fluid.getFluid());
                sink.add(new Output("fluid", key.toString(), fluid.getAmount(), chance));
            }
            return;
        }
        if (value instanceof java.util.Optional<?> optional) {
            optional.ifPresent(inner -> collectOutputs(inner, chance, sink, depth + 1));
            return;
        }
        if (value instanceof Collection<?> collection) {
            // Mekanism lists one output per possible input variant.
            for (Object element : collection) collectOutputs(element, chance, sink, depth + 1);
            return;
        }
        // Create's ProcessingOutput and similar wrappers: getStack() + getChance().
        Method stackAccessor = publicNoArg(value.getClass(), "getStack");
        if (stackAccessor != null) {
            try {
                Double ownChance = chance;
                Method chanceAccessor = publicNoArg(value.getClass(), "getChance");
                if (chanceAccessor != null) {
                    Object raw = chanceAccessor.invoke(value);
                    if (raw instanceof Number number && number.doubleValue() < 1.0) ownChance = number.doubleValue();
                }
                collectOutputs(stackAccessor.invoke(value), ownChance, sink, depth + 1);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Unknown wrapper.
            }
        }
    }

    private static Method publicNoArg(Class<?> type, String name) {
        try {
            Method method = type.getMethod(name);
            if (method.getParameterCount() != 0 || Modifier.isStatic(method.getModifiers())) return null;
            if (method.getReturnType() == void.class) return null;
            try {
                method.setAccessible(true);
            } catch (RuntimeException ignored) {
                // Public method on a public type is still invocable.
            }
            return method;
        } catch (NoSuchMethodException | RuntimeException error) {
            return null;
        }
    }
}
