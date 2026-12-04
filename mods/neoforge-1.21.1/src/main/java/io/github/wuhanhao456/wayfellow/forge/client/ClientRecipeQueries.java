package io.github.wuhanhao456.wayfellow.forge.client;

import io.github.wuhanhao456.wayfellow.forge.WayfellowNetwork;
import io.github.wuhanhao456.wayfellow.forge.client.viewer.RecipeViewers;
import io.github.wuhanhao456.wayfellow.recipe.ItemSearchPolicy;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Client half of recipe queries. Item-name search runs here because only the
 * client has the player's language loaded; recipe and loot lookups are
 * forwarded to the server (the authoritative RecipeManager) and the answer is
 * enriched with JEI/EMI data when one of them is installed.
 */
public final class ClientRecipeQueries {
    private static final long PENDING_TTL_MILLIS = 30_000L;
    private static final int MAX_PENDING = 32;
    private static final Map<String, Pending> PENDING = new ConcurrentHashMap<>();

    private record Pending(JsonObject query, Consumer<JsonObject> reply, long createdAt) {
    }

    private ClientRecipeQueries() {
    }

    public static void handle(JsonObject query, Consumer<JsonObject> reply) {
        String kind = query.has("kind") ? query.get("kind").getAsString() : "";
        if (kind.equals("find-item")) {
            reply.accept(findItems(query));
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getConnection() == null || minecraft.player == null) {
            reply.accept(failure("NOT_IN_WORLD", "玩家还没有进入世界，无法查询配方"));
            return;
        }
        expireStale();
        if (PENDING.size() >= MAX_PENDING) {
            reply.accept(failure("RECIPE_QUERY_BUSY", "配方查询过多，请稍后再试"));
            return;
        }
        String localId = UUID.randomUUID().toString();
        PENDING.put(localId, new Pending(query.deepCopy(), reply, System.currentTimeMillis()));
        JsonObject payload = new JsonObject();
        payload.addProperty("localId", localId);
        payload.add("query", query);
        try {
            WayfellowNetwork.sendToServer("recipe-query", payload);
        } catch (RuntimeException error) {
            PENDING.remove(localId);
            reply.accept(failure("SERVER_BRIDGE_MISSING", "服务器没有安装 Wayfellow 桥接模组，无法读取服务端配方"));
        }
    }

    /** Called on the client thread when the server answers. */
    public static void accept(JsonObject payload) {
        if (!payload.has("localId")) return;
        Pending pending = PENDING.remove(payload.get("localId").getAsString());
        if (pending == null) return;
        payload.remove("localId");
        boolean ok = payload.has("ok") && payload.get("ok").getAsBoolean();
        if (ok && payload.has("result") && payload.get("result").isJsonObject()) {
            try {
                enrich(pending.query(), payload.getAsJsonObject("result"));
            } catch (RuntimeException | LinkageError ignored) {
                // Viewer data is optional; the server answer stands on its own.
            }
        }
        pending.reply().accept(payload);
    }

    public static void clear() {
        for (Pending pending : PENDING.values()) {
            pending.reply().accept(failure("NOT_IN_WORLD", "已离开世界，配方查询取消"));
        }
        PENDING.clear();
    }

    private static void enrich(JsonObject query, JsonObject result) {
        String kind = result.has("kind") ? result.get("kind").getAsString() : "";
        if (kind.equals("status") && result.has("status")) {
            JsonArray viewers = new JsonArray();
            RecipeViewers.installed().forEach(viewers::add);
            result.getAsJsonObject("status").add("viewers", viewers);
            return;
        }
        if (!kind.equals("recipes")) return;
        boolean includeViewer = !query.has("includeViewer") || query.get("includeViewer").getAsBoolean();
        if (!includeViewer) return;
        RecipeViewers.enrich(query, result);
    }

    private static JsonObject findItems(JsonObject query) {
        String text = query.has("query") ? query.get("query").getAsString() : "";
        int limit = Math.max(1, Math.min(100, query.has("limit") ? query.get("limit").getAsInt() : 20));
        record Match(Item item, String id, String name, int score) {
        }
        List<Match> matches = new ArrayList<>();
        for (Item item : BuiltInRegistries.ITEM) {
            if (item == Items.AIR) continue;
            ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
            String name;
            try {
                name = new ItemStack(item).getHoverName().getString();
            } catch (RuntimeException error) {
                name = "";
            }
            int score = ItemSearchPolicy.score(text, key.toString(), name);
            if (score != ItemSearchPolicy.NO_MATCH) matches.add(new Match(item, key.toString(), name, score));
        }
        matches.sort(Comparator.comparingInt(Match::score).thenComparing(Match::id));
        JsonArray items = new JsonArray();
        for (Match match : matches.subList(0, Math.min(limit, matches.size()))) {
            JsonObject entry = new JsonObject();
            entry.addProperty("id", match.id());
            entry.addProperty("name", match.name().length() > 256 ? match.name().substring(0, 256) : match.name());
            entry.addProperty("namespace", match.id().substring(0, match.id().indexOf(':')));
            items.add(entry);
        }
        JsonObject result = new JsonObject();
        result.addProperty("kind", "find-item");
        result.add("items", items);
        JsonObject response = new JsonObject();
        response.addProperty("ok", true);
        response.add("result", result);
        return response;
    }

    private static void expireStale() {
        long now = System.currentTimeMillis();
        PENDING.entrySet().removeIf(entry -> now - entry.getValue().createdAt() > PENDING_TTL_MILLIS);
    }

    static JsonObject failure(String code, String message) {
        JsonObject failure = new JsonObject();
        failure.addProperty("ok", false);
        failure.addProperty("code", code);
        failure.addProperty("message", message);
        return failure;
    }
}
