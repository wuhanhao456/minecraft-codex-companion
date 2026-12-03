package io.github.wuhanhao456.wayfellow.network;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

/** Snapshot packets on the Minecraft connection. The local MCP bridge still sees complete snapshots. */
public final class SnapshotWire {
    public static final String FULL = "snapshot";
    public static final String DELTA = "snapshot-delta";
    private static final String SUPPORT = "snapshotDeltaV1";
    private static final String NEARBY_SUPPORT = "nearbyEntityDeltaV1";
    private static final int MAX_DELTAS_BEFORE_FULL = 39;

    private SnapshotWire() {
    }

    public static JsonObject request() {
        JsonObject payload = new JsonObject();
        payload.addProperty(SUPPORT, true);
        payload.addProperty(NEARBY_SUPPORT, true);
        return payload;
    }

    public record Frame(String type, String payload) {
    }

    /** One baseline per game connection, including across player respawns. All calls run on the game server thread. */
    public static final class Publisher<C> {
        private final Map<C, Encoder> encoders = new WeakHashMap<>();

        public void negotiate(C connection, JsonObject request) {
            if (connection != null && enabled(request, SUPPORT)) {
                Encoder encoder = encoders.computeIfAbsent(connection, ignored -> new Encoder());
                encoder.nearbyEntityDelta = enabled(request, NEARBY_SUPPORT);
            }
        }

        public Frame publish(C connection, JsonObject snapshot, boolean forceFull) {
            Encoder encoder = encoders.get(connection);
            return encoder == null ? new Frame(FULL, snapshot.toString()) : encoder.encode(snapshot, forceFull);
        }
    }

    private static final class Encoder {
        private JsonObject previous;
        private int deltas;
        private boolean nearbyEntityDelta;

        Frame encode(JsonObject current, boolean forceFull) {
            // Use a keyframe on dimension/NPC changes and periodically to bound recovery time.
            if (forceFull || previous == null || deltas >= MAX_DELTAS_BEFORE_FULL
                || !sameActor(previous, current) || sequence(current) <= sequence(previous)) {
                return full(current);
            }

            JsonObject changes = new JsonObject();
            for (var entry : current.entrySet()) {
                if (!Objects.equals(previous.get(entry.getKey()), entry.getValue())) {
                    changes.add(entry.getKey(), entry.getValue());
                }
            }
            JsonArray removed = new JsonArray();
            for (String field : previous.keySet()) {
                if (!current.has(field)) removed.add(field);
            }
            JsonObject delta = new JsonObject();
            delta.addProperty("base", sequence(previous));
            delta.add("changes", changes);
            if (!removed.isEmpty()) delta.add("removed", removed);
            if (nearbyEntityDelta && changes.get(NearbyEntityDelta.FIELD) instanceof JsonArray entities
                && previous.get(NearbyEntityDelta.FIELD) instanceof JsonArray baseline) {
                JsonArray patch = NearbyEntityDelta.encode(baseline, entities);
                if (patch != null && patch.toString().length() < entities.toString().length()) {
                    changes.remove(NearbyEntityDelta.FIELD);
                    delta.add(NearbyEntityDelta.FIELD, patch);
                }
            }

            String encoded = delta.toString();
            String complete = current.toString();
            previous = current;
            if (encoded.length() >= complete.length()) {
                deltas = 0;
                return new Frame(FULL, complete);
            }
            deltas++;
            return new Frame(DELTA, encoded);
        }

        private Frame full(JsonObject current) {
            previous = current;
            deltas = 0;
            return new Frame(FULL, current.toString());
        }
    }

    /** Applies changes only to the baseline named by the server, leaving it intact on failure. */
    public static JsonObject applyDelta(JsonObject previous, JsonObject delta) {
        if (previous == null || !delta.has("base") || !delta.has("changes")) return null;
        try {
            long base = delta.get("base").getAsLong();
            if (sequence(previous) != base) return null;
            JsonObject changes = delta.getAsJsonObject("changes");
            JsonObject result = new JsonObject();
            previous.entrySet().forEach(entry -> result.add(entry.getKey(), entry.getValue()));
            changes.entrySet().forEach(entry -> result.add(entry.getKey(), entry.getValue()));
            JsonElement nearby = delta.get(NearbyEntityDelta.FIELD);
            if (nearby != null) {
                if (changes.has(NearbyEntityDelta.FIELD)) return null;
                result.add(NearbyEntityDelta.FIELD, NearbyEntityDelta.apply(
                    previous.getAsJsonArray(NearbyEntityDelta.FIELD), nearby.getAsJsonArray()
                ));
            }
            if (delta.has("removed")) {
                for (JsonElement name : delta.getAsJsonArray("removed")) {
                    String field = name.getAsString();
                    if (nearby != null && NearbyEntityDelta.FIELD.equals(field)) return null;
                    result.remove(field);
                }
            }
            return sequence(result) > base && sameActor(previous, result) ? result : null;
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    public static final class Subscriber {
        private static final int STALE_AFTER_TICKS = 100;
        private static final int REPAIR_COOLDOWN_TICKS = 20;
        private volatile JsonObject current;
        private int lastUpdateTick;
        private int nextRequestTick;

        public void reset() {
            current = null;
            lastUpdateTick = 0;
            nextRequestTick = 0;
        }

        public JsonObject current() {
            return current;
        }

        public boolean isStale(int tick) {
            return current != null && tick - lastUpdateTick >= STALE_AFTER_TICKS;
        }

        public boolean tryRequest(int tick) {
            if (tick < nextRequestTick) return false;
            nextRequestTick = tick + REPAIR_COOLDOWN_TICKS;
            return true;
        }

        public void acceptFull(JsonObject payload, int tick) {
            current = payload;
            lastUpdateTick = tick;
        }

        public boolean acceptDelta(JsonObject payload, int tick) {
            JsonObject updated = applyDelta(current, payload);
            if (updated == null) return false;
            acceptFull(updated, tick);
            return true;
        }
    }

    private static long sequence(JsonObject snapshot) {
        return snapshot.get("sequence").getAsLong();
    }

    private static boolean enabled(JsonObject request, String flag) {
        JsonElement value = request.get(flag);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() && value.getAsBoolean();
    }

    private static boolean sameActor(JsonObject a, JsonObject b) {
        return Objects.equals(a.get("worldId"), b.get("worldId"))
            && Objects.equals(a.get("dimension"), b.get("dimension"))
            && Objects.equals(a.get("npcEntityUuid"), b.get("npcEntityUuid"));
    }
}
