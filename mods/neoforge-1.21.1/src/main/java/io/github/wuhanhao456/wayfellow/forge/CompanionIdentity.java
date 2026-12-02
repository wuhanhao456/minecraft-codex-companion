package io.github.wuhanhao456.wayfellow.forge;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.GameProfileCache;

import java.util.Optional;
import java.util.UUID;

/**
 * Who the companion is when it acts in the world through a FakePlayer (breaking, placing,
 * using items, casting spells).
 *
 * <p>It acts as its owner: the owner's UUID and name. Claim mods then treat it as the owner's
 * stand-in. FTB Chunks lets a fake player through when its UUID belongs to a team member or ally
 * (team setting {@code allow_fake_players_by_id}, on by default); Open Parties and Claims checks
 * the UUID against the claim owner, party and allies. Both look the UUID up whether or not the
 * owner is online, so the companion keeps the owner's permissions while the owner is away.
 * Servers that want claims to stop companions of offline players set
 * {@code offlineOwnerIdentity} to {@code "companion"}.
 */
public final class CompanionIdentity {
    private CompanionIdentity() {
    }

    public static GameProfile profile(WayfellowNpcEntity npc) {
        ServerPlayer owner = npc.owner();
        if (owner != null) {
            npc.rememberOwnerName(owner.getGameProfile().getName());
            return owner.getGameProfile();
        }
        Optional<UUID> ownerId = npc.ownerUuid();
        if (ownerId.isEmpty() || !CompanionServerPolicy.get().actAsOwnerWhileOffline()) {
            return new GameProfile(npc.getUUID(), safeName(npc.companionName()));
        }
        return new GameProfile(ownerId.get(), offlineOwnerName(npc, ownerId.get()));
    }

    /** True when the companion currently acts with its owner's identity. */
    public static boolean actsAsOwner(WayfellowNpcEntity npc) {
        return npc.ownerUuid().map(profile(npc).getId()::equals).orElse(false);
    }

    static String offlineOwnerName(WayfellowNpcEntity npc, UUID ownerId) {
        if (!npc.lastOwnerName().isBlank()) return npc.lastOwnerName();
        MinecraftServer server = npc.level().getServer();
        GameProfileCache cache = server == null ? null : server.getProfileCache();
        if (cache != null) {
            Optional<String> cached = cache.get(ownerId).map(GameProfile::getName).filter(name -> !name.isBlank());
            if (cached.isPresent()) {
                npc.rememberOwnerName(cached.get());
                return cached.get();
            }
        }
        return safeName(npc.companionName());
    }

    private static String safeName(String name) {
        return name == null || name.isBlank() ? "Companion" : name;
    }
}
