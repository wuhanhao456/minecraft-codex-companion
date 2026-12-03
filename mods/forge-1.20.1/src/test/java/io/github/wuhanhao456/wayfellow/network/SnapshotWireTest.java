package io.github.wuhanhao456.wayfellow.network;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.UUID;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.*;

class SnapshotWireTest {
    @Test
    void legacyAndSeparateConnectionsGetTheirOwnBaselines() {
        var publisher = new SnapshotWire.Publisher<String>();
        publisher.negotiate("alex", SnapshotWire.request());
        publisher.negotiate("steve", new JsonObject());
        assertEquals(SnapshotWire.FULL, publisher.publish("alex", snapshot(10, "alex"), false).type());
        assertEquals(SnapshotWire.FULL, publisher.publish("steve", snapshot(20, "steve"), false).type());
        SnapshotWire.Frame alexDelta = publisher.publish("alex", snapshot(30, "alex"), false);
        assertEquals(SnapshotWire.DELTA, alexDelta.type());
        assertEquals(10, json(alexDelta).get("base").getAsLong());
        assertEquals(SnapshotWire.FULL, publisher.publish("steve", snapshot(40, "steve"), false).type());

        publisher.negotiate("alex-reconnected", SnapshotWire.request());
        assertEquals(SnapshotWire.FULL, publisher.publish("alex-reconnected", snapshot(50, "alex"), false).type());
        assertEquals(30, json(publisher.publish("alex", snapshot(60, "alex"), false)).get("base").getAsLong());
    }

    @Test
    void reconstructsChangesAndRemovalsAcrossNonConsecutiveSequences() {
        var publisher = new SnapshotWire.Publisher<String>();
        publisher.negotiate("alex", SnapshotWire.request());
        JsonObject first = snapshot(1, "alex");
        first.add("dragonState", new JsonObject());
        JsonObject second = snapshot(12, "alex");
        second.getAsJsonArray("inventory").get(0).getAsJsonObject().addProperty("count", 57);
        publisher.publish("alex", first, false);
        SnapshotWire.Frame frame = publisher.publish("alex", second, false);

        assertEquals(SnapshotWire.DELTA, frame.type());
        assertEquals(second, SnapshotWire.applyDelta(first, json(frame)));
        assertTrue(first.has("dragonState"));
        assertEquals(64, first.getAsJsonArray("inventory").get(0).getAsJsonObject().get("count").getAsInt());
        assertNull(SnapshotWire.applyDelta(snapshot(2, "alex"), json(frame)));
        assertNull(SnapshotWire.applyDelta(first, JsonParser.parseString("{\"base\":1,\"changes\":[]}").getAsJsonObject()));
    }

    @Test
    void sendsAFullSnapshotAfterDimensionChangesAndExplicitRequests() {
        var publisher = new SnapshotWire.Publisher<String>();
        publisher.negotiate("alex", SnapshotWire.request());
        publisher.publish("alex", snapshot(1, "alex"), false);
        JsonObject moved = snapshot(2, "alex");
        moved.addProperty("dimension", "minecraft:the_nether");
        assertEquals(SnapshotWire.FULL, publisher.publish("alex", moved, false).type());

        JsonObject repaired = moved.deepCopy();
        repaired.addProperty("sequence", 3);
        assertEquals(SnapshotWire.FULL, publisher.publish("alex", repaired, true).type());
        JsonObject next = repaired.deepCopy();
        next.addProperty("sequence", 4);
        SnapshotWire.Frame delta = publisher.publish("alex", next, false);
        assertEquals(SnapshotWire.DELTA, delta.type());
        assertEquals(next, SnapshotWire.applyDelta(repaired, json(delta)));
    }

