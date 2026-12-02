package io.github.wuhanhao456.wayfellow.forge.client.model;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import io.github.wuhanhao456.wayfellow.forge.model.CompanionModelFiles;
import io.github.wuhanhao456.wayfellow.forge.model.CompanionModelNetwork;
import io.github.wuhanhao456.wayfellow.forge.model.CompanionModelPackage;
import io.github.wuhanhao456.wayfellow.forge.model.CompanionModelStore;
import io.github.wuhanhao456.wayfellow.forge.model.ModelFormatException;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * Client side of custom companion models: the owner's local model library, uploads to the
 * server, downloads of other players' models by hash, and the baked, ready-to-draw models.
 *
 * <p>Owners put model folders or zips into {@code config/wayfellow/models} and
 * pick one with {@code npcModel} in the bridge config or {@code /companionmodel use <name>}.
 */
public final class ClientModelLibrary {
    private static final Logger LOGGER = LogUtils.getLogger();
    public static final Path LIBRARY = Path.of("config", "wayfellow", "models");
    /** Clients never accept a bundle larger than this, whatever the server allows. */
    private static final int MAX_DOWNLOAD_BYTES = 64 * 1024 * 1024;
    private static final int UPLOAD_CHUNKS_PER_TICK = 8;
    private static final int RETRY_TICKS = 20 * 30;

    private ClientModelLibrary() {
    }

    // ---------------------------------------------------------------- owner's selection

    private record Offer(String name, Path source, FileTime modified, String hash, byte[] bundle, String error) {
    }

    private static Offer offer;
    private static CompletableFuture<Offer> building;
    private static String reportedError = "";
    private static Upload upload;

    private static final class Upload {
        final String hash;
        final byte[] bytes;
        int offset;

        Upload(String hash, byte[] bytes) {
            this.hash = hash;
            this.bytes = bytes;
        }
    }

    /** Model folders and zips in the library, by name. */
    public static List<String> available() {
        List<String> names = new ArrayList<>();
        if (!Files.isDirectory(LIBRARY)) return names;
        try (Stream<Path> entries = Files.list(LIBRARY)) {
            entries.sorted().forEach(path -> {
                String name = path.getFileName().toString();
                String lower = name.toLowerCase(Locale.ROOT);
                if (Files.isDirectory(path) || lower.endsWith(".zip") || lower.endsWith(".ysm")) names.add(name);
            });
        } catch (IOException ignored) {
        }
        return names;
    }

    public static Path resolve(String name) {
        if (name == null || name.isBlank() || name.contains("/") || name.contains("\\") || name.contains("..")) return null;
        Path path = LIBRARY.resolve(name);
        return Files.exists(path) ? path : null;
    }

    /**
     * The model part of the owner settings sent with "ensure": {@code {"hash": ...}} once the
     * selected model is packed, {@code {"hash": ""}} for the built-in look, or null while the
     * model is still being packed (the server then keeps what it has).
     */
    public static JsonObject ownerSetting(String selectedName) {
        JsonObject result = new JsonObject();
        String name = selectedName == null ? "" : selectedName.trim();
        if (name.isEmpty()) {
            result.addProperty("hash", "");
            return result;
        }
        Path source = resolve(name);
        if (source == null) {
            report("找不到伙伴模型 " + name + "，请放到 " + LIBRARY.toString().replace('\\', '/') + " 下");
            result.addProperty("hash", "");
            return result;
        }
        FileTime modified = lastModified(source);
        Offer current = offer;
        if (current != null && current.name.equals(name) && current.source.equals(source) && current.modified.equals(modified)) {
            if (current.error != null) {
                report("伙伴模型 " + name + " 无法使用：" + current.error);
                result.addProperty("hash", "");
                return result;
            }
            result.addProperty("hash", current.hash);
            result.addProperty("size", current.bundle.length);
            return result;
        }
        if (building == null) {
            building = CompletableFuture.supplyAsync(() -> pack(name, source, modified), Util.backgroundExecutor());
            building.whenCompleteAsync((built, error) -> {
                building = null;
                if (built != null) offer = built;
            }, Minecraft.getInstance());
        }
        return null;
    }

    /** Forgets the packed model so the next settings check packs it again. */
    public static void reloadSelection() {
        offer = null;
        reportedError = "";
    }

