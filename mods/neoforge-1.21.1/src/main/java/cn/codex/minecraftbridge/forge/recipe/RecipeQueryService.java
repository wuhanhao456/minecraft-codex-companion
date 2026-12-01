package cn.codex.minecraftbridge.forge.recipe;

import cn.codex.minecraftbridge.recipe.RecipeModificationPolicy;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.JsonOps;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.common.conditions.ICondition;
import org.slf4j.Logger;

import java.io.Reader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Server-side answers for recipe and item-source queries.
 *
 * <p>The server RecipeManager is the source of truth: it already holds every
 * datapack and KubeJS change. Indexes are built on a background thread once per
 * data reload and replaced as soon as the server loads a new RecipeManager.</p>
 */
public final class RecipeQueryService {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int MAX_LIMIT = 50;
    /** Keep bridge messages well below the 1 MiB packet and WebSocket limits. */
    private static final int RESPONSE_CHAR_BUDGET = 600_000;
    /** Status scans parse at most this many recipe files to count modifications. */
    private static final int MODIFICATION_SCAN_LIMIT = 30_000;
    private static final String START_STAMP = Long.toString(System.currentTimeMillis(), 36);
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "codex-recipe-index");
        thread.setDaemon(true);
        return thread;
    });

    private static volatile Index current;

    private RecipeQueryService() {
    }

    /**
     * Answers {@code query} off the server thread and calls {@code reply} back
     * on the server thread with {@code {"ok":..., "result"|"code","message"}}.
     */
    public static void handle(MinecraftServer server, JsonObject query, Consumer<JsonObject> reply) {
        CompletableFuture
            .supplyAsync(() -> answer(server, query), WORKER)
            .whenComplete((result, error) -> server.execute(() -> {
                if (error != null) {
                    LOGGER.warn("Recipe query failed", error);
                    reply.accept(failure("RECIPE_QUERY_FAILED", "配方查询在服务端出错"));
                } else {
                    reply.accept(result);
                }
            }));
    }

    static JsonObject answer(MinecraftServer server, JsonObject query) {
        String kind = string(query, "kind", "");
        Index index = index(server);
        JsonObject result = new JsonObject();
        result.addProperty("kind", kind);
        switch (kind) {
            case "status" -> result.add("status", index.status(server));
            case "recipes" -> {
                Item item = item(string(query, "itemId", ""));
                if (item == null) return failure("ITEM_NOT_FOUND", "找不到物品 " + string(query, "itemId", ""));
                String role = string(query, "role", "output").equals("input") ? "input" : "output";
                int limit = clamp(integer(query, "limit", 20), 1, MAX_LIMIT);
                int offset = clamp(integer(query, "offset", 0), 0, 100_000);
                List<RecipeHolder<?>> matches = index.recipes(BuiltInRegistries.ITEM.getKey(item).toString(), role);
                result.addProperty("fingerprint", index.fingerprint);
                result.addProperty("itemId", BuiltInRegistries.ITEM.getKey(item).toString());
                result.addProperty("role", role);
                result.addProperty("total", matches.size());
                JsonArray recipes = new JsonArray();
                int chars = 0;
                for (int i = offset; i < matches.size() && recipes.size() < limit; i++) {
                    JsonObject entry = index.entry(server, matches.get(i));
                    chars += entry.toString().length();
                    if (chars > RESPONSE_CHAR_BUDGET && !recipes.isEmpty()) break;
                    recipes.add(entry);
                }
                result.add("recipes", recipes);
            }
            case "sources" -> {
                Item item = item(string(query, "itemId", ""));
                if (item == null) return failure("ITEM_NOT_FOUND", "找不到物品 " + string(query, "itemId", ""));
                int limit = clamp(integer(query, "limit", 30), 1, MAX_LIMIT);
                int[] total = new int[1];
                List<LootSourceIndex.Source> sources = index.loot(server).sourcesFor(item, limit, total);
                result.addProperty("fingerprint", index.fingerprint);
                result.addProperty("itemId", BuiltInRegistries.ITEM.getKey(item).toString());
                result.addProperty("total", total[0]);
                result.add("sources", LootSourceIndex.toJson(sources));
            }
            default -> {
                return failure("RECIPE_QUERY_INVALID", "未知的配方查询类型 " + kind);
            }
        }
        JsonObject response = new JsonObject();
        response.addProperty("ok", true);
        response.add("result", result);
        return response;
    }

    public static JsonObject failure(String code, String message) {
        JsonObject failure = new JsonObject();
        failure.addProperty("ok", false);
        failure.addProperty("code", code);
        failure.addProperty("message", message);
        return failure;
    }

    private static Index index(MinecraftServer server) {
        RecipeManager manager = server.getRecipeManager();
        Object lootHolder = server.reloadableRegistries();
        Index existing = current;
        if (existing != null && existing.manager == manager && existing.lootHolder == lootHolder) return existing;
        Index rebuilt = new Index(server, manager, lootHolder);
        current = rebuilt;
        return rebuilt;
    }

    private static Item item(String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        if (key == null || !BuiltInRegistries.ITEM.containsKey(key)) return null;
        Item item = BuiltInRegistries.ITEM.get(key);
        return item == Items.AIR ? null : item;
    }

    private static String string(JsonObject object, String key, String fallback) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : fallback;
    }

    private static int integer(JsonObject object, String key, int fallback) {
        try {
            return object.has(key) ? object.get(key).getAsInt() : fallback;
        } catch (RuntimeException error) {
            return fallback;
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /** All per-reload state. Immutable apart from lazily filled caches. */
    private static final class Index {
        final RecipeManager manager;
        final Object lootHolder;
        final String fingerprint;
        final HolderLookup.Provider registries;
        final boolean kubejsLoaded;
        final Map<String, List<RecipeHolder<?>>> byOutput = new HashMap<>();
        final Map<String, List<RecipeHolder<?>>> byInput = new HashMap<>();
        final Map<ResourceLocation, RecipeNormalizer.Normalized> normalized = new ConcurrentHashMap<>();
        final Map<ResourceLocation, RecipeModificationPolicy.Verdict> verdicts = new ConcurrentHashMap<>();
        final int recipeCount;
        final int recipeTypes;
        volatile LootSourceIndex loot;
        volatile JsonObject summary;

        Index(MinecraftServer server, RecipeManager manager, Object lootHolder) {
            this.manager = manager;
            this.lootHolder = lootHolder;
            this.registries = server.registryAccess();
            this.kubejsLoaded = ModList.get() != null && ModList.get().isLoaded("kubejs");
            Collection<RecipeHolder<?>> holders = manager.getRecipes();
            Set<Object> types = new HashSet<>();
            for (RecipeHolder<?> holder : holders) {
                types.add(holder.value().getType());
                RecipeNormalizer.Normalized entry;
                try {
                    entry = RecipeNormalizer.normalize(holder, registries);
                } catch (RuntimeException | LinkageError error) {
                    continue;
                }
                normalized.put(holder.id(), entry);
                for (RecipeNormalizer.Output output : entry.outputs()) {
                    if (output.kind().equals("item")) {
                        byOutput.computeIfAbsent(output.id(), ignored -> new ArrayList<>()).add(holder);
                    }
                }
                Set<String> inputIds = new LinkedHashSet<>();
                try {
                    for (Ingredient ingredient : holder.value().getIngredients()) {
                        if (ingredient == null || ingredient.isEmpty()) continue;
                        inputIds.addAll(RecipeNormalizer.ingredientItemIds(ingredient, 4096));
                    }
                } catch (RuntimeException ignored) {
                    // Recipes with broken ingredients are still listed by output.
                }
                for (String id : inputIds) byInput.computeIfAbsent(id, ignored -> new ArrayList<>()).add(holder);
            }
            this.recipeCount = holders.size();
            this.recipeTypes = types.size();
            this.fingerprint = START_STAMP + "-" + Integer.toHexString(System.identityHashCode(manager))
                + Integer.toHexString(System.identityHashCode(lootHolder)) + "-" + recipeCount;
            // Simple recipes first: fewer inputs and NPC-executable types sort ahead.
            byOutput.values().forEach(list -> list.sort((left, right) -> compare(left, right)));
            LOGGER.info("Indexed {} recipes of {} types for recipe queries", recipeCount, recipeTypes);
        }

        private int compare(RecipeHolder<?> left, RecipeHolder<?> right) {
            RecipeNormalizer.Normalized a = normalized.get(left.id());
            RecipeNormalizer.Normalized b = normalized.get(right.id());
            if (a == null || b == null) return 0;
            int executor = Integer.compare(a.classification().executor().ordinal(), b.classification().executor().ordinal());
            if (executor != 0) return executor;
            return Integer.compare(a.inputs().size(), b.inputs().size());
        }

        List<RecipeHolder<?>> recipes(String itemId, String role) {
            return (role.equals("input") ? byInput : byOutput).getOrDefault(itemId, List.of());
        }

        JsonObject entry(MinecraftServer server, RecipeHolder<?> holder) {
            RecipeNormalizer.Normalized entry = normalized.get(holder.id());
            if (entry == null) entry = RecipeNormalizer.normalize(holder, registries);
            JsonObject json = entry.toJson();
            RecipeModificationPolicy.Verdict verdict = verdict(server.getResourceManager(), entry);
            json.addProperty("modification", verdict.modification());
            json.addProperty("origin", verdict.origin());
            return json;
        }

        RecipeModificationPolicy.Verdict verdict(ResourceManager resources, RecipeNormalizer.Normalized entry) {
            return verdicts.computeIfAbsent(entry.id(), id -> classify(resources, entry));
        }

        private RecipeModificationPolicy.Verdict classify(ResourceManager resources, RecipeNormalizer.Normalized entry) {
            ResourceLocation id = entry.id();
            ResourceLocation file = id.withPath(path -> "recipe/" + path + ".json");
            List<Resource> stack;
            try {
                stack = resources.getResourceStack(file);
            } catch (RuntimeException error) {
                return new RecipeModificationPolicy.Verdict("unknown", "unknown");
            }
            String loaded = entry.signature();
            if (stack.isEmpty()) {
                return RecipeModificationPolicy.classify(id.getNamespace(), false, null, "mod", null, "mod", loaded, kubejsLoaded);
            }
            Resource bottom = stack.get(0);
            Resource top = stack.get(stack.size() - 1);
            String originalSignature = parseSignature(id, bottom);
            String topSignature = top == bottom ? originalSignature : parseSignature(id, top);
            return RecipeModificationPolicy.classify(
                id.getNamespace(),
                true,
                originalSignature,
                RecipeModificationPolicy.packOrigin(bottom.sourcePackId()),
                topSignature,
                RecipeModificationPolicy.packOrigin(top.sourcePackId()),
                loaded,
                kubejsLoaded
            );
        }

        private String parseSignature(ResourceLocation id, Resource resource) {
            try (Reader reader = resource.openAsReader()) {
                JsonElement json = JsonParser.parseReader(reader);
                RegistryOps<JsonElement> ops = new ConditionalOps<>(
                    RegistryOps.create(JsonOps.INSTANCE, registries),
                    ICondition.IContext.EMPTY
                );
                Optional<? extends Optional<? extends net.neoforged.neoforge.common.conditions.WithConditions<Recipe<?>>>> parsed =
                    Recipe.CONDITIONAL_CODEC.parse(ops, json).result();
                if (parsed.isEmpty() || parsed.get().isEmpty()) return null;
                Recipe<?> recipe = parsed.get().get().carrier();
                return RecipeNormalizer.normalize(id, recipe, registries).signature();
            } catch (Exception | LinkageError error) {
                return null;
            }
        }

        LootSourceIndex loot(MinecraftServer server) {
            LootSourceIndex existing = loot;
            if (existing != null) return existing;
            LootSourceIndex built = LootSourceIndex.build(server);
            loot = built;
            return built;
        }

        JsonObject status(MinecraftServer server) {
            JsonObject cached = summary;
            if (cached == null) {
                cached = buildSummary(server);
                summary = cached;
            }
            JsonObject status = cached.deepCopy();
            status.addProperty("lootTableCount", loot(server).tableCount());
            return status;
        }

        private JsonObject buildSummary(MinecraftServer server) {
            ResourceManager resources = server.getResourceManager();
            Set<ResourceLocation> files = new HashSet<>();
            try {
                for (ResourceLocation file : resources.listResources("recipe", path -> path.getPath().endsWith(".json")).keySet()) {
                    String path = file.getPath();
                    String recipePath = path.substring("recipe/".length(), path.length() - ".json".length());
                    if (recipePath.startsWith("_")) continue;
                    files.add(ResourceLocation.fromNamespaceAndPath(file.getNamespace(), recipePath));
                }
            } catch (RuntimeException error) {
                LOGGER.warn("Could not list recipe files", error);
            }
            int added = 0;
            int modified = 0;
            int scanned = 0;
            for (RecipeNormalizer.Normalized entry : normalized.values()) {
                if (!files.contains(entry.id())) {
                    added++;
                    continue;
                }
                if (scanned >= MODIFICATION_SCAN_LIMIT) continue;
                scanned++;
                if ("modified".equals(verdict(resources, entry).modification())) modified++;
            }
            List<String> removedSample = new ArrayList<>();
            int removed = 0;
            for (ResourceLocation file : files) {
                if (normalized.containsKey(file)) continue;
                removed++;
                if (removedSample.size() < 20) removedSample.add(file.toString());
            }
            removedSample.sort(String::compareTo);
            JsonObject status = new JsonObject();
            status.addProperty("fingerprint", fingerprint);
            status.addProperty("gameVersion", SharedConstants.getCurrentVersion().getName());
            status.addProperty("recipeCount", recipeCount);
            status.addProperty("recipeTypes", recipeTypes);
            status.addProperty("added", added);
            status.addProperty("modified", modified);
            status.addProperty("removed", removed);
            status.addProperty("scanComplete", scanned + added >= normalized.size());
            JsonArray sample = new JsonArray();
            removedSample.forEach(sample::add);
            status.add("removedSample", sample);
            status.addProperty("kubejsLoaded", kubejsLoaded);
            status.add("viewers", new JsonArray());
            return status;
        }
    }
}
