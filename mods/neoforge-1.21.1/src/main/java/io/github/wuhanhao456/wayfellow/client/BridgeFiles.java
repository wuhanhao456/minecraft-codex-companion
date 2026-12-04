package io.github.wuhanhao456.wayfellow.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Read-only access to a few known folders on the game computer, so an AI on
 * another machine can find and read blueprint files (Create / Litematica /
 * WorldEdit schematics) and see which companion models exist.
 *
 * Only regular files under the named roots are visible; paths are
 * re-resolved and checked on every read, symbolic links are not followed out
 * of a root, and files larger than {@link #MAX_FILE_BYTES} are refused.
 */
public final class BridgeFiles {
    public static final int MAX_FILE_BYTES = 8 * 1024 * 1024;
    public static final int CHUNK_BYTES = 256 * 1024;
    static final int MAX_ENTRIES = 2_000;
    static final int MAX_DEPTH = 5;
    public static final Set<String> BLUEPRINT_EXTENSIONS = Set.of(".nbt", ".schem", ".schematic", ".litematic", ".json");

    public record Entry(String root, String path, long size, String modifiedAt) {
    }

    private BridgeFiles() {
    }

    /** The blueprint folders of a normal game directory, in display order. */
    public static Map<String, Path> blueprintRoots(Path gameDirectory, Path worldStructures) {
        Map<String, Path> roots = new LinkedHashMap<>();
        // Create's schematic table and Litematica both use <game>/schematics.
        roots.put("schematics", gameDirectory.resolve("schematics"));
        roots.put("worldedit", gameDirectory.resolve("config").resolve("worldedit").resolve("schematics"));
        // Structure blocks save into the current world's generated/<namespace>/structures.
        if (worldStructures != null) roots.put("structures", worldStructures);
        return roots;
    }

    /** Lists matching files under every root (missing roots are skipped). */
    public static List<Entry> list(Map<String, Path> roots, Set<String> extensions) {
        List<Entry> found = new ArrayList<>();
        for (Map.Entry<String, Path> root : roots.entrySet()) {
            Path base = root.getValue().toAbsolutePath().normalize();
            if (!Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS)) continue;
            try (var walk = Files.walk(base, MAX_DEPTH)) {
                for (Path file : (Iterable<Path>) walk::iterator) {
                    if (found.size() >= MAX_ENTRIES) return found;
                    if (!matches(file, extensions)) continue;
                    BasicFileAttributes attributes;
                    try {
                        attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    } catch (IOException ignored) {
                        continue;
                    }
                    if (!attributes.isRegularFile()) continue;
                    String relative = base.relativize(file).toString().replace('\\', '/');
                    if (relative.isEmpty() || relative.length() > 512) continue;
                    found.add(new Entry(root.getKey(), relative, attributes.size(), attributes.lastModifiedTime().toInstant().toString()));
                }
            } catch (IOException | RuntimeException ignored) {
                // One unreadable folder must not hide the others.
            }
        }
        return found;
    }

    /**
     * Resolves {@code root/relative/path} to a readable file inside that root,
     * or empty when the path escapes the root, is a link, or does not exist.
     */
    public static Optional<Path> resolve(Map<String, Path> roots, String rootAndPath, Set<String> extensions) {
        if (rootAndPath == null || rootAndPath.isBlank() || rootAndPath.length() > 600) return Optional.empty();
        String normalized = rootAndPath.replace('\\', '/');
        int slash = normalized.indexOf('/');
        if (slash <= 0 || slash == normalized.length() - 1) return Optional.empty();
        Path root = roots.get(normalized.substring(0, slash));
        if (root == null) return Optional.empty();
        String relative = normalized.substring(slash + 1);
        for (String segment : relative.split("/")) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..") || segment.contains(":")) return Optional.empty();
        }
        try {
            Path base = root.toAbsolutePath().normalize();
            Path file = base.resolve(relative).normalize();
            if (!file.startsWith(base) || !matches(file, extensions)) return Optional.empty();
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
            // Guard against a linked parent folder pointing elsewhere.
            if (!file.toRealPath().startsWith(base.toRealPath())) return Optional.empty();
            return Optional.of(file);
        } catch (IOException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    /** Reads a resolved file and splits it into base64 chunks for the bridge. */
    public static List<String> readChunks(Path file) throws IOException {
        long size = Files.size(file);
        if (size > MAX_FILE_BYTES) throw new IOException("文件超过 8 MB");
        byte[] bytes = Files.readAllBytes(file);
        if (bytes.length > MAX_FILE_BYTES) throw new IOException("文件超过 8 MB");
        List<String> chunks = new ArrayList<>();
        Base64.Encoder encoder = Base64.getEncoder();
        for (int offset = 0; offset < bytes.length; offset += CHUNK_BYTES) {
            int end = Math.min(bytes.length, offset + CHUNK_BYTES);
            byte[] slice = java.util.Arrays.copyOfRange(bytes, offset, end);
            chunks.add(encoder.encodeToString(slice));
        }
        if (chunks.isEmpty()) chunks.add("");
        return chunks;
    }

    private static boolean matches(Path file, Set<String> extensions) {
        if (extensions == null) return true;
        Path name = file.getFileName();
        if (name == null) return false;
        String lower = name.toString().toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        return dot > 0 && extensions.contains(lower.substring(dot));
    }
}
