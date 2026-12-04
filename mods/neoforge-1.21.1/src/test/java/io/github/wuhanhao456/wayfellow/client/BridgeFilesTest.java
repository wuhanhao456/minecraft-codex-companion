package io.github.wuhanhao456.wayfellow.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BridgeFilesTest {
    @TempDir
    Path game;

    @Test
    void listsOnlyBlueprintFilesUnderKnownRoots() throws Exception {
        Files.createDirectories(game.resolve("schematics/uploaded/Bob"));
        Files.writeString(game.resolve("schematics/house.nbt"), "x");
        Files.writeString(game.resolve("schematics/uploaded/Bob/tower.NBT"), "y");
        Files.writeString(game.resolve("schematics/readme.txt"), "z");
        Files.createDirectories(game.resolve("config/worldedit/schematics"));
        Files.writeString(game.resolve("config/worldedit/schematics/castle.schem"), "w");
        Map<String, Path> roots = BridgeFiles.blueprintRoots(game, null);

        List<BridgeFiles.Entry> files = BridgeFiles.list(roots, BridgeFiles.BLUEPRINT_EXTENSIONS);

        assertEquals(3, files.size());
        assertTrue(files.stream().anyMatch(file -> file.root().equals("schematics") && file.path().equals("uploaded/Bob/tower.NBT")));
        assertTrue(files.stream().anyMatch(file -> file.root().equals("worldedit") && file.path().equals("castle.schem")));
    }

    @Test
    void resolvesOnlyInsideARoot() throws Exception {
        Files.createDirectories(game.resolve("schematics"));
        Files.writeString(game.resolve("schematics/house.nbt"), "x");
        Files.writeString(game.resolve("secret.nbt"), "s");
        Map<String, Path> roots = BridgeFiles.blueprintRoots(game, null);

        assertTrue(BridgeFiles.resolve(roots, "schematics/house.nbt", BridgeFiles.BLUEPRINT_EXTENSIONS).isPresent());
        assertTrue(BridgeFiles.resolve(roots, "schematics/../secret.nbt", BridgeFiles.BLUEPRINT_EXTENSIONS).isEmpty());
        assertTrue(BridgeFiles.resolve(roots, "nowhere/house.nbt", BridgeFiles.BLUEPRINT_EXTENSIONS).isEmpty());
        assertTrue(BridgeFiles.resolve(roots, "schematics/house.txt", BridgeFiles.BLUEPRINT_EXTENSIONS).isEmpty());
        assertTrue(BridgeFiles.resolve(roots, "schematics/C:/house.nbt", BridgeFiles.BLUEPRINT_EXTENSIONS).isEmpty());
    }

    @Test
    void splitsFilesIntoBase64Chunks() throws Exception {
        Path file = game.resolve("big.nbt");
        byte[] bytes = new byte[BridgeFiles.CHUNK_BYTES + 10];
        bytes[bytes.length - 1] = 7;
        Files.write(file, bytes);
        List<String> chunks = BridgeFiles.readChunks(file);
        assertEquals(2, chunks.size());
        assertEquals(10, Base64.getDecoder().decode(chunks.get(1)).length);

        Path empty = game.resolve("empty.nbt");
        Files.write(empty, new byte[0]);
        assertEquals(List.of(""), BridgeFiles.readChunks(empty));

        Path tooBig = game.resolve("huge.nbt");
        Files.write(tooBig, new byte[BridgeFiles.MAX_FILE_BYTES + 1]);
        assertThrows(java.io.IOException.class, () -> BridgeFiles.readChunks(tooBig));
    }
}