    @Test
    void limitsRepairTrafficAndRecoversAfterMissingBaseline() {
        var publisher = new SnapshotWire.Publisher<String>();
        var subscriber = new SnapshotWire.Subscriber();
        publisher.negotiate("alex", SnapshotWire.request());
        subscriber.acceptFull(json(publisher.publish("alex", snapshot(1, "alex"), false)), 1);

        publisher.publish("alex", snapshot(2, "alex"), false);
        assertFalse(subscriber.acceptDelta(json(publisher.publish("alex", snapshot(3, "alex"), false)), 15));
        assertEquals(1, subscriber.current().get("sequence").getAsInt());
        assertTrue(subscriber.tryRequest(15));
        assertFalse(subscriber.tryRequest(16));
        assertTrue(subscriber.tryRequest(35));

        subscriber.acceptFull(json(publisher.publish("alex", snapshot(4, "alex"), true)), 35);
        assertTrue(subscriber.acceptDelta(json(publisher.publish("alex", snapshot(5, "alex"), false)), 45));
        assertFalse(subscriber.isStale(144));
        assertTrue(subscriber.isStale(145));
        subscriber.reset();
        assertNull(subscriber.current());
    }

    @Test
    void negotiatesEntityReferencesAndPreservesOrderAndFields() {
        var publisher = new SnapshotWire.Publisher<String>();
        publisher.negotiate("compact", SnapshotWire.request());
        publisher.negotiate("v1", v1Request());

        JsonObject first = snapshot(1, "alex");
        JsonObject sheep = entity(1, 21, 14);
        JsonObject villager = entity(2, 22, 16);
        JsonObject cow = entity(3, 23, 18);
        first.add("nearbyEntities", entities(sheep, villager, cow, entity(4, 24, 21)));
        publisher.publish("compact", first, false);
        publisher.publish("v1", first, false);

        JsonObject second = snapshot(2, "alex");
        JsonObject moved = villager.deepCopy();
        moved.getAsJsonObject("position").addProperty("x", 22.75);
        JsonObject lostHealth = cow.deepCopy();
        lostHealth.remove("health");
        second.add("nearbyEntities", entities(moved, entity(5, 15, 20), sheep, lostHealth));

        SnapshotWire.Frame compact = publisher.publish("compact", second, false);
        SnapshotWire.Frame legacy = publisher.publish("v1", second, false);
        assertEquals(SnapshotWire.DELTA, compact.type());
        assertEquals(SnapshotWire.DELTA, legacy.type());
        assertTrue(json(compact).has("nearbyEntities"));
        assertFalse(json(legacy).has("nearbyEntities"));
        assertEquals(second.get("nearbyEntities"), json(legacy).getAsJsonObject("changes").get("nearbyEntities"));
        assertEquals(second, SnapshotWire.applyDelta(first, json(compact)));
        assertEquals(second, SnapshotWire.applyDelta(first, json(legacy)));
        assertEquals(22, villager.getAsJsonObject("position").get("x").getAsInt());
        assertTrue(cow.has("health"));

        JsonObject replaced = snapshot(3, "alex");
        replaced.add("nearbyEntities", entities(entity(6, 8, 3)));
        JsonObject replacementDelta = json(publisher.publish("compact", replaced, false));
        assertFalse(replacementDelta.has("nearbyEntities"));
        assertEquals(replaced, SnapshotWire.applyDelta(second, replacementDelta));

        JsonObject empty = snapshot(4, "alex");
        empty.add("nearbyEntities", new JsonArray());
        assertEquals(empty, SnapshotWire.applyDelta(replaced, json(publisher.publish("compact", empty, false))));
    }

    @Test
    void rejectsMalformedEntityReferencesWithoutTouchingTheBaseline() {
        JsonObject first = snapshot(1, "alex");
        first.add("nearbyEntities", entities(entity(1, 8, 3)));
        var subscriber = new SnapshotWire.Subscriber();
        subscriber.acceptFull(first, 1);

        for (String reference : new String[]{"[1]", "[-1]", "[0.5]", "[\"0\"]", "[0,[]]", "[0,{\"id\":\"different\"}]", "{}"}) {
            JsonObject delta = JsonParser.parseString("{\"base\":1,\"changes\":{\"sequence\":2},\"nearbyEntities\":[" + reference + "]}")
                .getAsJsonObject();
            assertFalse(subscriber.acceptDelta(delta, 2), reference);
            assertSame(first, subscriber.current());
        }
    }

