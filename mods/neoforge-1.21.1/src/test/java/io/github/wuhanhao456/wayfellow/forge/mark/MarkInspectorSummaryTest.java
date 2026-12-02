package io.github.wuhanhao456.wayfellow.forge.mark;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class MarkInspectorSummaryTest {
    @Test
    void summaryKeepsTheLargestStacksInAStableOrder() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (int index = 0; index < 20; index++) counts.put("mod:item_" + (char) ('a' + index), (long) (index % 5 + 1));
        JsonObject summary = MarkInspector.summary(27, 20, counts);
        assertEquals(27, summary.get("slots").getAsInt());
        assertEquals(20, summary.get("usedSlots").getAsInt());
        assertEquals(20, summary.get("kinds").getAsInt());
        assertEquals(60, summary.get("total").getAsLong());
        JsonArray items = summary.getAsJsonArray("items");
        assertEquals(MarkInspector.MAX_ITEM_KINDS, items.size());
        assertEquals("mod:item_e", items.get(0).getAsJsonObject().get("id").getAsString());
        assertEquals(5, items.get(0).getAsJsonObject().get("count").getAsLong());
        assertEquals("mod:item_j", items.get(1).getAsJsonObject().get("id").getAsString());
    }
}