    private static Offer pack(String name, Path source, FileTime modified) {
        try {
            CompanionModelPackage model = CompanionModelFiles.readSource(source);
            byte[] bundle = model.toBundle();
            String hash = CompanionModelFiles.sha256(bundle);
            // Keep our own copy so this client never downloads its own model.
            CompanionModelStore.write(hash, bundle);
            return new Offer(name, source, modified, hash, bundle, null);
        } catch (ModelFormatException | IOException | RuntimeException error) {
            LOGGER.warn("Companion model {} could not be packed", name, error);
            return new Offer(name, source, modified, "", new byte[0], error.getMessage());
        }
    }

    private static FileTime lastModified(Path source) {
        try {
            FileTime latest = Files.getLastModifiedTime(source);
            if (Files.isDirectory(source)) {
                try (Stream<Path> walk = Files.walk(source, 4)) {
                    for (Path path : (Iterable<Path>) walk::iterator) {
                        FileTime time = Files.getLastModifiedTime(path);
                        if (time.compareTo(latest) > 0) latest = time;
                    }
                }
            }
            return latest;
        } catch (IOException ignored) {
            return FileTime.fromMillis(0);
        }
    }

    // ---------------------------------------------------------------- network

    public static void receive(CompanionModelNetwork.Down payload) {
        switch (payload.kind()) {
            case CompanionModelNetwork.DOWN_NEED_UPLOAD -> {
                Offer current = offer;
                if (current != null && current.hash.equals(payload.hash()) && current.bundle.length > 0) {
                    upload = new Upload(current.hash, current.bundle);
                    notify("正在上传伙伴模型（" + (current.bundle.length / 1024) + " KiB）……", ChatFormatting.GRAY);
                }
            }
            case CompanionModelNetwork.DOWN_STATUS -> {
                String message = new String(payload.data(), StandardCharsets.UTF_8);
                if (upload != null && upload.hash.equals(payload.hash())) upload = null;
                notify(message, payload.offset() == 1 ? ChatFormatting.GREEN : ChatFormatting.RED);
            }
            case CompanionModelNetwork.DOWN_CHUNK -> acceptChunk(payload);
            case CompanionModelNetwork.DOWN_UNAVAILABLE -> {
                Entry entry = MODELS.get(payload.hash());
                if (entry != null && entry.state == State.DOWNLOADING) entry.fail("服务器上没有这个模型");
            }
            default -> {
            }
        }
    }

    /** Sends upload chunks; called every client tick. */
    public static void tick() {
        ticks++;
        Upload current = upload;
        if (current == null || Minecraft.getInstance().getConnection() == null) return;
        for (int i = 0; i < UPLOAD_CHUNKS_PER_TICK && current.offset < current.bytes.length; i++) {
            int end = Math.min(current.bytes.length, current.offset + CompanionModelNetwork.UPLOAD_CHUNK);
            CompanionModelNetwork.sendToServer(new CompanionModelNetwork.Up(
                CompanionModelNetwork.UP_CHUNK, current.hash, current.offset, current.bytes.length,
                Arrays.copyOfRange(current.bytes, current.offset, end)
            ));
            current.offset = end;
        }
        if (current.offset >= current.bytes.length && upload == current) upload = null;
    }

    private static void report(String message) {
        if (message.equals(reportedError)) return;
        reportedError = message;
        notify(message, ChatFormatting.RED);
    }