    @Test
    void reducesPayloadEvenWithVanillaStylePacketCompression() {
        var publisher = new SnapshotWire.Publisher<String>();
        publisher.negotiate("alex", SnapshotWire.request());
        long oldRaw = 0, newRaw = 0, oldCompressed = 0, newCompressed = 0;
        int fullFrames = 0;
        for (int seq = 1; seq <= 120; seq++) {
            JsonObject snapshot = snapshot(seq, "alex");
            String full = snapshot.toString();
            SnapshotWire.Frame frame = publisher.publish("alex", snapshot, false);
            if (frame.type().equals(SnapshotWire.FULL)) fullFrames++;
            oldRaw += bytes(full);
            newRaw += bytes(frame.payload());
            oldCompressed += compressedBytes(full);
            newCompressed += compressedBytes(frame.payload());
        }
        assertEquals(3, fullFrames, "periodically send a complete snapshot");
        assertTrue(newRaw < oldRaw * 0.25, "send far fewer JSON bytes when stock is stable");
        assertTrue(newCompressed < oldCompressed * 0.50, "deltas also help when Minecraft compresses full packets");
        System.out.printf("Snapshot benchmark (120 synthetic updates): JSON %d -> %d bytes, zlib threshold 256: %d -> %d bytes%n",
            oldRaw, newRaw, oldCompressed, newCompressed);
    }

    @Test
    void movingEntitiesNeedLessBandwidthThanTopLevelDeltas() {
        var publisher = new SnapshotWire.Publisher<String>();
        publisher.negotiate("v1", v1Request());
        publisher.negotiate("compact", SnapshotWire.request());
        long oldRaw = 0, newRaw = 0, oldCompressed = 0, newCompressed = 0;
        var subscriber = new SnapshotWire.Subscriber();
        for (int seq = 1; seq <= 120; seq++) {
            JsonObject snapshot = crowdedSnapshot(seq);
            SnapshotWire.Frame legacy = publisher.publish("v1", snapshot, false);
            SnapshotWire.Frame compact = publisher.publish("compact", snapshot, false);
            assertEquals(legacy.type(), compact.type());
            if (compact.type().equals(SnapshotWire.FULL)) subscriber.acceptFull(json(compact), seq);
            else assertTrue(subscriber.acceptDelta(json(compact), seq));
            assertEquals(snapshot, subscriber.current());
            oldRaw += bytes(legacy.payload());
            newRaw += bytes(compact.payload());
            oldCompressed += compressedBytes(legacy.payload());
            newCompressed += compressedBytes(compact.payload());
        }
        System.out.printf("Crowded snapshot benchmark (120 synthetic updates): JSON %d -> %d bytes, zlib threshold 256: %d -> %d bytes%n",
            oldRaw, newRaw, oldCompressed, newCompressed);
        assertTrue(newRaw < oldRaw * 0.70);
        assertTrue(newCompressed < oldCompressed * 0.80);
    }

    @Test
    void reusesFacilityOffsetsWithoutChangingTheObservationRadius() {
        var offsets = FacilityScanOrder.within(32);
        assertEquals(33 * 9 * 33, offsets.size());
        assertEquals(new FacilityScanOrder.Offset(0, 0, 0), offsets.get(0));
        assertEquals(new FacilityScanOrder.Offset(0, 0, -1), offsets.get(1));
        assertSame(offsets, FacilityScanOrder.within(16));
        assertEquals(9 * 9 * 9, FacilityScanOrder.within(0).size());
        for (int i = 1; i < offsets.size(); i++) {
            assertTrue(offsets.get(i - 1).distanceSquared() <= offsets.get(i).distanceSquared());
        }
    }

