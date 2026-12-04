package io.github.wuhanhao456.wayfellow.network;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.Base64;
import java.util.zip.GZIPInputStream;

/**
 * Large blueprints travel compactly. The control program replaces the
 * {@code blocks} list of a build plan with {@code packedBlocks}: a block
 * palette plus gzip-compressed big-endian int32 quadruples (x, y, z, palette
 * index), base64 encoded. That keeps a 100k-block Create schematic well under
 * the 1 MiB bridge and network message limits. The server expands it back to
 * the normal {@code blocks} list before the task starts, so everything after
 * (material planning, checkpoints) is unchanged.
 */
public final class PackedBuildPlan {
    public static final int MAX_BLOCKS = 250_000;
    private static final int MAX_PALETTE = 4_096;
    private static final int MAX_UNPACKED_BYTES = MAX_BLOCKS * 16;

    private PackedBuildPlan() {
    }

    /** Returns the plan with {@code blocks} filled in; plans without packed blocks are returned as they are. */
    public static JsonObject expand(JsonObject plan) {
        if (plan == null || !plan.has("packedBlocks") || !plan.get("packedBlocks").isJsonObject()) return plan;
        JsonObject packed = plan.getAsJsonObject("packedBlocks");
        JsonArray palette = packed.getAsJsonArray("palette");
        int count = packed.get("count").getAsInt();
        if (palette == null || palette.isEmpty() || palette.size() > MAX_PALETTE) throw new IllegalArgumentException("invalid block palette");
        if (count < 1 || count > MAX_BLOCKS) throw new IllegalArgumentException("invalid block count");
        byte[] compressed = Base64.getDecoder().decode(packed.get("data").getAsString());
        JsonArray blocks = new JsonArray(count);
        try (DataInputStream input = new DataInputStream(new BoundedInput(new GZIPInputStream(new ByteArrayInputStream(compressed)), MAX_UNPACKED_BYTES))) {
            for (int index = 0; index < count; index++) {
                int x = input.readInt();
                int y = input.readInt();
                int z = input.readInt();
                int state = input.readInt();
                if (state < 0 || state >= palette.size()) throw new IllegalArgumentException("block uses an unknown palette entry");
                JsonObject entry = palette.get(state).getAsJsonObject();
                JsonObject position = new JsonObject();
                position.addProperty("x", x);
                position.addProperty("y", y);
                position.addProperty("z", z);
                JsonObject block = new JsonObject();
                block.add("position", position);
                block.add("blockId", entry.get("blockId"));
                JsonElement properties = entry.get("properties");
                block.add("properties", properties == null || !properties.isJsonObject() ? new JsonObject() : properties.deepCopy());
                blocks.add(block);
            }
        } catch (EOFException truncated) {
            throw new IllegalArgumentException("packed blocks are truncated");
        } catch (IOException error) {
            throw new IllegalArgumentException("packed blocks are invalid");
        }
        JsonObject expanded = plan.deepCopy();
        expanded.remove("packedBlocks");
        expanded.add("blocks", blocks);
        return expanded;
    }

    /** Stops a hostile gzip stream from inflating past what the block count can need. */
    private static final class BoundedInput extends java.io.FilterInputStream {
        private long remaining;

        BoundedInput(java.io.InputStream input, long limit) {
            super(input);
            remaining = limit;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) throw new IOException("too large");
            int value = super.read();
            if (value >= 0) remaining--;
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (remaining <= 0) throw new IOException("too large");
            int read = super.read(buffer, offset, (int) Math.min(length, remaining));
            if (read > 0) remaining -= read;
            return read;
        }
    }
}
