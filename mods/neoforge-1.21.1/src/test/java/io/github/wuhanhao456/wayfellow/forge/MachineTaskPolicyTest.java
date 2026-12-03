package io.github.wuhanhao456.wayfellow.forge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class MachineTaskPolicyTest {
    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    @Test
    void collectDefaultsToSixtyFourItemsNearbyWithoutWaiting() {
        MachineTaskPolicy.Request request = MachineTaskPolicy.request("machine-collect", json("{}"));
        assertNull(request.position());
        assertNull(request.itemSelector());
        assertEquals(MachineTaskPolicy.DEFAULT_RADIUS, request.radius());
        assertEquals(64, request.count());
        assertEquals(0, request.waitTicks());
        assertTrue(request.includeDrops());
        assertTrue(MachineTaskPolicy.validate("machine-collect", request).isEmpty());
    }

    @Test
    void positionSelectorAndWaitAreParsedAndClamped() {
        MachineTaskPolicy.Request request = MachineTaskPolicy.request("machine-collect", json(
            "{\"position\":{\"x\":10,\"y\":64,\"z\":-3},\"itemId\":\" create:crushed_raw_iron \","
                + "\"count\":99999,\"radius\":200,\"waitSeconds\":9999,\"includeDrops\":false}"));
        assertArrayEquals(new double[]{10, 64, -3}, request.position());
        assertEquals("create:crushed_raw_iron", request.itemSelector());
        assertEquals(MachineTaskPolicy.MAX_COUNT, request.count());
        assertEquals(MachineTaskPolicy.MAX_RADIUS, request.radius());
        assertEquals(MachineTaskPolicy.MAX_WAIT_TICKS, request.waitTicks());
        assertFalse(request.includeDrops());
    }

    @Test
    void meRequestWaitsFiveMinutesAndCraftsByDefault() {
        MachineTaskPolicy.Request request = MachineTaskPolicy.request("me-request", json("{\"itemId\":\"minecraft:iron_ingot\",\"count\":8}"));
        assertEquals(6_000, request.waitTicks());
        assertTrue(request.craft());
        assertEquals(8, request.count());
    }

    @Test
    void feedAndMeRequestNeedAnItem() {
        assertTrue(MachineTaskPolicy.validate("machine-feed", MachineTaskPolicy.request("machine-feed", json("{}"))).isPresent());
        assertTrue(MachineTaskPolicy.validate("me-request", MachineTaskPolicy.request("me-request", json("{\"itemId\":\"  \"}"))).isPresent());
        assertTrue(MachineTaskPolicy.validate("inspect-machine", MachineTaskPolicy.request("inspect-machine", json("{}"))).isEmpty());
        assertTrue(MachineTaskPolicy.validate("dig", MachineTaskPolicy.request("dig", json("{}"))).isPresent());
    }

    @Test
    void statusLineReportsOnlyKnownValues() {
        assertEquals("空闲或未知", MachineTaskPolicy.statusLine(false, -1.0D, -1, -1));
        assertEquals("运行中，进度 50%，能量 400/1000", MachineTaskPolicy.statusLine(true, 0.5D, 400, 1000));
        assertEquals("运行中，进度 100%", MachineTaskPolicy.statusLine(true, 1.7D, 0, 0));
    }

    @Test
    void notFoundMessageNamesWhatWasSearched() {
        MachineTaskPolicy.Request request = MachineTaskPolicy.request("me-request", json("{\"itemId\":\"minecraft:stick\",\"count\":1}"));
        assertEquals("8 格内没有找到 AE2 ME 网络方块", MachineTaskPolicy.notFoundMessage("me-request", request));
    }

    @Test
    void logisticsRequestNeedsAnItemIdAndKeepsTheAddress() {
        MachineTaskPolicy.Request request = MachineTaskPolicy.request("logistics-request",
            json("{\"itemId\":\"minecraft:iron_ingot\",\"count\":32,\"address\":\"  Base  \"}"));
        assertEquals("Base", request.address());
        assertEquals(6_000, request.waitTicks());
        assertTrue(MachineTaskPolicy.validate("logistics-request", request).isEmpty());
        assertTrue(MachineTaskPolicy.validate("logistics-request",
            MachineTaskPolicy.request("logistics-request", json("{}"))).isPresent());
        assertTrue(MachineTaskPolicy.validate("logistics-request",
            MachineTaskPolicy.request("logistics-request", json("{\"itemId\":\"#c:ingots\"}"))).orElseThrow().contains("标签"));
        assertNull(MachineTaskPolicy.request("logistics-request", json("{\"itemId\":\"minecraft:stone\",\"address\":\" \"}")).address());
        assertEquals(MachineTaskPolicy.MAX_ADDRESS_LENGTH, MachineTaskPolicy.request("logistics-request",
            json("{\"itemId\":\"minecraft:stone\",\"address\":\"" + "x".repeat(100) + "\"}")).address().length());
    }

    @Test
    void logisticsStockNeedsNothingAndDoesNotWait() {
        MachineTaskPolicy.Request request = MachineTaskPolicy.request("logistics-stock", json("{}"));
        assertTrue(MachineTaskPolicy.validate("logistics-stock", request).isEmpty());
        assertEquals(0, request.waitTicks());
        assertTrue(MachineTaskPolicy.notFoundMessage("logistics-stock", request).contains("Stock Ticker"));
    }

    @Test
    void logisticsOrderSurvivesACheckpointRoundTrip() {
        MachineTaskRunner.LogisticsOrder order = new MachineTaskRunner.LogisticsOrder(16, 4, "Base");
        assertEquals(order, MachineTaskRunner.LogisticsOrder.fromJson(order.toJson()));
        assertNull(MachineTaskRunner.LogisticsOrder.fromJson(null));
        assertNull(MachineTaskRunner.LogisticsOrder.fromJson(json("{\"orderedCount\":3,\"address\":\" \"}")));
    }
}
