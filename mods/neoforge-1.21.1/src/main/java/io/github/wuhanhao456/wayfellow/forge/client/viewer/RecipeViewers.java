package io.github.wuhanhao456.wayfellow.forge.client.viewer;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import io.github.wuhanhao456.wayfellow.forge.recipe.RecipeNormalizer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Optional JEI / EMI enrichment for server recipe answers. Neither viewer is a
 * hard dependency: their classes are only touched after {@link ModList} says
 * the mod is loaded, and every failure leaves the server answer unchanged.
 */
public final class RecipeViewers {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static boolean warned;

    private RecipeViewers() {
    }

    public static List<String> installed() {
        List<String> viewers = new ArrayList<>();
        ModList mods = ModList.get();
        if (mods == null) return viewers;
        if (mods.isLoaded("jei")) viewers.add("jei");
        if (mods.isLoaded("emi")) viewers.add("emi");
        if (mods.isLoaded("roughlyenoughitems")) viewers.add("rei");
        return viewers;
    }

    /** Adds catalysts, hidden flags and viewer-only categories to a "recipes" result. */
    public static void enrich(JsonObject query, JsonObject result) {
        if (!result.has("itemId") || !result.has("recipes")) return;
        ResourceLocation key = ResourceLocation.tryParse(result.get("itemId").getAsString());
        if (key == null || !BuiltInRegistries.ITEM.containsKey(key)) return;
        Item item = BuiltInRegistries.ITEM.get(key);
        boolean output = !"input".equals(result.has("role") ? result.get("role").getAsString() : "output");
        int limit = Math.max(1, Math.min(50, query.has("limit") ? query.get("limit").getAsInt() : 20));
        int offset = Math.max(0, query.has("offset") ? query.get("offset").getAsInt() : 0);
        // Viewer-only recipes page after the server's, so look far enough ahead for this page.
        int lookup = Math.min(200, offset + limit * 2);
        List<JsonObject> viewerEntries = null;
        String viewer = null;
        List<String> installed = installed();
        try {
            if (installed.contains("jei")) {
                viewerEntries = JeiRecipeViewer.lookup(new ItemStack(item), output, lookup);
                if (viewerEntries != null) viewer = "jei";
            }
            if (viewerEntries == null && installed.contains("emi")) {
                viewerEntries = EmiRecipeViewer.lookup(new ItemStack(item), output, lookup);
                if (viewerEntries != null) viewer = "emi";
            }
        } catch (RuntimeException | LinkageError | ReflectiveOperationException error) {
            if (!warned) {
                warned = true;
                LOGGER.warn("Recipe viewer lookup failed; continuing with server recipes only", error);
            }
            return;
        }
        if (viewerEntries == null) return;
        String itemId = key.toString();
        merge(result, viewerEntries, viewer, offset, limit, id -> serverIndexes(id, itemId, output));
    }

    /**
     * True when the server index lists this recipe under the queried item, so it
     * belongs to the server answer (possibly on another page). NeoForge 1.21.1
     * syncs the whole RecipeManager to clients, and the client runs the same
     * normalization, so a recipe whose outputs the server could not read is kept
     * from the viewer instead of being lost.
     */
    private static boolean serverIndexes(String recipeId, String itemId, boolean output) {
        ResourceLocation key = ResourceLocation.tryParse(recipeId);
        if (key == null) return false;
        var connection = net.minecraft.client.Minecraft.getInstance().getConnection();
        if (connection == null) return false;
        var holder = connection.getRecipeManager().byKey(key).orElse(null);
        if (holder == null) return false;
        try {
            if (!output) return RecipeNormalizer.inputIndexIds(holder.value()).contains(itemId);
            return RecipeNormalizer.outputIndexIds(RecipeNormalizer.normalize(holder, connection.registryAccess()))
                .contains(itemId);
        } catch (RuntimeException | LinkageError error) {
            return false;
        }
    }

