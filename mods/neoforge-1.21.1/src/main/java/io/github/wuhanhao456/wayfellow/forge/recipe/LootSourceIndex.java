package io.github.wuhanhao456.wayfellow.forge.recipe;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ReloadableServerRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.entity.EntityType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reverse index from item to the loot tables that can drop it.
 *
 * <p>Each loot table is encoded back to JSON through its public codec and the
 * entry tree is scanned for item and tag entries, so no private fields are
 * touched. This is a static view: drops injected only at runtime by global
 * loot modifiers (for example LootJS) are not visible.</p>
 */
public final class LootSourceIndex {
    public record Source(String lootTable, String kind, String sourceId, String viaTag) {
        JsonObject toJson() {
            JsonObject json = new JsonObject();
            json.addProperty("lootTable", lootTable);
            json.addProperty("kind", kind);
            if (sourceId != null) json.addProperty("sourceId", sourceId);
            if (viaTag != null) json.addProperty("viaTag", viaTag);
            return json;
        }
    }

    private final Map<String, List<String>> tablesByItem;
    private final Map<String, List<String>> tablesByTag;
    private final Map<String, String> blockByTable;
    private final Map<String, String> entityByTable;
    private final int tableCount;

    private LootSourceIndex(
        Map<String, List<String>> tablesByItem,
        Map<String, List<String>> tablesByTag,
        Map<String, String> blockByTable,
        Map<String, String> entityByTable,
        int tableCount
    ) {
        this.tablesByItem = tablesByItem;
        this.tablesByTag = tablesByTag;
        this.blockByTable = blockByTable;
        this.entityByTable = entityByTable;
        this.tableCount = tableCount;
    }

    public int tableCount() {
        return tableCount;
    }

    public static LootSourceIndex build(MinecraftServer server) {
        ReloadableServerRegistries.Holder registries = server.reloadableRegistries();
        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        Map<String, Set<String>> byItem = new HashMap<>();
        Map<String, Set<String>> byTag = new HashMap<>();
        int count = 0;
        for (ResourceLocation tableId : registries.getKeys(Registries.LOOT_TABLE)) {
            LootTable table;
            try {
                table = registries.getLootTable(ResourceKey.create(Registries.LOOT_TABLE, tableId));
            } catch (RuntimeException error) {
                continue;
            }
            if (table == null || table == LootTable.EMPTY) continue;
            count++;
            JsonElement encoded;
            try {
                encoded = LootTable.DIRECT_CODEC.encodeStart(ops, table).result().orElse(null);
            } catch (RuntimeException error) {
                encoded = null;
            }
            if (encoded == null) continue;
            scan(encoded, tableId.toString(), byItem, byTag, 0);
        }
        Map<String, String> blocks = new HashMap<>();
        for (Block block : BuiltInRegistries.BLOCK) {
            try {
                blocks.putIfAbsent(block.getLootTable().location().toString(), BuiltInRegistries.BLOCK.getKey(block).toString());
            } catch (RuntimeException ignored) {
                // Blocks without loot tables.
            }
        }
        Map<String, String> entities = new HashMap<>();
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            try {
                entities.putIfAbsent(type.getDefaultLootTable().location().toString(), BuiltInRegistries.ENTITY_TYPE.getKey(type).toString());
            } catch (RuntimeException ignored) {
                // Entity types without loot tables.
            }
        }
        return new LootSourceIndex(freeze(byItem), freeze(byTag), blocks, entities, count);
    }

    private static Map<String, List<String>> freeze(Map<String, Set<String>> source) {
        Map<String, List<String>> frozen = new HashMap<>(source.size());
        source.forEach((key, value) -> frozen.put(key, List.copyOf(value)));
        return frozen;
    }

    private static void scan(
        JsonElement element,
        String table,
        Map<String, Set<String>> byItem,
        Map<String, Set<String>> byTag,
        int depth
    ) {
        if (element == null || depth > 32) return;
        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) scan(child, table, byItem, byTag, depth + 1);
            return;
        }
        if (!element.isJsonObject()) return;
        JsonObject object = element.getAsJsonObject();
        if (object.has("type") && object.has("name") && object.get("name").isJsonPrimitive()) {
            String type = object.get("type").getAsString();
            String name = object.get("name").getAsString();
            if (type.equals("minecraft:item") || type.equals("item")) {
                byItem.computeIfAbsent(name, ignored -> new LinkedHashSet<>()).add(table);
            } else if (type.equals("minecraft:tag") || type.equals("tag")) {
                byTag.computeIfAbsent(name, ignored -> new LinkedHashSet<>()).add(table);
            }
        }
        // Walk pools, entries, children and nested inline tables. Functions and
        // conditions are skipped: they never introduce new item entries.
        for (String key : List.of("pools", "entries", "children", "value")) {
            if (object.has(key)) scan(object.get(key), table, byItem, byTag, depth + 1);
        }
    }

    public List<Source> sourcesFor(Item item, int limit, int[] totalOut) {
        String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
        List<Source> sources = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String table : tablesByItem.getOrDefault(itemId, List.of())) {
            if (seen.add(table)) sources.add(source(table, null));
        }
        for (var tag : item.builtInRegistryHolder().tags().toList()) {
            String tagId = tag.location().toString();
            for (String table : tablesByTag.getOrDefault(tagId, List.of())) {
                if (seen.add(table)) sources.add(source(table, "#" + tagId));
            }
        }
        sources.sort((left, right) -> Integer.compare(kindRank(left.kind()), kindRank(right.kind())));
        totalOut[0] = sources.size();
        return sources.size() <= limit ? sources : List.copyOf(sources.subList(0, limit));
    }

    private Source source(String table, String viaTag) {
        String block = blockByTable.get(table);
        if (block != null) return new Source(table, "block", block, viaTag);
        String entity = entityByTable.get(table);
        if (entity != null) return new Source(table, "entity", entity, viaTag);
        String path = table.contains(":") ? table.substring(table.indexOf(':') + 1) : table;
        String kind;
        if (path.startsWith("chests/")) kind = "chest";
        else if (path.startsWith("gameplay/fishing")) kind = "fishing";
        else if (path.startsWith("archaeology/")) kind = "archaeology";
        else if (path.startsWith("gameplay/")) kind = "gameplay";
        else if (path.startsWith("blocks/")) kind = "block";
        else if (path.startsWith("entities/")) kind = "entity";
        else kind = "other";
        return new Source(table, kind, null, viaTag);
    }

    private static int kindRank(String kind) {
        return switch (kind) {
            case "block" -> 0;
            case "entity" -> 1;
            case "fishing" -> 2;
            case "gameplay" -> 3;
            case "archaeology" -> 4;
            case "chest" -> 5;
            default -> 6;
        };
    }

    static JsonArray toJson(List<Source> sources) {
        JsonArray array = new JsonArray();
        for (Source source : sources) array.add(source.toJson());
        return array;
    }
}