    private static JsonObject snapshot(int seq, String owner) {
        JsonObject snapshot = new JsonObject();
        snapshot.addProperty("sequence", seq);
        snapshot.addProperty("capturedAt", Instant.ofEpochMilli(1_796_165_000_123L + seq * 500L).toString());
        snapshot.addProperty("dimension", "minecraft:overworld");
        snapshot.addProperty("worldId", "world");
        snapshot.addProperty("npcEntityUuid", owner);
        snapshot.addProperty("timeOfDay", 6_000 + seq * 10);
        JsonObject position = new JsonObject();
        position.addProperty("x", 26.0 + seq * 0.31);
        position.addProperty("y", 64);
        position.addProperty("z", -42);
        snapshot.add("position", position);
        JsonArray inventory = new JsonArray();
        for (int slot = 0; slot < 27; slot++) {
            JsonObject item = new JsonObject();
            item.addProperty("id", "example_mod:component_" + slot + "_for_assembler");
            item.addProperty("displayName", "Machine component " + slot);
            item.addProperty("slot", slot);
            item.addProperty("slotType", "backpack");
            item.addProperty("count", 64);
            inventory.add(item);
        }
        snapshot.add("inventory", inventory);
        return snapshot;
    }

    private static JsonObject v1Request() {
        JsonObject request = new JsonObject();
        request.addProperty("snapshotDeltaV1", true);
        return request;
    }

    private static JsonObject crowdedSnapshot(int sequence) {
        JsonObject snapshot = snapshot(sequence, "alex");
        var nearby = new ArrayList<JsonObject>();
        for (int i = 0; i < 64; i++) {
            double x = 10 + (i * 13 % 41) + (i % 3 == 0 ? 0 : Math.sin(sequence * 0.2 + i));
            double distance = Math.hypot(x - (26.0 + sequence * 0.31), i * 0.35);
            nearby.add(entity(i, x, distance));
        }
        nearby.sort(Comparator.comparingDouble(entity -> entity.get("distance").getAsDouble()));
        snapshot.add("nearbyEntities", entities(nearby.toArray(JsonObject[]::new)));
        return snapshot;
    }

    private static JsonObject entity(int id, double x, double distance) {
        JsonObject entity = new JsonObject();
        entity.addProperty("id", UUID.nameUUIDFromBytes(("fixture-" + id).getBytes(StandardCharsets.UTF_8)).toString());
        entity.addProperty("type", "minecraft:" + (id % 2 == 0 ? "villager" : "sheep"));
        entity.addProperty("name", id % 2 == 0 ? "村民" : "绵羊");
        JsonObject position = new JsonObject();
        position.addProperty("x", x);
        position.addProperty("y", 64);
        position.addProperty("z", -42 + id * 0.35);
        entity.add("position", position);
        entity.addProperty("distance", distance);
        entity.addProperty("health", id % 2 == 0 ? 20 : 8);
        entity.addProperty("disposition", "neutral");
        return entity;
    }

    private static JsonArray entities(JsonObject... entities) {
        JsonArray array = new JsonArray(entities.length);
        for (JsonObject entity : entities) array.add(entity);
        return array;
    }

    private static JsonObject json(SnapshotWire.Frame frame) {
        return JsonParser.parseString(frame.payload()).getAsJsonObject();
    }

    private static int bytes(String json) {
        return json.getBytes(StandardCharsets.UTF_8).length;
    }

    private static int compressedBytes(String json) {
        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        if (raw.length < 256) return raw.length;
        Deflater compressor = new Deflater();
        try {
            compressor.setInput(raw);
            compressor.finish();
            return compressor.deflate(new byte[raw.length * 2]);
        } finally {
            compressor.end();
        }
    }
}
