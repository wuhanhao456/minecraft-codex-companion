package io.github.wuhanhao456.wayfellow.forge.model;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import io.github.wuhanhao456.wayfellow.forge.WayfellowNpcEntity;
import io.github.wuhanhao456.wayfellow.forge.CompanionServerPolicy;
import io.github.wuhanhao456.wayfellow.forge.NpcManager;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.Util;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server side of model sharing. The owner's client offers its model's hash with the companion
 * settings; the server asks for the bundle when it does not have it yet, checks it, stores it,
 * and puts the hash on the companion entity. Any client that sees the companion and lacks the
 * bundle requests it by hash and receives it in chunks.
 */
@EventBusSubscriber(modid = WayfellowMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME)
public final class CompanionModelSync {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int UPLOAD_TIMEOUT_TICKS = 20 * 60;
    private static final int MAX_QUEUED_DOWNLOADS = 4;
    private static final int DOWNLOAD_CHUNKS_PER_TICK = 2;
    private static final Map<UUID, Upload> UPLOADS = new ConcurrentHashMap<>();
    private static final Map<UUID, Deque<Download>> DOWNLOADS = new ConcurrentHashMap<>();

    private CompanionModelSync() {
    }

    private static final class Upload {
        final String hash;
        final int total;
        final ByteArrayOutputStream data;
        int lastTick;
        boolean finishing;

        Upload(String hash, int total, int tick) {
            this.hash = hash;
            this.total = total;
            this.data = new ByteArrayOutputStream(Math.min(total, 1 << 20));
            this.lastTick = tick;
        }
    }

    private static final class Download {
        final String hash;
        byte[] bytes;
        int offset;

        Download(String hash) {
            this.hash = hash;
        }
    }

    /**
     * Applies the model the owner picked: {@code {"hash": "<sha256>", "size": n}}, or an empty
     * hash for the built-in look. Older clients send nothing and keep whatever the entity has.
     */
    public static void applyRequested(
        ServerPlayer owner,
        WayfellowNpcEntity npc,
        JsonElement requested,
        boolean dedicated,
        CompanionServerPolicy policy
    ) {
        if (requested == null || !requested.isJsonObject()) return;
        JsonObject model = requested.getAsJsonObject();
        String hash = model.has("hash") && model.get("hash").isJsonPrimitive() ? model.get("hash").getAsString() : "";
        if (hash.isEmpty()) {
            UPLOADS.remove(owner.getUUID());
            npc.setModelHash("");
            return;
        }
        if (!CompanionModelFiles.isHash(hash)) return;
        if (hash.equals(npc.modelHash())) return;
        if (!policy.mayUseCustomModel(owner.hasPermissions(2), dedicated)) {
            npc.setModelHash("");
            CompanionModelNetwork.send(owner, CompanionModelNetwork.status(hash, false, "服务器未开放自定义伙伴模型"));
            return;
        }
        long size = model.has("size") && model.get("size").isJsonPrimitive() ? model.get("size").getAsLong() : -1;
        long limit = policy.effectiveMaxModelBytes(dedicated);
        if (CompanionModelStore.has(hash)) {
            npc.setModelHash(hash);
            CompanionModelNetwork.send(owner, CompanionModelNetwork.status(hash, true, "伙伴模型已启用"));
            return;
        }
        if (size <= 0 || size > limit) {
            CompanionModelNetwork.send(owner, CompanionModelNetwork.status(
                hash, false, "模型包太大（" + (size / 1024) + " KiB），服务器上限 " + (limit / 1024) + " KiB"
            ));
            return;
        }
        Upload current = UPLOADS.get(owner.getUUID());
        if (current != null && current.hash.equals(hash)) return;
        UPLOADS.put(owner.getUUID(), new Upload(hash, (int) size, owner.server.getTickCount()));
        CompanionModelNetwork.send(owner, new CompanionModelNetwork.Down(
            CompanionModelNetwork.DOWN_NEED_UPLOAD, hash, 0, (int) size, new byte[0]
        ));
    }

    public static void receive(ServerPlayer player, CompanionModelNetwork.Up payload) {
        try {
            switch (payload.kind()) {
                case CompanionModelNetwork.UP_CHUNK -> receiveChunk(player, payload);
                case CompanionModelNetwork.UP_REQUEST -> queueDownload(player, payload.hash());
                default -> {
                }
            }
        } catch (RuntimeException error) {
            LOGGER.warn("Ignored malformed model packet from {}", player.getGameProfile().getName(), error);
        }
    }

