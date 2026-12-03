package io.github.wuhanhao456.wayfellow.forge;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minecraft 1.21 moved recipe ids from {@code Recipe#getId()} to
 * {@link RecipeHolder}. The ported task engine still works on bare recipes, so
 * this keeps an identity index from each recipe back to its holder id.
 */
public final class RecipeCompat {
    private static RecipeManager indexedManager;
    private static int indexedSize = -1;
    private static List<Recipe<?>> indexedRecipes = List.of();
    private static Map<Recipe<?>, ResourceLocation> ids = new IdentityHashMap<>();

    private RecipeCompat() {
    }

    /** Every loaded recipe, including datapack and KubeJS changes, in manager order. */
    public static synchronized List<Recipe<?>> recipes(RecipeManager manager) {
        var holders = manager.getRecipes();
        if (manager != indexedManager || holders.size() != indexedSize) {
            List<Recipe<?>> recipes = new ArrayList<>(holders.size());
            Map<Recipe<?>, ResourceLocation> nextIds = new IdentityHashMap<>(holders.size());
            for (RecipeHolder<?> holder : holders) {
                recipes.add(holder.value());
                nextIds.put(holder.value(), holder.id());
            }
            indexedManager = manager;
            indexedSize = holders.size();
            indexedRecipes = Collections.unmodifiableList(recipes);
            ids = nextIds;
        }
        return indexedRecipes;
    }

    public static synchronized ResourceLocation id(Recipe<?> recipe) {
        ResourceLocation id = ids.get(recipe);
        return id == null ? ResourceLocation.withDefaultNamespace("unknown_recipe") : id;
    }
}