    private static void notify(String message, ChatFormatting color) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) {
            minecraft.player.displayClientMessage(Component.literal("[伙伴模型] " + message).withStyle(color), false);
        }
    }

    // ---------------------------------------------------------------- models by hash

    private enum State { LOADING, DOWNLOADING, READY, FAILED }

    private static final class Entry {
        final String hash;
        State state = State.LOADING;
        BakedCompanionModel model;
        ResourceLocation texture;
        ByteArrayOutputStream download;
        int downloadTotal;
        int failedAt;

        Entry(String hash) {
            this.hash = hash;
        }

        void fail(String reason) {
            state = State.FAILED;
            failedAt = ticks;
            download = null;
            LOGGER.warn("Companion model {} is unavailable: {}", hash, reason);
        }
    }

    /** A model that is ready to draw: the baked geometry and its registered texture. */
    public record Ready(BakedCompanionModel model, ResourceLocation texture) {
    }

    private static final Map<String, Entry> MODELS = new HashMap<>();
    private static int ticks;

    /** The ready model for {@code hash}, or null while it loads, downloads or after it failed. */
    public static Ready get(String hash) {
        if (!CompanionModelFiles.isHash(hash)) return null;
        Entry entry = MODELS.get(hash);
        if (entry == null) {
            entry = new Entry(hash);
            MODELS.put(hash, entry);
            load(entry);
            return null;
        }
        if (entry.state == State.READY) return new Ready(entry.model, entry.texture);
        if (entry.state == State.FAILED && ticks - entry.failedAt > RETRY_TICKS) {
            entry.state = State.LOADING;
            load(entry);
        }
        return null;
    }

    private static void load(Entry entry) {
        CompletableFuture.supplyAsync(() -> CompanionModelStore.read(entry.hash, MAX_DOWNLOAD_BYTES).orElse(null), Util.backgroundExecutor())
            .whenCompleteAsync((bytes, error) -> {
                if (bytes != null) {
                    decode(entry, bytes);
                } else if (Minecraft.getInstance().getConnection() != null) {
                    entry.state = State.DOWNLOADING;
                    entry.download = null;
                    CompanionModelNetwork.sendToServer(new CompanionModelNetwork.Up(
                        CompanionModelNetwork.UP_REQUEST, entry.hash, 0, 0, new byte[0]
                    ));
                } else {
                    entry.fail("not connected");
                }
            }, Minecraft.getInstance());
    }

    private static void acceptChunk(CompanionModelNetwork.Down payload) {
        Entry entry = MODELS.get(payload.hash());
        if (entry == null || entry.state != State.DOWNLOADING) return;
        if (payload.total() <= 0 || payload.total() > MAX_DOWNLOAD_BYTES) {
            entry.fail("model too large");
            return;
        }
        if (entry.download == null) {
            if (payload.offset() != 0) return;
            entry.download = new ByteArrayOutputStream(payload.total());
            entry.downloadTotal = payload.total();
        }
        if (payload.offset() != entry.download.size() || payload.total() != entry.downloadTotal
            || entry.download.size() + payload.data().length > entry.downloadTotal) {
            entry.fail("download out of order");
            return;
        }
        entry.download.write(payload.data(), 0, payload.data().length);
        if (entry.download.size() < entry.downloadTotal) return;
        byte[] bytes = entry.download.toByteArray();
        entry.download = null;
        entry.state = State.LOADING;
        CompletableFuture.runAsync(() -> {
            try {
                CompanionModelStore.write(entry.hash, bytes);
            } catch (IOException error) {
                LOGGER.warn("Could not cache companion model {}", entry.hash, error);
            }
        }, Util.backgroundExecutor());
        decode(entry, bytes);
    }

    private record Decoded(BakedCompanionModel model, NativeImage image) {
    }

    private static void decode(Entry entry, byte[] bytes) {
        CompletableFuture.supplyAsync(() -> {
            if (!entry.hash.equals(CompanionModelFiles.sha256(bytes))) throw new IllegalStateException("hash mismatch");
            try {
                CompanionModelPackage model = CompanionModelFiles.readBundle(bytes);
                NativeImage image = NativeImage.read(new ByteArrayInputStream(model.texture()));
                return new Decoded(BakedCompanionModel.bake(model), image);
            } catch (ModelFormatException | IOException error) {
                throw new IllegalStateException(error.getMessage(), error);
            }
        }, Util.backgroundExecutor()).whenCompleteAsync((decoded, error) -> {
            if (error != null || decoded == null) {
                entry.fail(error == null ? "empty" : String.valueOf(error.getMessage()));
                return;
            }
            if (MODELS.get(entry.hash) != entry) {
                decoded.image.close();
                return;
            }
            ResourceLocation texture = ResourceLocation.fromNamespaceAndPath(
                WayfellowMod.MOD_ID, "companion_model/" + entry.hash.substring(0, 32)
            );
            Minecraft.getInstance().getTextureManager().register(texture, new DynamicTexture(decoded.image));
            entry.texture = texture;
            entry.model = decoded.model;
            entry.state = State.READY;
        }, Minecraft.getInstance());
    }

    /** Releases textures and transfers when leaving a world. */
    public static void clear() {
        upload = null;
        Minecraft minecraft = Minecraft.getInstance();
        for (Entry entry : MODELS.values()) {
            if (entry.texture != null) minecraft.getTextureManager().release(entry.texture);
        }
        MODELS.clear();
        CompanionModelRenderState.clear();
    }
}