    private static void receiveChunk(ServerPlayer player, CompanionModelNetwork.Up payload) {
        Upload upload = UPLOADS.get(player.getUUID());
        if (upload == null || upload.finishing || !upload.hash.equals(payload.hash())) return;
        byte[] data = payload.data();
        if (payload.offset() != upload.data.size() || data.length == 0 || data.length > CompanionModelNetwork.UPLOAD_CHUNK
            || upload.data.size() + data.length > upload.total) {
            UPLOADS.remove(player.getUUID());
            CompanionModelNetwork.send(player, CompanionModelNetwork.status(upload.hash, false, "模型上传数据错乱，已取消"));
            return;
        }
        upload.data.write(data, 0, data.length);
        upload.lastTick = player.server.getTickCount();
        if (upload.data.size() < upload.total) return;
        upload.finishing = true;
        byte[] bundle = upload.data.toByteArray();
        MinecraftServer server = player.server;
        UUID ownerId = player.getUUID();
        CompletableFuture.supplyAsync(() -> verify(upload.hash, bundle), Util.backgroundExecutor())
            .thenAcceptAsync(error -> finishUpload(server, ownerId, upload, error), server);
    }

    /** Null when the bundle is a usable model with the announced hash; otherwise the reason. */
    static String verify(String hash, byte[] bundle) {
        if (!hash.equals(CompanionModelFiles.sha256(bundle))) return "模型校验失败（哈希不符）";
        try {
            CompanionModelFiles.readBundle(bundle);
            CompanionModelStore.write(hash, bundle);
            return null;
        } catch (ModelFormatException error) {
            return "模型无法使用：" + error.getMessage();
        } catch (java.io.IOException error) {
            return "服务器无法保存模型：" + error.getMessage();
        }
    }

    private static void finishUpload(MinecraftServer server, UUID ownerId, Upload upload, String error) {
        UPLOADS.remove(ownerId, upload);
        ServerPlayer owner = server.getPlayerList().getPlayer(ownerId);
        if (owner == null) return;
        if (error != null) {
            CompanionModelNetwork.send(owner, CompanionModelNetwork.status(upload.hash, false, error));
            return;
        }
        WayfellowNpcEntity npc = NpcManager.find(owner);
        if (npc != null) npc.setModelHash(upload.hash);
        CompanionModelNetwork.send(owner, CompanionModelNetwork.status(upload.hash, true, "伙伴模型已上传并启用"));
    }

    private static void queueDownload(ServerPlayer player, String hash) {
        if (!CompanionModelFiles.isHash(hash)) return;
        Deque<Download> queue = DOWNLOADS.computeIfAbsent(player.getUUID(), ignored -> new ArrayDeque<>());
        for (Download pending : queue) {
            if (pending.hash.equals(hash)) return;
        }
        if (queue.size() >= MAX_QUEUED_DOWNLOADS || !CompanionModelStore.has(hash)) {
            CompanionModelNetwork.send(player, new CompanionModelNetwork.Down(
                CompanionModelNetwork.DOWN_UNAVAILABLE, hash, 0, 0, new byte[0]
            ));
            return;
        }
        queue.add(new Download(hash));
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        int tick = server.getTickCount();
        UPLOADS.values().removeIf(upload -> !upload.finishing && tick - upload.lastTick > UPLOAD_TIMEOUT_TICKS);
        Iterator<Map.Entry<UUID, Deque<Download>>> players = DOWNLOADS.entrySet().iterator();
        while (players.hasNext()) {
            Map.Entry<UUID, Deque<Download>> entry = players.next();
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            Deque<Download> queue = entry.getValue();
            if (player == null || queue.isEmpty()) {
                players.remove();
                continue;
            }
            for (int sent = 0; sent < DOWNLOAD_CHUNKS_PER_TICK && !queue.isEmpty(); sent++) {
                Download download = queue.peek();
                if (download.bytes == null) {
                    download.bytes = CompanionModelStore.read(download.hash, Integer.MAX_VALUE - 16).orElse(null);
                    if (download.bytes == null) {
                        queue.poll();
                        CompanionModelNetwork.send(player, new CompanionModelNetwork.Down(
                            CompanionModelNetwork.DOWN_UNAVAILABLE, download.hash, 0, 0, new byte[0]
                        ));
                        continue;
                    }
                }
                int end = Math.min(download.bytes.length, download.offset + CompanionModelNetwork.DOWNLOAD_CHUNK);
                CompanionModelNetwork.send(player, new CompanionModelNetwork.Down(
                    CompanionModelNetwork.DOWN_CHUNK,
                    download.hash,
                    download.offset,
                    download.bytes.length,
                    Arrays.copyOfRange(download.bytes, download.offset, end)
                ));
                download.offset = end;
                if (download.offset >= download.bytes.length) queue.poll();
            }
        }
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        UPLOADS.remove(event.getEntity().getUUID());
        DOWNLOADS.remove(event.getEntity().getUUID());
    }
}
