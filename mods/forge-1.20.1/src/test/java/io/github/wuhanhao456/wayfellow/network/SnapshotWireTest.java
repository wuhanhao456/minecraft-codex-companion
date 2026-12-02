package io.github.wuhanhao456.wayfellow.network;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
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
