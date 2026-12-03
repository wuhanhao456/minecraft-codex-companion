package io.github.wuhanhao456.wayfellow.network;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** An ordered list of full entries or references to entities in the preceding snapshot. */
final class NearbyEntityDelta {
    static final String FIELD = "nearbyEntities";
    private static final int MAX_ENTITIES = 64;

    private NearbyEntityDelta() {
    }

    static JsonArray encode(JsonArray previous, JsonArray current) {
        if (previous.size() > MAX_ENTITIES || current.size() > MAX_ENTITIES) return null;
        Map<String, Integer> byId = new HashMap<>();
        for (int i = 0; i < previous.size(); i++) {
            String id = id(previous.get(i));
            if (id == null || byId.put(id, i) != null) return null;
        }

        JsonArray patch = new JsonArray(current.size());
        for (JsonElement element : current) {
            String id = id(element);
            if (id == null) return null;
            Integer index = byId.get(id);
            JsonObject entity = element.getAsJsonObject();
            if (index == null) {
                patch.add(entity);
                continue;
            }
            JsonObject baseline = previous.get(index).getAsJsonObject();
            if (!entity.keySet().containsAll(baseline.keySet())) {
                patch.add(entity);
                continue;
            }

            JsonObject changes = new JsonObject();
            for (var entry : entity.entrySet()) {
                if (!Objects.equals(baseline.get(entry.getKey()), entry.getValue())) {
                    changes.add(entry.getKey(), entry.getValue());
                }
            }
            // [previous index] reuses an entry. [previous index, changes] updates it.
            JsonArray reference = new JsonArray(2);
            reference.add(index);
            if (changes.size() > 0) reference.add(changes);
            patch.add(reference);
        }
        return patch;
    }

    static JsonArray apply(JsonArray previous, JsonArray patch) {
        if (previous == null || previous.size() > MAX_ENTITIES || patch.size() > MAX_ENTITIES) {
            throw new IllegalArgumentException("Invalid nearby entity delta size");
        }
        JsonArray result = new JsonArray(patch.size());
        for (JsonElement entry : patch) {
            if (entry.isJsonObject()) {
                if (id(entry) == null) throw new IllegalArgumentException("Missing nearby entity id");
                result.add(entry);
                continue;
            }
            JsonArray reference = entry.getAsJsonArray();
            if (reference.isEmpty() || reference.size() > 2 || !reference.get(0).getAsJsonPrimitive().isNumber()) {
                throw new IllegalArgumentException("Invalid nearby entity reference");
            }
            int index = reference.get(0).getAsBigDecimal().intValueExact();
            JsonObject baseline = previous.get(index).getAsJsonObject();
            if (reference.size() == 1) {
                result.add(baseline);
                continue;
            }
            JsonObject changes = reference.get(1).getAsJsonObject();
            if (changes.has("id")) throw new IllegalArgumentException("Nearby entity reference changed its id");
            JsonObject entity = new JsonObject();
            baseline.entrySet().forEach(field -> entity.add(field.getKey(), field.getValue()));
            changes.entrySet().forEach(field -> entity.add(field.getKey(), field.getValue()));
            result.add(entity);
        }
        return result;
    }

    private static String id(JsonElement entry) {
        if (!entry.isJsonObject()) return null;
        JsonElement id = entry.getAsJsonObject().get("id");
        return id != null && id.isJsonPrimitive() && id.getAsJsonPrimitive().isString() ? id.getAsString() : null;
    }
}
