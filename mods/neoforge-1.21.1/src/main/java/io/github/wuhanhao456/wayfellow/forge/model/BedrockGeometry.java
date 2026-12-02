package io.github.wuhanhao456.wayfellow.forge.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Bedrock entity geometry ({@code minecraft:geometry}, format 1.12.0 and later, and the legacy
 * 1.8.0 {@code geometry.*} layout). Values stay in Bedrock units and axes; the client renderer
 * converts them the same way Blockbench and GeckoLib do.
 */
public record BedrockGeometry(String identifier, int textureWidth, int textureHeight, List<Bone> bones) {
    public static final int MAX_BONES = 4096;
    public static final int MAX_CUBES = 65_536;

    public record Bone(
        String name,
        String parent,
        float[] pivot,
        float[] rotation,
        boolean mirror,
        float inflate,
        List<Cube> cubes,
        Map<String, float[]> locators,
        boolean neverRender
    ) {
    }

    /** {@code boxUv} is set for box UV cubes; otherwise {@code faces} holds per-face UV. */
    public record Cube(
        float[] origin,
        float[] size,
        float inflate,
        boolean mirror,
        float[] rotation,
        float[] pivot,
        float[] boxUv,
        Map<String, FaceUv> faces
    ) {
    }

    public record FaceUv(float u, float v, float width, float height) {
    }

    public int cubeCount() {
        int count = 0;
        for (Bone bone : bones) count += bone.cubes.size();
        return count;
    }

    public Bone bone(String name) {
        for (Bone bone : bones) {
            if (bone.name.equalsIgnoreCase(name)) return bone;
        }
        return null;
    }

