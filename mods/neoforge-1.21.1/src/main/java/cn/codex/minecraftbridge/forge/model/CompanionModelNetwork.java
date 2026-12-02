package cn.codex.minecraftbridge.forge.model;

import cn.codex.minecraftbridge.MinecraftCodexBridge;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * Binary payloads that move model bundles: owners upload theirs to the server, and every
 * client that sees a companion downloads the bundle by its SHA-256 once and caches it.
 */
public final class CompanionModelNetwork {
    /** Upload chunks stay below the vanilla 32 KiB serverbound payload limit. */
    public static final int UPLOAD_CHUNK = 24 * 1024;
    /** Download chunks stay well below the 1 MiB clientbound payload limit. */
    public static final int DOWNLOAD_CHUNK = 256 * 1024;
    private static final int MAX_DATA = 512 * 1024;

    // Client to server
    public static final byte UP_CHUNK = 1;
    public static final byte UP_REQUEST = 2;
    // Server to client
    public static final byte DOWN_NEED_UPLOAD = 0;
    public static final byte DOWN_CHUNK = 1;
    public static final byte DOWN_STATUS = 2;
    public static final byte DOWN_UNAVAILABLE = 3;

    private CompanionModelNetwork() {
    }

    public static void register(PayloadRegistrar registrar) {
        registrar.playToServer(Up.TYPE, Up.CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player) CompanionModelSync.receive(player, payload);
        });
        registrar.playToClient(Down.TYPE, Down.CODEC, CompanionModelNetwork::handleDown);
    }

    private static void handleDown(Down payload, IPayloadContext context) {
        if (FMLEnvironment.dist == Dist.CLIENT) {
            cn.codex.minecraftbridge.forge.client.model.ClientModelLibrary.receive(payload);
        }
    }

    public static void sendToServer(Up payload) {
        PacketDistributor.sendToServer(payload);
    }

    public static void send(ServerPlayer player, Down payload) {
        PacketDistributor.sendToPlayer(player, payload);
    }

    public static Down status(String hash, boolean ok, String message) {
        return new Down(DOWN_STATUS, hash, ok ? 1 : 0, 0, message.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static <T> StreamCodec<RegistryFriendlyByteBuf, T> codec(Factory<T> factory, Fields<T> fields) {
        return StreamCodec.of(
            (buffer, value) -> {
                buffer.writeByte(fields.kind(value));
                buffer.writeUtf(fields.hash(value), 64);
                buffer.writeVarInt(fields.offset(value));
                buffer.writeVarInt(fields.total(value));
                buffer.writeByteArray(fields.data(value));
            },
            buffer -> factory.create(
                buffer.readByte(),
                buffer.readUtf(64),
                buffer.readVarInt(),
                buffer.readVarInt(),
                buffer.readByteArray(MAX_DATA)
            )
        );
    }

    private interface Factory<T> {
        T create(byte kind, String hash, int offset, int total, byte[] data);
    }

    private interface Fields<T> {
        byte kind(T value);

        String hash(T value);

        int offset(T value);

        int total(T value);

        byte[] data(T value);
    }

    public record Up(byte kind, String hash, int offset, int total, byte[] data) implements CustomPacketPayload {
        public static final Type<Up> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinecraftCodexBridge.MOD_ID, "model_up"));
        static final StreamCodec<RegistryFriendlyByteBuf, Up> CODEC = codec(Up::new, new Fields<>() {
            public byte kind(Up v) {
                return v.kind;
            }

            public String hash(Up v) {
                return v.hash;
            }

            public int offset(Up v) {
                return v.offset;
            }

            public int total(Up v) {
                return v.total;
            }

            public byte[] data(Up v) {
                return v.data;
            }
        });

        @Override
        public Type<Up> type() {
            return TYPE;
        }
    }

    public record Down(byte kind, String hash, int offset, int total, byte[] data) implements CustomPacketPayload {
        public static final Type<Down> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MinecraftCodexBridge.MOD_ID, "model_down"));
        static final StreamCodec<RegistryFriendlyByteBuf, Down> CODEC = codec(Down::new, new Fields<>() {
            public byte kind(Down v) {
                return v.kind;
            }

            public String hash(Down v) {
                return v.hash;
            }

            public int offset(Down v) {
                return v.offset;
            }

            public int total(Down v) {
                return v.total;
            }

            public byte[] data(Down v) {
                return v.data;
            }
        });

        @Override
        public Type<Down> type() {
            return TYPE;
        }
    }
}
