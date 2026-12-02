package io.github.wuhanhao456.wayfellow.forge.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * A companion model read from one of the supported layouts:
 *
 * <ul>
 *   <li>{@code ysm} - Yes Steve Model folder or zip with {@code ysm.json} (spec 2, YSM 2.x)</li>
 *   <li>{@code ysm-legacy} - YSM 1.x folder or zip ({@code main.json}, {@code *.png},
 *       {@code main.animation.json})</li>
 *   <li>{@code bedrock} - any folder or zip with a Bedrock geometry file, a PNG texture and
 *       optional Bedrock animation files</li>
 *   <li>{@code bundle} - the normalized zip this mod builds from the layouts above and sends
 *       between server and clients ({@code wayfellow-model.json})</li>
 * </ul>
 *
 * Encrypted {@code .ysm} files are not supported.
 */
public record CompanionModelPackage(
    String name,
    String sourceFormat,
    BedrockGeometry geometry,
    byte[] geometryJson,
    byte[] texture,
    int textureWidth,
    int textureHeight,
    List<byte[]> animationFiles,
    Map<String, BedrockAnimation> animations,
    boolean allCutout
) {
    public static final String BUNDLE_MANIFEST = "wayfellow-model.json";
    public static final int MAX_TEXTURE_SIDE = 8192;
    private static final List<String> YSM_ANIMATION_KEYS = List.of("main", "extra");

    /** Reads a package from its files (paths use '/', any case). */
    public static CompanionModelPackage read(Map<String, byte[]> rawFiles) throws ModelFormatException {
        Map<String, byte[]> files = stripCommonRoot(rawFiles);
        Map<String, String> lower = new TreeMap<>();
        for (String path : files.keySet()) lower.putIfAbsent(path.toLowerCase(Locale.ROOT), path);
        Lookup lookup = new Lookup(files, lower);
        if (lookup.has(BUNDLE_MANIFEST)) return readBundle(lookup);
        if (lookup.has("ysm.json")) return readYsm(lookup);
        if (lookup.has("main.json")) return readLegacyYsm(lookup);
        return readBedrock(lookup);
    }

    /** Writes the normalized bundle zip that servers store and clients download. */
    public byte[] toBundle() throws ModelFormatException {
        JsonObject manifest = new JsonObject();
        manifest.addProperty("wayfellowModelBundle", 1);
        manifest.addProperty("name", name);
        manifest.addProperty("sourceFormat", sourceFormat);
        manifest.addProperty("geometry", "geometry.json");
        manifest.addProperty("geometryId", geometry.identifier());
        manifest.addProperty("texture", "texture.png");
        manifest.addProperty("allCutout", allCutout);
        JsonArray animationPaths = new JsonArray();
        for (int i = 0; i < animationFiles.size(); i++) animationPaths.add("animations/" + i + ".json");
        manifest.add("animations", animationPaths);
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put(BUNDLE_MANIFEST, manifest.toString().getBytes(StandardCharsets.UTF_8));
        entries.put("geometry.json", geometryJson);
        entries.put("texture.png", texture);
        for (int i = 0; i < animationFiles.size(); i++) entries.put("animations/" + i + ".json", animationFiles.get(i));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.setLevel(9);
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                ZipEntry zipEntry = new ZipEntry(entry.getKey());
                zipEntry.setTime(0);
                CRC32 crc = new CRC32();
                crc.update(entry.getValue());
                zipEntry.setCrc(crc.getValue());
                zip.putNextEntry(zipEntry);
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        } catch (IOException error) {
            throw new ModelFormatException("could not pack the model: " + error.getMessage());
        }
        return out.toByteArray();
    }

    // ---------------------------------------------------------------- layouts

    private static CompanionModelPackage readBundle(Lookup files) throws ModelFormatException {
        JsonObject manifest = files.json(BUNDLE_MANIFEST);
        String geometryPath = BedrockGeometry.string(manifest, "geometry", "geometry.json");
        String geometryId = BedrockGeometry.string(manifest, "geometryId", null);
        String texturePath = BedrockGeometry.string(manifest, "texture", "texture.png");
        List<String> animations = new ArrayList<>();
        if (manifest.has("animations") && manifest.get("animations").isJsonArray()) {
            for (JsonElement element : manifest.getAsJsonArray("animations")) {
                if (element.isJsonPrimitive()) animations.add(element.getAsString());
            }
        }
        return assemble(
            files,
            sanitizeName(BedrockGeometry.string(manifest, "name", "")),
            BedrockGeometry.string(manifest, "sourceFormat", "bundle"),
            geometryPath,
            geometryId,
            texturePath,
            animations,
            BedrockGeometry.bool(manifest, "allCutout", false)
        );
    }

    private static CompanionModelPackage readYsm(Lookup files) throws ModelFormatException {
        JsonObject ysm = files.json("ysm.json");
        JsonObject metadata = BedrockGeometry.object(ysm, "metadata");
        JsonObject properties = BedrockGeometry.object(ysm, "properties");
        JsonObject fileTable = BedrockGeometry.object(ysm, "files");
        JsonObject player = fileTable == null ? null : BedrockGeometry.object(fileTable, "player");
        if (player == null) throw new ModelFormatException("ysm.json has no files.player section");
        String geometryPath = null;
        JsonElement model = player.get("model");
        if (model != null && model.isJsonObject()) geometryPath = BedrockGeometry.string(model.getAsJsonObject(), "main", null);
        else if (model != null && model.isJsonPrimitive()) geometryPath = model.getAsString();
        if (geometryPath == null) throw new ModelFormatException("ysm.json does not name the main model");
        List<String> textures = new ArrayList<>();
        collectTextures(player.get("texture"), textures);
        if (textures.isEmpty()) throw new ModelFormatException("ysm.json does not name a texture");
        String defaultTexture = properties == null ? null : BedrockGeometry.string(properties, "default_texture", null);
        String texture = textures.get(0);
        if (defaultTexture != null) {
            for (String candidate : textures) {
                if (stem(candidate).equalsIgnoreCase(defaultTexture)) texture = candidate;
            }
        }
        List<String> animations = new ArrayList<>();
        JsonElement animation = player.get("animation");
        if (animation != null && animation.isJsonObject()) {
            for (String key : YSM_ANIMATION_KEYS) {
                String path = BedrockGeometry.string(animation.getAsJsonObject(), key, null);
                if (path != null && files.has(path)) animations.add(path);
            }
        }
        String name = metadata == null ? "" : BedrockGeometry.string(metadata, "name", "");
        boolean allCutout = properties != null && BedrockGeometry.bool(properties, "all_cutout", false);
        return assemble(files, sanitizeName(name), "ysm", geometryPath, null, texture, animations, allCutout);
    }

    private static void collectTextures(JsonElement raw, List<String> out) {
        if (raw == null) return;
        if (raw.isJsonPrimitive()) {
            out.add(raw.getAsString());
        } else if (raw.isJsonArray()) {
            for (JsonElement element : raw.getAsJsonArray()) collectTextures(element, out);
        } else if (raw.isJsonObject()) {
            JsonObject object = raw.getAsJsonObject();
            if (object.has("uv") && object.get("uv").isJsonPrimitive()) out.add(object.get("uv").getAsString());
        }
    }

    private static CompanionModelPackage readLegacyYsm(Lookup files) throws ModelFormatException {
        String texture = null;
        for (String path : files.paths()) {
            if (!path.toLowerCase(Locale.ROOT).endsWith(".png") || path.contains("/")) continue;
            if (texture == null || stem(path).equalsIgnoreCase("default")) texture = path;
        }
        if (texture == null) throw new ModelFormatException("the YSM model folder has no PNG texture");
        List<String> animations = new ArrayList<>();
        for (String name : List.of("main.animation.json", "extra.animation.json")) {
            if (files.has(name)) animations.add(name);
        }
        return assemble(files, "", "ysm-legacy", "main.json", null, texture, animations, false);
    }

    private static CompanionModelPackage readBedrock(Lookup files) throws ModelFormatException {
        String geometryPath = null;
        int bestScore = -1;
        List<String> animations = new ArrayList<>();
        for (String path : files.paths()) {
            String lower = path.toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".json")) continue;
            JsonObject root;
            try {
                root = files.json(path);
            } catch (ModelFormatException ignored) {
                continue;
            }
            if (BedrockGeometry.looksLikeGeometry(root)) {
                int score = lower.endsWith(".geo.json") ? 2 : 1;
                if (lower.contains("arm") || lower.contains("armor")) score = 0;
                if (score > bestScore) {
                    bestScore = score;
                    geometryPath = path;
                }
            } else if (root.has("animations") && !lower.contains("arm.animation") && !lower.contains("controller")) {
                animations.add(path);
            }
        }
        if (geometryPath == null) {
            throw new ModelFormatException("no Bedrock geometry file (*.geo.json with minecraft:geometry) was found");
        }
        String texture = null;
        String geometryStem = stem(geometryPath).replaceFirst("\\.geo$", "");
        for (String path : files.paths()) {
            if (!path.toLowerCase(Locale.ROOT).endsWith(".png")) continue;
            if (texture == null || stem(path).equalsIgnoreCase(geometryStem)) texture = path;
        }
        if (texture == null) throw new ModelFormatException("no PNG texture was found next to the geometry");
        animations.sort(String.CASE_INSENSITIVE_ORDER);
        return assemble(files, geometryStem, "bedrock", geometryPath, null, texture, animations, false);
    }

    private static CompanionModelPackage assemble(
        Lookup files,
        String name,
        String format,
        String geometryPath,
        String geometryId,
        String texturePath,
        List<String> animationPaths,
        boolean allCutout
    ) throws ModelFormatException {
        if (!files.has(geometryPath)) throw new ModelFormatException("model file " + geometryPath + " is missing");
        if (!files.has(texturePath)) throw new ModelFormatException("texture " + texturePath + " is missing");
        byte[] geometryJson = files.bytes(geometryPath);
        List<BedrockGeometry> geometries = BedrockGeometry.parseAll(parseJson(geometryJson, geometryPath));
        if (geometries.isEmpty()) throw new ModelFormatException(geometryPath + " has no geometry");
        BedrockGeometry geometry = geometries.get(0);
        if (geometryId != null) {
            for (BedrockGeometry candidate : geometries) {
                if (candidate.identifier().equals(geometryId)) geometry = candidate;
            }
        } else {
            for (BedrockGeometry candidate : geometries) {
                if (candidate.cubeCount() > geometry.cubeCount()) geometry = candidate;
            }
        }
        if (geometry.cubeCount() == 0) throw new ModelFormatException("the model has no cubes");
        byte[] texture = files.bytes(texturePath);
        int[] size = pngSize(texture);
        if (size == null) throw new ModelFormatException("texture " + texturePath + " is not a PNG image");
        if (size[0] <= 0 || size[1] <= 0 || size[0] > MAX_TEXTURE_SIDE || size[1] > MAX_TEXTURE_SIDE) {
            throw new ModelFormatException("texture " + texturePath + " is larger than " + MAX_TEXTURE_SIDE + " pixels");
        }
        List<byte[]> animationFiles = new ArrayList<>();
        Map<String, BedrockAnimation> animations = new LinkedHashMap<>();
        for (String path : animationPaths) {
            if (!files.has(path)) continue;
            byte[] bytes = files.bytes(path);
            Map<String, BedrockAnimation> parsed = BedrockAnimation.parseFile(parseJson(bytes, path));
            if (parsed.isEmpty()) continue;
            animationFiles.add(bytes);
            for (Map.Entry<String, BedrockAnimation> entry : parsed.entrySet()) {
                animations.putIfAbsent(entry.getKey().toLowerCase(Locale.ROOT), entry.getValue());
            }
            if (animations.size() > BedrockAnimation.MAX_ANIMATIONS) throw new ModelFormatException("too many animations");
        }
        // Keep only the chosen geometry so the bundle stays small and unambiguous.
        if (geometries.size() > 1 && geometryId == null) {
            geometryJson = singleGeometryJson(geometryJson, geometry.identifier());
        }
        String displayName = name == null || name.isBlank() ? stem(geometryPath) : name;
        return new CompanionModelPackage(
            sanitizeName(displayName), format, geometry, geometryJson, texture, size[0], size[1],
            List.copyOf(animationFiles), animations, allCutout
        );
    }

    private static byte[] singleGeometryJson(byte[] json, String identifier) throws ModelFormatException {
        JsonObject root = parseJson(json, "geometry");
        if (root.has("minecraft:geometry") && root.get("minecraft:geometry").isJsonArray()) {
            JsonArray kept = new JsonArray();
            for (JsonElement element : root.getAsJsonArray("minecraft:geometry")) {
                JsonObject description = element.isJsonObject() ? BedrockGeometry.object(element.getAsJsonObject(), "description") : null;
                String id = description == null ? null : BedrockGeometry.string(description, "identifier", null);
                if (identifier.equals(id)) kept.add(element);
            }
            if (kept.size() == 1) {
                JsonObject result = new JsonObject();
                result.add("format_version", root.get("format_version"));
                result.add("minecraft:geometry", kept);
                return result.toString().getBytes(StandardCharsets.UTF_8);
            }
        }
        return json;
    }

    // ---------------------------------------------------------------- helpers

    static JsonObject parseJson(byte[] bytes, String path) throws ModelFormatException {
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '﻿') text = text.substring(1);
        try {
            JsonReader reader = new JsonReader(new StringReader(text));
            reader.setLenient(true);
            JsonElement element = JsonParser.parseReader(reader);
            if (!element.isJsonObject()) throw new ModelFormatException(path + " is not a JSON object");
            return element.getAsJsonObject();
        } catch (RuntimeException error) {
            throw new ModelFormatException(path + " is not valid JSON");
        }
    }

    /** Width and height from a PNG header, or null when the bytes are not a PNG. */
    public static int[] pngSize(byte[] bytes) {
        byte[] signature = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
        if (bytes == null || bytes.length < 24) return null;
        for (int i = 0; i < signature.length; i++) {
            if (bytes[i] != signature[i]) return null;
        }
        if (bytes[12] != 'I' || bytes[13] != 'H' || bytes[14] != 'D' || bytes[15] != 'R') return null;
        int width = ((bytes[16] & 0xff) << 24) | ((bytes[17] & 0xff) << 16) | ((bytes[18] & 0xff) << 8) | (bytes[19] & 0xff);
        int height = ((bytes[20] & 0xff) << 24) | ((bytes[21] & 0xff) << 16) | ((bytes[22] & 0xff) << 8) | (bytes[23] & 0xff);
        return new int[] {width, height};
    }

    static String stem(String path) {
        int slash = path.lastIndexOf('/');
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    public static String sanitizeName(String value) {
        if (value == null) return "";
        String cleaned = value.replaceAll("[\\p{Cntrl}§]", " ").trim();
        return cleaned.length() > 64 ? cleaned.substring(0, 64) : cleaned;
    }

    /** Drops one leading folder shared by every file, which zips often add. */
    static Map<String, byte[]> stripCommonRoot(Map<String, byte[]> files) {
        String prefix = null;
        for (String path : files.keySet()) {
            int slash = path.indexOf('/');
            if (slash <= 0) return files;
            String head = path.substring(0, slash + 1);
            if (prefix == null) prefix = head;
            else if (!prefix.equals(head)) return files;
        }
        if (prefix == null) return files;
        Map<String, byte[]> stripped = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> entry : files.entrySet()) stripped.put(entry.getKey().substring(prefix.length()), entry.getValue());
        return stripCommonRoot(stripped);
    }

    private record Lookup(Map<String, byte[]> files, Map<String, String> lower) {
        boolean has(String path) {
            return resolve(path) != null;
        }

        String resolve(String path) {
            String normalized = normalize(path);
            if (normalized == null) return null;
            if (files.containsKey(normalized)) return normalized;
            return lower.get(normalized.toLowerCase(Locale.ROOT));
        }

        byte[] bytes(String path) throws ModelFormatException {
            String resolved = resolve(path);
            if (resolved == null) throw new ModelFormatException(path + " is missing");
            return files.get(resolved);
        }

        JsonObject json(String path) throws ModelFormatException {
            return parseJson(bytes(path), path);
        }

        List<String> paths() {
            return new ArrayList<>(files.keySet());
        }
    }

    /** Normalizes a relative path inside a package; returns null for paths that leave it. */
    public static String normalize(String path) {
        if (path == null) return null;
        String value = path.replace('\\', '/');
        while (value.startsWith("./")) value = value.substring(2);
        while (value.startsWith("/")) value = value.substring(1);
        List<String> parts = new ArrayList<>();
        for (String part : value.split("/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) return null;
            parts.add(part);
        }
        return parts.isEmpty() ? null : String.join("/", parts);
    }
}
