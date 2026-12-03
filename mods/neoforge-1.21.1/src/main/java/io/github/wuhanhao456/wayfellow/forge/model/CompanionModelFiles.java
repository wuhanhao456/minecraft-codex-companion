package io.github.wuhanhao456.wayfellow.forge.model;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Reads model folders and zips with size limits, and hashes bundles. */
public final class CompanionModelFiles {
    /** Largest single file read from a model (uncompressed). */
    public static final int MAX_FILE_BYTES = 32 * 1024 * 1024;
    /** Largest total of the files read from one model (uncompressed). */
    public static final long MAX_TOTAL_BYTES = 96L * 1024 * 1024;
    public static final int MAX_ENTRIES = 4096;
    private static final int MAX_FOLDER_DEPTH = 8;
    private static final List<String> READ_EXTENSIONS = List.of(".json", ".png");

    private CompanionModelFiles() {
    }

    /** Builds a model from a folder or a {@code .zip} file. */
    public static CompanionModelPackage readSource(Path source) throws ModelFormatException {
        String lower = source.getFileName() == null ? "" : source.getFileName().toString().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".ysm")) {
            throw new ModelFormatException("encrypted .ysm files are not supported; use the model's folder or zip version");
        }
        try {
            if (Files.isDirectory(source)) return CompanionModelPackage.read(readFolder(source));
            if (Files.isRegularFile(source) && lower.endsWith(".zip")) {
                if (Files.size(source) > MAX_TOTAL_BYTES) throw new ModelFormatException("the zip is too large");
                return CompanionModelPackage.read(readZip(Files.readAllBytes(source)));
            }
        } catch (IOException error) {
            throw new ModelFormatException("could not read " + source.getFileName() + ": " + error.getMessage());
        }
        throw new ModelFormatException(source.getFileName() + " is not a model folder or .zip");
    }

    static Map<String, byte[]> readFolder(Path folder) throws IOException, ModelFormatException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        long total = 0;
        try (Stream<Path> walk = Files.walk(folder, MAX_FOLDER_DEPTH)) {
            for (Path path : (Iterable<Path>) walk.sorted()::iterator) {
                if (!Files.isRegularFile(path) || !wanted(path.getFileName().toString())) continue;
                if (files.size() >= MAX_ENTRIES) throw new ModelFormatException("the model folder has too many files");
                long size = Files.size(path);
                if (size > MAX_FILE_BYTES) throw new ModelFormatException(path.getFileName() + " is too large");
                total += size;
                if (total > MAX_TOTAL_BYTES) throw new ModelFormatException("the model folder is too large");
                String relative = folder.relativize(path).toString().replace('\\', '/');
                files.put(relative, Files.readAllBytes(path));
            }
        }
        return files;
    }

    /** Reads the JSON and PNG entries of a zip, refusing zip bombs and paths that leave the zip. */
    public static Map<String, byte[]> readZip(byte[] zipBytes) throws ModelFormatException {
        try {
            return readZip(zipBytes, java.nio.charset.StandardCharsets.UTF_8);
        } catch (ModelFormatException utf8Error) {
            // Zips made by older Windows tools store Chinese names in GBK.
            if (!java.nio.charset.Charset.isSupported("GBK")) throw utf8Error;
            try {
                return readZip(zipBytes, java.nio.charset.Charset.forName("GBK"));
            } catch (ModelFormatException ignored) {
                throw utf8Error;
            }
        }
    }

    private static Map<String, byte[]> readZip(byte[] zipBytes, java.nio.charset.Charset charset) throws ModelFormatException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        long total = 0;
        int entries = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes), charset)) {
            ZipEntry entry;
            byte[] buffer = new byte[16384];
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > MAX_ENTRIES) throw new ModelFormatException("the zip has too many entries");
                if (entry.isDirectory()) continue;
                String path = CompanionModelPackage.normalize(entry.getName());
                if (path == null || !wanted(path)) continue;
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                int read;
                while ((read = zip.read(buffer)) > 0) {
                    total += read;
                    if (out.size() + read > MAX_FILE_BYTES) throw new ModelFormatException(path + " is too large");
                    if (total > MAX_TOTAL_BYTES) throw new ModelFormatException("the zip unpacks to too much data");
                    out.write(buffer, 0, read);
                }
                files.putIfAbsent(path, out.toByteArray());
            }
        } catch (IOException | IllegalArgumentException error) {
            throw new ModelFormatException("the zip could not be read: " + error.getMessage());
        }
        return files;
    }

    /** Parses a bundle received from the network or the cache. */
    public static CompanionModelPackage readBundle(byte[] bundle) throws ModelFormatException {
        Map<String, byte[]> files = readZip(bundle);
        if (!files.containsKey(CompanionModelPackage.BUNDLE_MANIFEST)) throw new ModelFormatException("not a companion model bundle");
        return CompanionModelPackage.read(files);
    }

    private static boolean wanted(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String extension : READ_EXTENSIONS) {
            if (lower.endsWith(extension)) return true;
        }
        return false;
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    public static boolean isHash(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    /** Reads a stream fully, refusing more than {@code limit} bytes. */
    public static byte[] readLimited(InputStream input, long limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int read;
        while ((read = input.read(buffer)) > 0) {
            if (out.size() + (long) read > limit) throw new IOException("too large");
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }
}