    static void merge(
        JsonObject result,
        List<JsonObject> viewerEntries,
        String viewer,
        int offset,
        int limit,
        java.util.function.Predicate<String> isServerRecipe
    ) {
        JsonArray recipes = result.getAsJsonArray("recipes");
        Map<String, JsonObject> serverById = new HashMap<>();
        for (JsonElement element : recipes) {
            JsonObject recipe = element.getAsJsonObject();
            serverById.put(recipe.get("id").getAsString(), recipe);
        }
        int serverCount = recipes.size();
        int serverTotal = result.has("total") ? result.get("total").getAsInt() : serverCount;
        List<JsonObject> viewerOnly = new ArrayList<>();
        for (JsonObject entry : viewerEntries) {
            String id = entry.get("id").getAsString();
            JsonObject server = serverById.get(id);
            if (server != null) {
                JsonArray stations = server.getAsJsonArray("workstations");
                for (JsonElement station : entry.getAsJsonArray("workstations")) {
                    if (!stations.contains(station) && stations.size() < 16) stations.add(station);
                }
                if (entry.has("hiddenInViewer")) server.add("hiddenInViewer", entry.get("hiddenInViewer"));
                addMissingInputs(server.getAsJsonArray("inputs"), entry.getAsJsonArray("inputs"));
                continue;
            }
            // Viewer-only entries: categories outside the RecipeManager, or recipes the server
            // index could not file under this item. Indexed recipes are left to server paging.
            if (id.startsWith("viewer:") || !isServerRecipe.test(id)) viewerOnly.add(entry);
        }
        // Viewer-only recipes are paged after the server's: positions serverTotal onwards.
        int start = Math.max(0, offset - serverTotal);
        int room = Math.max(0, limit - serverCount);
        for (int index = start; index < viewerOnly.size() && room > 0; index++, room--) {
            recipes.add(viewerOnly.get(index));
        }
        result.addProperty("total", serverTotal + viewerOnly.size());
        result.addProperty("viewer", viewer);
    }

    /**
     * Adds viewer input slots that no server slot covers. Mod recipes often keep
     * fluids, chemicals or extra items outside {@code getIngredients()}, so the
     * server answer can lack inputs the viewer shows. Server slots stay as they
     * are; a viewer slot is added only when it shares no accepted id of the same
     * kind with any server slot.
     */
    static void addMissingInputs(JsonArray serverInputs, JsonArray viewerInputs) {
        if (serverInputs == null || viewerInputs == null) return;
        List<JsonObject> original = new ArrayList<>();
        for (JsonElement element : serverInputs) original.add(element.getAsJsonObject());
        for (JsonElement element : viewerInputs) {
            if (serverInputs.size() >= 64) return;
            JsonObject slot = element.getAsJsonObject();
            boolean covered = false;
            for (JsonObject server : original) {
                if (sameKind(server, slot) && sharesOption(server, slot)) {
                    covered = true;
                    break;
                }
            }
            if (!covered && slot.getAsJsonArray("options").size() > 0) serverInputs.add(slot.deepCopy());
        }
    }

    private static boolean sameKind(JsonObject left, JsonObject right) {
        return left.get("kind").getAsString().equals(right.get("kind").getAsString());
    }

    private static boolean sharesOption(JsonObject left, JsonObject right) {
        JsonArray options = left.getAsJsonArray("options");
        for (JsonElement option : right.getAsJsonArray("options")) {
            if (options.contains(option)) return true;
        }
        return false;
    }

    static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    static JsonObject entry(String id, String type, String source, String executor) {
        JsonObject json = new JsonObject();
        json.addProperty("id", id.length() > 320 ? id.substring(0, 320) : id);
        json.addProperty("type", type.length() > 256 ? type.substring(0, 256) : type);
        json.addProperty("source", source);
        json.add("workstations", new JsonArray());
        json.add("inputs", new JsonArray());
        json.add("outputs", new JsonArray());
        json.addProperty("executor", executor);
        json.addProperty("modification", "unknown");
        json.addProperty("origin", "unknown");
        return json;
    }

    static JsonObject ingredient(String kind, List<String> options, boolean truncated, double count, Float chance) {
        JsonObject json = new JsonObject();
        json.addProperty("kind", kind);
        JsonArray array = new JsonArray();
        options.forEach(array::add);
        json.add("options", array);
        json.addProperty("truncated", truncated);
        json.addProperty("count", count);
        if (chance != null && chance < 1f) json.addProperty("chance", Math.max(0f, chance));
        return json;
    }

    static JsonObject output(String kind, String id, double count, Float chance) {
        JsonObject json = new JsonObject();
        json.addProperty("kind", kind);
        json.addProperty("id", id);
        json.addProperty("count", count);
        if (chance != null && chance < 1f) json.addProperty("chance", Math.max(0f, chance));
        return json;
    }

    /** Executor guess for recipes that only exist in a viewer category. */
    static String viewerExecutor(String categoryId) {
        return categoryId.startsWith("minecraft:") ? "manual" : "unknown";
    }
}
