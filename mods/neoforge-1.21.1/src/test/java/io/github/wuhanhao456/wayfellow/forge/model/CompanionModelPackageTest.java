package io.github.wuhanhao456.wayfellow.forge.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CompanionModelPackageTest {
    static final String GEOMETRY = """
        {
          "format_version": "1.12.0",
          "minecraft:geometry": [{
            "description": {"identifier": "geometry.test", "texture_width": 64, "texture_height": 64},
            "bones": [
              {"name": "root", "pivot": [0, 0, 0]},
              {"name": "head", "parent": "root", "pivot": [0, 24, 0], "rotation": [10, 0, 0],
               "cubes": [{"origin": [-4, 24, -4], "size": [8, 8, 8], "uv": [0, 0]}]},
              {"name": "body", "parent": "root", "pivot": [0, 24, 0],
               "cubes": [{"origin": [-4, 12, -2], "size": [8, 12, 4],
                          "uv": {"north": {"uv": [20, 20], "uv_size": [8, 12]}}}]},
              {"name": "RightHandLocator", "parent": "body", "pivot": [-6, 12, 0]}
            ]
          }]
        }
        """;
    static final String ANIMATION = """
        {
          "format_version": "1.8.0",
          "animations": {
            "idle": {"loop": true, "animation_length": 2,
              "bones": {"head": {"rotation": {"0.0": [0, 0, 0], "1.0": [10, 0, 0], "2.0": [0, 0, 0]}}}},
            "walk": {"loop": true,
              "bones": {"body": {"rotation": ["math.sin(query.anim_time * 360) * 5", 0, 0]}}}
          }
        }
        """;

    static byte[] png(int width, int height) {
        byte[] bytes = new byte[33];
        byte[] header = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 13, 'I', 'H', 'D', 'R'};
        System.arraycopy(header, 0, bytes, 0, header.length);
        bytes[16] = (byte) (width >>> 24);
        bytes[17] = (byte) (width >>> 16);
        bytes[18] = (byte) (width >>> 8);
        bytes[19] = (byte) width;
        bytes[20] = (byte) (height >>> 24);
        bytes[21] = (byte) (height >>> 16);
        bytes[22] = (byte) (height >>> 8);
        bytes[23] = (byte) height;
        return bytes;
    }

    static Map<String, byte[]> bedrockFiles() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("my_model/models/companion.geo.json", GEOMETRY.getBytes(StandardCharsets.UTF_8));
        files.put("my_model/animations/companion.animation.json", ANIMATION.getBytes(StandardCharsets.UTF_8));
        files.put("my_model/textures/companion.png", png(64, 64));
        return files;
    }

    @Test
    void readsPlainBedrockModelAndRoundTripsThroughBundle() throws Exception {
        CompanionModelPackage model = CompanionModelPackage.read(bedrockFiles());
        assertEquals("bedrock", model.sourceFormat());
        assertEquals("companion", model.name());
        assertEquals(4, model.geometry().bones().size());
        assertEquals(2, model.geometry().cubeCount());
        assertTrue(model.animations().containsKey("idle"));
        assertEquals(BedrockAnimation.Loop.LOOP, model.animations().get("idle").loop());

        byte[] bundle = model.toBundle();
        assertArrayEquals(bundle, model.toBundle(), "bundles must be byte-identical so hashes are stable");
        CompanionModelPackage reread = CompanionModelFiles.readBundle(bundle);
        assertEquals("companion", reread.name());
        assertEquals("bedrock", reread.sourceFormat());
        assertEquals(2, reread.geometry().cubeCount());
        assertEquals(model.animations().keySet(), reread.animations().keySet());
        assertArrayEquals(model.texture(), reread.texture());
        assertEquals(64, CompanionModelFiles.sha256(bundle).length());
    }

    @Test
    void readsYsmSpecTwoFolder() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("ysm.json", """
            {"spec": 2,
             "metadata": {"name": "Test Fox"},
             "properties": {"default_texture": "blue", "all_cutout": true},
             "files": {"player": {
               "model": {"main": "models/main.json", "arm": "models/arm.json"},
               "animation": {"main": "animations/main.animation.json", "arm": "animations/arm.animation.json"},
               "texture": ["textures/default.png", {"uv": "textures/blue.png"}]
             }}}
            """.getBytes(StandardCharsets.UTF_8));
        files.put("models/main.json", GEOMETRY.getBytes(StandardCharsets.UTF_8));
        files.put("models/arm.json", GEOMETRY.getBytes(StandardCharsets.UTF_8));
        files.put("animations/main.animation.json", ANIMATION.getBytes(StandardCharsets.UTF_8));
        files.put("animations/arm.animation.json", """
            {"animations": {"arm_only": {"bones": {}}}}
            """.getBytes(StandardCharsets.UTF_8));
        files.put("textures/default.png", png(64, 64));
        files.put("textures/blue.png", png(128, 128));
        CompanionModelPackage model = CompanionModelPackage.read(files);
        assertEquals("ysm", model.sourceFormat());
        assertEquals("Test Fox", model.name());
        assertEquals(128, model.textureWidth());
        assertTrue(model.allCutout());
        assertTrue(model.animations().containsKey("walk"));
        assertFalse(model.animations().containsKey("arm_only"), "first-person arm animations are not used");
    }

    @Test
    void readsLegacyYsmFolder() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("main.json", GEOMETRY.getBytes(StandardCharsets.UTF_8));
        files.put("arm.json", GEOMETRY.getBytes(StandardCharsets.UTF_8));
        files.put("main.animation.json", ANIMATION.getBytes(StandardCharsets.UTF_8));
        files.put("skin.png", png(64, 64));
        CompanionModelPackage model = CompanionModelPackage.read(files);
        assertEquals("ysm-legacy", model.sourceFormat());
        assertNotNull(model.animations().get("idle"));
    }

    @Test
    void rejectsModelsWithoutGeometryOrTexture() {
        Map<String, byte[]> noTexture = new LinkedHashMap<>(bedrockFiles());
        noTexture.remove("my_model/textures/companion.png");
        assertThrows(ModelFormatException.class, () -> CompanionModelPackage.read(noTexture));
        Map<String, byte[]> notPng = new LinkedHashMap<>(bedrockFiles());
        notPng.put("my_model/textures/companion.png", "not a png".getBytes(StandardCharsets.UTF_8));
        assertThrows(ModelFormatException.class, () -> CompanionModelPackage.read(notPng));
        Map<String, byte[]> noGeometry = new LinkedHashMap<>();
        noGeometry.put("a.png", png(16, 16));
        assertThrows(ModelFormatException.class, () -> CompanionModelPackage.read(noGeometry));
    }

    @Test
    void rejectsEncryptedYsmFiles(@TempDir Path dir) throws IOException {
        Path ysm = dir.resolve("model.ysm");
        Files.write(ysm, new byte[] {1, 2, 3});
        ModelFormatException error = assertThrows(ModelFormatException.class, () -> CompanionModelFiles.readSource(ysm));
        assertTrue(error.getMessage().contains(".ysm"));
    }

    @Test
    void readsFoldersAndZipsFromDisk(@TempDir Path dir) throws Exception {
        Path folder = dir.resolve("folder_model");
        for (Map.Entry<String, byte[]> entry : bedrockFiles().entrySet()) {
            Path target = folder.resolve(entry.getKey());
            Files.createDirectories(target.getParent());
            Files.write(target, entry.getValue());
        }
        assertEquals("companion", CompanionModelFiles.readSource(folder).name());
        Path zip = dir.resolve("zip_model.zip");
        Files.write(zip, zip(bedrockFiles()));
        assertEquals(2, CompanionModelFiles.readSource(zip).geometry().cubeCount());
    }

    @Test
    void zipEntriesCannotEscapeTheModel() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>(bedrockFiles());
        files.put("../../evil.json", "{}".getBytes(StandardCharsets.UTF_8));
        Map<String, byte[]> read = CompanionModelFiles.readZip(zip(files));
        assertFalse(read.keySet().stream().anyMatch(path -> path.contains("..")));
        assertEquals(3, read.size());
    }

    @Test
    void readsZipsWithGbkFileNames() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("模型/主模型.geo.json", GEOMETRY.getBytes(StandardCharsets.UTF_8));
        files.put("模型/贴图.png", png(64, 64));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out, java.nio.charset.Charset.forName("GBK"))) {
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        Map<String, byte[]> read = CompanionModelFiles.readZip(out.toByteArray());
        assertTrue(read.containsKey("模型/主模型.geo.json"));
        assertEquals("主模型", CompanionModelPackage.read(read).name());
    }

    @Test
    void bundleReaderRefusesPlainZips() throws Exception {
        assertThrows(ModelFormatException.class, () -> CompanionModelFiles.readBundle(zip(bedrockFiles())));
    }

    static byte[] zip(Map<String, byte[]> files) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
