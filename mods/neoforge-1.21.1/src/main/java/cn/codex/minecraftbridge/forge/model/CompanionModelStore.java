package cn.codex.minecraftbridge.forge.model;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/**
 * Content-addressed bundle cache under {@code codex-companion-models/cache/<sha256>.zip} in the
 * game (or server) folder. Servers keep uploaded bundles there and clients keep downloads, so a
 * single-player world never downloads its own model.
 */
public final class CompanionModelStore {
    private static final Path ROOT = Path.of("codex-companion-models", "cache");

    private CompanionModelStore() {
    }

    public static Path root() {
        return ROOT;
    }

    public static boolean has(String hash) {
        return CompanionModelFiles.isHash(hash) && Files.isRegularFile(file(hash));
    }

    /** The bundle for {@code hash}, only if its bytes still match the hash. */
    public static Optional<byte[]> read(String hash, long maxBytes) {
        if (!has(hash)) return Optional.empty();
        try {
            Path file = file(hash);
            if (Files.size(file) > maxBytes) return Optional.empty();
            byte[] bytes = Files.readAllBytes(file);
            return hash.equals(CompanionModelFiles.sha256(bytes)) ? Optional.of(bytes) : Optional.empty();
        } catch (IOException ignored) {
            return Optional.empty();
        }
    }

    public static void write(String hash, byte[] bytes) throws IOException {
        if (!CompanionModelFiles.isHash(hash) || !hash.equals(CompanionModelFiles.sha256(bytes))) {
            throw new IOException("bundle does not match its hash");
        }
        Files.createDirectories(ROOT);
        Path target = file(hash);
        if (Files.isRegularFile(target)) return;
        Path temp = Files.createTempFile(ROOT, hash, ".part");
        try {
            Files.write(temp, bytes);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static Path file(String hash) {
        return ROOT.resolve(hash + ".zip");
    }
}