    /** All geometries in a Bedrock model file. */
    public static List<BedrockGeometry> parseAll(JsonObject root) throws ModelFormatException {
        List<BedrockGeometry> result = new ArrayList<>();
        if (root.has("minecraft:geometry") && root.get("minecraft:geometry").isJsonArray()) {
            for (JsonElement element : root.getAsJsonArray("minecraft:geometry")) {
                if (!element.isJsonObject()) continue;
                JsonObject geometry = element.getAsJsonObject();
                JsonObject description = object(geometry, "description");
                String identifier = description == null ? "geometry.unknown" : string(description, "identifier", "geometry.unknown");
                int width = description == null ? 64 : integer(description, "texture_width", 64);
                int height = description == null ? 64 : integer(description, "texture_height", 64);
                result.add(parseBones(identifier, width, height, geometry));
            }
        }
        for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
            if (!entry.getKey().startsWith("geometry.") || !entry.getValue().isJsonObject()) continue;
            JsonObject geometry = entry.getValue().getAsJsonObject();
            String identifier = entry.getKey();
            int colon = identifier.indexOf(':');
            if (colon > 0) identifier = identifier.substring(0, colon);
            int width = integer(geometry, "texturewidth", integer(geometry, "texture_width", 64));
            int height = integer(geometry, "textureheight", integer(geometry, "texture_height", 64));
            result.add(parseBones(identifier, width, height, geometry));
        }
        return result;
    }

    public static boolean looksLikeGeometry(JsonObject root) {
        if (root.has("minecraft:geometry")) return true;
        for (String key : root.keySet()) {
            if (key.startsWith("geometry.")) return true;
        }
        return false;
    }

    private static BedrockGeometry parseBones(String identifier, int width, int height, JsonObject geometry)
        throws ModelFormatException {
        if (width <= 0 || height <= 0 || width > 16384 || height > 16384) {
            throw new ModelFormatException("texture size in " + identifier + " is invalid");
        }
        List<Bone> bones = new ArrayList<>();
        Set<String> names = new HashSet<>();
        int cubes = 0;
        JsonArray rawBones = geometry.has("bones") && geometry.get("bones").isJsonArray()
            ? geometry.getAsJsonArray("bones") : new JsonArray();
        for (JsonElement element : rawBones) {
            if (!element.isJsonObject()) continue;
            JsonObject raw = element.getAsJsonObject();
            String name = string(raw, "name", "");
            if (name.isEmpty() || !names.add(name.toLowerCase(Locale.ROOT))) continue;
            if (bones.size() >= MAX_BONES) throw new ModelFormatException("model has more than " + MAX_BONES + " bones");
            boolean mirror = bool(raw, "mirror", false);
            float inflate = number(raw, "inflate", 0);
            float[] rotation = vec(raw, "rotation", vec(raw, "bind_pose_rotation", new float[3]));
            List<Cube> boneCubes = new ArrayList<>();
            if (raw.has("cubes") && raw.get("cubes").isJsonArray()) {
                for (JsonElement cubeElement : raw.getAsJsonArray("cubes")) {
                    if (!cubeElement.isJsonObject()) continue;
                    if (++cubes > MAX_CUBES) throw new ModelFormatException("model has more than " + MAX_CUBES + " cubes");
                    boneCubes.add(parseCube(cubeElement.getAsJsonObject(), mirror, inflate));
                }
            }
            Map<String, float[]> locators = new LinkedHashMap<>();
            JsonObject rawLocators = object(raw, "locators");
            if (rawLocators != null) {
                for (Map.Entry<String, JsonElement> locator : rawLocators.entrySet()) {
                    JsonElement value = locator.getValue();
                    if (value.isJsonArray()) locators.put(locator.getKey(), vec(value.getAsJsonArray()));
                    else if (value.isJsonObject() && value.getAsJsonObject().has("offset")) {
                        locators.put(locator.getKey(), vec(value.getAsJsonObject(), "offset", new float[3]));
                    }
                }
            }
            String parent = string(raw, "parent", null);
            bones.add(new Bone(
                name,
                parent == null || parent.isEmpty() ? null : parent,
                vec(raw, "pivot", new float[3]),
                rotation,
                mirror,
                inflate,
                List.copyOf(boneCubes),
                Collections.unmodifiableMap(locators),
                bool(raw, "neverrender", bool(raw, "never_render", false))
            ));
        }
        return new BedrockGeometry(identifier, width, height, List.copyOf(bones));
    }

    private static Cube parseCube(JsonObject raw, boolean boneMirror, float boneInflate) {
        float[] origin = vec(raw, "origin", new float[3]);
        float[] size = vec(raw, "size", new float[3]);
        float[] rotation = vec(raw, "rotation", new float[3]);
        float[] pivot = raw.has("pivot")
            ? vec(raw, "pivot", new float[3])
            : new float[] {origin[0] + size[0] / 2, origin[1] + size[1] / 2, origin[2] + size[2] / 2};
        boolean mirror = bool(raw, "mirror", boneMirror);
        float inflate = raw.has("inflate") ? number(raw, "inflate", 0) : boneInflate;
        float[] boxUv = null;
        Map<String, FaceUv> faces = new LinkedHashMap<>();
        JsonElement uv = raw.get("uv");
        if (uv == null || uv.isJsonArray()) {
            boxUv = uv == null ? new float[2] : vec(uv.getAsJsonArray());
        } else if (uv.isJsonObject()) {
            for (String face : List.of("north", "south", "east", "west", "up", "down")) {
                JsonObject rawFace = object(uv.getAsJsonObject(), face);
                if (rawFace == null || !rawFace.has("uv")) continue;
                float[] start = vec(rawFace, "uv", new float[2]);
                float[] faceSize = vec(rawFace, "uv_size", new float[2]);
                faces.put(face, new FaceUv(start[0], start[1], faceSize[0], faceSize[1]));
            }
        }
        return new Cube(origin, size, inflate, mirror, rotation, pivot, boxUv, Collections.unmodifiableMap(faces));
    }

    // ---------------------------------------------------------------- json helpers

    static JsonObject object(JsonObject parent, String key) {
        JsonElement value = parent.get(key);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    static String string(JsonObject parent, String key, String fallback) {
        JsonElement value = parent.get(key);
        if (value == null || !value.isJsonPrimitive()) return fallback;
        return value.getAsString();
    }

    static int integer(JsonObject parent, String key, int fallback) {
        JsonElement value = parent.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return fallback;
        double number = value.getAsDouble();
        return Double.isFinite(number) ? (int) number : fallback;
    }

    static float number(JsonObject parent, String key, float fallback) {
        JsonElement value = parent.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return fallback;
        float number = value.getAsFloat();
        return Float.isFinite(number) ? number : fallback;
    }

    static boolean bool(JsonObject parent, String key, boolean fallback) {
        JsonElement value = parent.get(key);
        if (value == null || !value.isJsonPrimitive()) return fallback;
        if (value.getAsJsonPrimitive().isBoolean()) return value.getAsBoolean();
        if (value.getAsJsonPrimitive().isNumber()) return value.getAsDouble() != 0;
        return fallback;
    }

    static float[] vec(JsonObject parent, String key, float[] fallback) {
        JsonElement value = parent.get(key);
        if (value == null || !value.isJsonArray()) return fallback;
        return vec(value.getAsJsonArray());
    }

    /** Up to three numbers; missing or invalid entries read as 0. */
    static float[] vec(JsonArray array) {
        float[] result = new float[3];
        for (int i = 0; i < 3 && i < array.size(); i++) {
            JsonElement element = array.get(i);
            if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
                float value = element.getAsFloat();
                result[i] = Float.isFinite(value) ? value : 0;
            }
        }
        return result;
    }
}
