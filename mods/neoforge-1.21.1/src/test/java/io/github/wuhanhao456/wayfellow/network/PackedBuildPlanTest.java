package io.github.wuhanhao456.wayfellow.network;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class PackedBuildPlanTest {
    private static String pack(int[][] cells) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            for (int[] cell : cells) for (int value : cell) out.writeInt(value);
        }
        return Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    private static JsonObject plan(int count, String data, int paletteSize) {
        JsonArray palette = new JsonArray();
        for (int index = 0; index < paletteSize; index++) {
            JsonObject entry = new JsonObject();
            entry.addProperty("blockId", index == 0 ? "minecraft:stone" : "minecraft:oak_stairs");
            JsonObject properties = new JsonObject();
            if (index == 1) properties.addProperty("facing", "east");
            entry.add("properties", properties);
            palette.add(entry);
        }
        JsonObject packed = new JsonObject();
        packed.add("palette", palette);
        packed.addProperty("count", count);
        packed.addProperty("data", data);
        JsonObject plan = new JsonObject();
        plan.addProperty("name", "tower");
        plan.add("packedBlocks", packed);
        return plan;
    }

    @Test
    void expandsPackedBlocksIntoTheNormalList() throws IOException {
        JsonObject expanded = PackedBuildPlan.expand(plan(2, pack(new int[][] {{0, 0, 0, 0}, {1, -2, 3, 1}}), 2));
        assertFalse(expanded.has("packedBlocks"));
        assertEquals("tower", expanded.get("name").getAsString());
        JsonArray blocks = expanded.getAsJsonArray("blocks");
        assertEquals(2, blocks.size());
        JsonObject second = blocks.get(1).getAsJsonObject();
        assertEquals(-2, second.getAsJsonObject("position").get("y").getAsInt());
        assertEquals("minecraft:oak_stairs", second.get("blockId").getAsString());
        assertEquals("east", second.getAsJsonObject("properties").get("facing").getAsString());
    }

    @Test
    void leavesPlainPlansAlone() {
        JsonObject plain = new JsonObject();
        plain.add("blocks", new JsonArray());
        assertSame(plain, PackedBuildPlan.expand(plain));
    }

    @Test
    void rejectsBrokenPackedData() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> PackedBuildPlan.expand(plan(3, pack(new int[][] {{0, 0, 0, 0}}), 1)));
        assertThrows(IllegalArgumentException.class, () -> PackedBuildPlan.expand(plan(1, pack(new int[][] {{0, 0, 0, 5}}), 1)));
        assertThrows(IllegalArgumentException.class, () -> PackedBuildPlan.expand(plan(1, "not base64!", 1)));
        assertThrows(IllegalArgumentException.class, () -> PackedBuildPlan.expand(plan(PackedBuildPlan.MAX_BLOCKS + 1, pack(new int[][] {{0, 0, 0, 0}}), 1)));
    }
}
