package io.github.wuhanhao456.wayfellow.forge.client.viewer;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.ingredients.IIngredientHelper;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.IFocus;
import mezz.jei.api.recipe.IFocusFactory;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Reads recipes through the JEI runtime. JEI already knows how every installed
 * mod lays out its recipes (Create processing, Mekanism chemicals, IE
 * multiblocks, information pages from JER...), so its slot views give a
 * uniform input/output/catalyst picture without per-mod code.
 */
final class JeiRecipeViewer {
    static volatile IJeiRuntime runtime;
    private static final int MAX_LAYOUTS = 60;

    private JeiRecipeViewer() {
    }

    /** Returns null when the JEI runtime is not ready yet. */
    static List<JsonObject> lookup(ItemStack stack, boolean output, int limit) {
        IJeiRuntime jei = runtime;
        if (jei == null) return null;
        IRecipeManager recipes = jei.getRecipeManager();
        IFocusFactory focuses = jei.getJeiHelpers().getFocusFactory();
        IIngredientManager ingredients = jei.getIngredientManager();
        IFocus<ItemStack> focus = focuses.createFocus(
            output ? RecipeIngredientRole.OUTPUT : RecipeIngredientRole.INPUT,
            VanillaTypes.ITEM_STACK,
            stack
        );
        List<JsonObject> entries = new ArrayList<>();
        int[] layouts = {0};
        List<IRecipeCategory<?>> categories = recipes.createRecipeCategoryLookup()
            .limitFocus(List.of(focus))
            .get()
            .toList();
        for (IRecipeCategory<?> category : categories) {
            if (entries.size() >= limit || layouts[0] >= MAX_LAYOUTS) break;
            collect(recipes, focuses, ingredients, category, focus, limit, entries, layouts);
        }
        return entries;
    }

    private static <T> void collect(
        IRecipeManager recipes,
        IFocusFactory focuses,
        IIngredientManager ingredients,
        IRecipeCategory<T> category,
        IFocus<ItemStack> focus,
        int limit,
        List<JsonObject> sink,
        int[] layouts
    ) {
        String categoryId = category.getRecipeType().getUid().toString();
        if (categoryId.equals("jei:information")) return;
        List<T> all = recipes.createRecipeLookup(category.getRecipeType())
            .limitFocus(List.of(focus))
            .includeHidden()
            .get()
            .toList();
        Set<T> visible = Collections.newSetFromMap(new IdentityHashMap<>());
        recipes.createRecipeLookup(category.getRecipeType()).limitFocus(List.of(focus)).get().forEach(visible::add);
        List<String> catalysts = recipes.createRecipeCatalystLookup(category.getRecipeType())
            .getItemStack()
            .map(RecipeViewers::itemId)
            .distinct()
            .limit(8)
            .toList();
        int index = 0;
        for (T recipe : all) {
            if (sink.size() >= limit || layouts[0] >= MAX_LAYOUTS) return;
            ResourceLocation registryName = null;
            try {
                registryName = category.getRegistryName(recipe);
            } catch (RuntimeException ignored) {
                // Categories without ids.
            }
            String id = registryName != null ? registryName.toString() : "viewer:" + categoryId + "/" + index;
            index++;
            JsonObject entry = RecipeViewers.entry(id, categoryId, "jei", RecipeViewers.viewerExecutor(categoryId));
            JsonArray stations = entry.getAsJsonArray("workstations");
            catalysts.forEach(stations::add);
            if (!visible.contains(recipe)) entry.addProperty("hiddenInViewer", true);
            layouts[0]++;
            Optional<IRecipeLayoutDrawable<T>> layout;
            try {
                layout = recipes.createRecipeLayoutDrawable(category, recipe, focuses.getEmptyFocusGroup());
            } catch (RuntimeException | LinkageError error) {
                layout = Optional.empty();
            }
            if (layout.isPresent()) fillSlots(ingredients, layout.get().getRecipeSlotsView().getSlotViews(), entry);
            sink.add(entry);
        }
    }

    private static void fillSlots(IIngredientManager ingredients, List<IRecipeSlotView> slots, JsonObject entry) {
        JsonArray inputs = entry.getAsJsonArray("inputs");
        JsonArray outputs = entry.getAsJsonArray("outputs");
        JsonArray stations = entry.getAsJsonArray("workstations");
        for (IRecipeSlotView slot : slots) {
            List<ITypedIngredient<?>> values = slot.getAllIngredients().limit(64).toList();
            if (values.isEmpty()) continue;
            Set<String> ids = new LinkedHashSet<>();
            String kind = "item";
            double count = 1;
            for (ITypedIngredient<?> value : values) {
                Converted converted = convert(ingredients, value);
                if (converted == null) continue;
                if (ids.isEmpty()) {
                    kind = converted.kind();
                    count = converted.count();
                }
                ids.add(converted.id());
            }
            if (ids.isEmpty()) continue;
            RecipeIngredientRole role = slot.getRole();
            if (role == RecipeIngredientRole.INPUT && inputs.size() < 64) {
                List<String> options = ids.stream().limit(16).toList();
                inputs.add(RecipeViewers.ingredient(kind, options, ids.size() > 16, count, null));
            } else if (role == RecipeIngredientRole.OUTPUT && outputs.size() < 32) {
                outputs.add(RecipeViewers.output(kind, ids.iterator().next(), count, null));
            } else if (role == RecipeIngredientRole.CATALYST) {
                for (String id : ids) {
                    var station = new com.google.gson.JsonPrimitive(id);
                    if (!stations.contains(station) && stations.size() < 16) stations.add(station);
                }
            }
        }
    }

    private record Converted(String kind, String id, double count) {
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Converted convert(IIngredientManager ingredients, ITypedIngredient<?> typed) {
        Object value = typed.getIngredient();
        if (value instanceof ItemStack stack) {
            if (stack.isEmpty()) return null;
            return new Converted("item", RecipeViewers.itemId(stack), stack.getCount());
        }
        if (value instanceof FluidStack fluid) {
            if (fluid.isEmpty()) return null;
            return new Converted("fluid", BuiltInRegistries.FLUID.getKey(fluid.getFluid()).toString(), fluid.getAmount());
        }
        try {
            IIngredientHelper helper = ingredients.getIngredientHelper((mezz.jei.api.ingredients.IIngredientType) typed.getType());
            ResourceLocation id = helper.getResourceLocation(value);
            String className = value.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
            String kind = className.contains("chemical") || className.contains("gas") ? "chemical" : "other";
            return new Converted(kind, id.toString(), 1);
        } catch (RuntimeException | LinkageError error) {
            return null;
        }
    }
}
