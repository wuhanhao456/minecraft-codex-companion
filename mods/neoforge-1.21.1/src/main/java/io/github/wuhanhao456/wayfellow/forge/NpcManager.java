package io.github.wuhanhao456.wayfellow.forge;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import io.github.wuhanhao456.wayfellow.client.BridgeConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.common.Mod;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@EventBusSubscriber(modid = WayfellowMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME)
public final class NpcManager {
    private static final String NPC_RECORD = "WayfellowNpcRecord";
    private static final String RECORD_UUID = "Uuid";
    private static final String RECORD_BACKUP = "Backup";
    private static final String RECORD_DIMENSION = "Dimension";
    private static final String RECORD_VERSION = "Version";
    private static final String NPC_UUID = "WayfellowNpcUuid";
    private static final String NPC_BACKUP = "WayfellowNpcBackup";
    private static final String NPC_DIMENSION = "WayfellowNpcDimension";
    private static final int RECALL_RETRY_TICKS = 40;
    private static final BridgeConfig CONFIG = BridgeConfig.load();
    private static final Map<UUID, Integer> PENDING_RECALLS = new HashMap<>();
    private static final Map<UUID, Long> LIMIT_NOTICES = new HashMap<>();
    private static final int LIMIT_NOTICE_INTERVAL_TICKS = 1200;

    private NpcManager() {
    }

    @SubscribeEvent
    public static void onServerStarting(net.neoforged.neoforge.event.server.ServerStartingEvent event) {
        // Dedicated servers get an editable policy file; single-player worlds keep the client config.
        if (event.getServer().isDedicatedServer()) CompanionServerPolicy.prepareDedicatedServer();
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && shouldOwnNpc(player) && CONFIG.npcAutoSpawn) ensure(player);
    }

    @SubscribeEvent
    public static void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && shouldOwnNpc(player)) ensure(player);
    }

    @SubscribeEvent
    public static void onClone(PlayerEvent.Clone event) {
        CompoundTag original = event.getOriginal().getPersistentData();
        CompoundTag replacement = event.getEntity().getPersistentData();
        if (original.contains(NPC_RECORD, Tag.TAG_COMPOUND)) {
            replacement.put(NPC_RECORD, original.getCompound(NPC_RECORD).copy());
            return;
        }
        if (original.hasUUID(NPC_UUID)) replacement.putUUID(NPC_UUID, original.getUUID(NPC_UUID));
        if (original.contains(NPC_BACKUP, Tag.TAG_COMPOUND)) {
            replacement.put(NPC_BACKUP, original.getCompound(NPC_BACKUP).copy());
        }
        if (original.contains(NPC_DIMENSION, Tag.TAG_STRING)) {
            replacement.putString(NPC_DIMENSION, original.getString(NPC_DIMENSION));
        }
    }

    @SubscribeEvent
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide() || !(event.getEntity() instanceof WayfellowNpcEntity npc)) return;
        ServerPlayer owner = npc.owner();
        if (owner != null && !isCanonical(owner, npc)) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onDimensionChange(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && shouldOwnNpc(player)) {
            WayfellowNpcEntity npc = find(player);
            if (npc != null) recall(player, npc);
            else if (CONFIG.npcAutoSpawn) ensure(player);
        }
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            PENDING_RECALLS.remove(player.getUUID());
            CompanionServerPolicy.get().forget(player.getUUID());
            LIMIT_NOTICES.remove(player.getUUID());
            WayfellowNpcEntity npc = find(player);
            if (npc != null) {
                npc.tasks().onOwnerOffline();
                remember(player, npc);
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player)
            || !shouldOwnNpc(player)) return;
        retryPendingRecall(player);
        if (player.tickCount % 20 != 0) return;
        UUID canonicalUuid = remembered(player);
        if (canonicalUuid == null) return;
        WayfellowNpcEntity canonical = findLoadedByUuid(player, canonicalUuid);
        if (canonical != null) discardOwnedDuplicates(player, canonical);
    }

    @SubscribeEvent
    public static void onPlayerAttack(AttackEntityEvent event) {
        if (event.getEntity() instanceof ServerPlayer owner && event.getTarget() instanceof LivingEntity target) {
            requestCombatAssist(owner, target);
        }
    }

    @SubscribeEvent
    public static void onLivingHurt(LivingIncomingDamageEvent event) {
        if (event.getSource().getEntity() instanceof ServerPlayer owner) {
            requestCombatAssist(owner, event.getEntity());
        }
        if (event.getEntity() instanceof ServerPlayer owner
            && event.getSource().getEntity() instanceof LivingEntity attacker) {
            requestCombatAssist(owner, attacker);
        }
    }

    @SubscribeEvent
    public static void onLivingDeath(LivingDeathEvent event) {
        if (event.getEntity().level().isClientSide || event.getEntity().level().getServer() == null) return;
        UUID targetId = event.getEntity().getUUID();
        for (ServerLevel level : event.getEntity().level().getServer().getAllLevels()) {
            for (Entity entity : level.getAllEntities()) {
                if (entity instanceof WayfellowNpcEntity npc) npc.tasks().onLivingEntityDefeated(targetId);
            }
        }
    }

    public static boolean shouldOwnNpc(ServerPlayer player) {
        return CompanionServerPolicy.get().mayOwnCompanion(
            player.getGameProfile().getName(),
            CONFIG.ownerName,
            isDedicated(player)
        );
    }

    /** Checks the server-wide companion limit and tells the player (at most once a minute) when it is reached. */
    private static boolean mayAddCompanion(ServerPlayer player) {
        if (CompanionServerPolicy.get().mayCreateCompanion(companionsOwnedByOthers(player), isDedicated(player))) {
            LIMIT_NOTICES.remove(player.getUUID());
            return true;
        }
        long now = player.server.getTickCount();
        Long notified = LIMIT_NOTICES.get(player.getUUID());
        if (notified == null || now - notified >= LIMIT_NOTICE_INTERVAL_TICKS || now < notified) {
            LIMIT_NOTICES.put(player.getUUID(), now);
            WayfellowNetwork.sendSpeech(player, "服务器上的同伴数量已达上限，暂时无法为你召唤同伴。");
        }
        return false;
    }

    static boolean isDedicated(ServerPlayer player) {
        return player.server != null && player.server.isDedicatedServer();
    }

    /** Loaded companions that belong to someone other than {@code player}, counted once per owner. */
    static int companionsOwnedByOthers(ServerPlayer player) {
        java.util.Set<UUID> owners = new java.util.HashSet<>();
        for (ServerLevel level : player.server.getAllLevels()) {
            for (Entity entity : level.getAllEntities()) {
                if (entity instanceof WayfellowNpcEntity npc && !npc.isOwnedBy(player)) {
                    npc.ownerUuid().ifPresent(owners::add);
                }
            }
        }
        return owners.size();
    }

    public static boolean isCanonical(ServerPlayer player, WayfellowNpcEntity npc) {
        CompoundTag record = npcRecord(player);
        return !record.hasUUID(RECORD_UUID)
            || !record.contains(RECORD_BACKUP, Tag.TAG_COMPOUND)
            || record.getUUID(RECORD_UUID).equals(npc.getUUID());
    }

    private static void requestCombatAssist(ServerPlayer owner, LivingEntity target) {
        if (!shouldOwnNpc(owner)) return;
        WayfellowNpcEntity npc = find(owner);
        if (npc != null) npc.tasks().assistOwnerAgainst(owner, target);
    }

    public static WayfellowNpcEntity ensure(ServerPlayer player) {
        WayfellowNpcEntity npc = ensureWithoutSnapshot(player);
        if (npc != null) WayfellowNetwork.sendSnapshot(player, npc);
        return npc;
    }

    static WayfellowNpcEntity ensureWithoutSnapshot(ServerPlayer player) {
        WayfellowNpcEntity existing = find(player);
        if (existing == null && hasRememberedBackup(player)) {
            // Restoring an unloaded companion adds one to the server just like a new one.
            if (!mayAddCompanion(player)) return null;
            existing = restoreRemembered(player);
            if (existing == null) return null;
        }
        if (existing != null) {
            applyConfiguredName(existing);
            existing.tasks().onOwnerOnline();
            remember(player, existing);
            discardOwnedDuplicates(player, existing);
            return existing;
        }
        if (!mayAddCompanion(player)) return null;
        WayfellowNpcEntity created = ModEntities.CODEX_NPC.get().create(player.serverLevel(), null, player.blockPosition(), MobSpawnType.COMMAND, false, false);
        if (created == null) throw new IllegalStateException("Unable to create companion NPC");
        created.setOwner(player);
        applyConfiguredName(created);
        created.moveTo(safePosition(player.serverLevel(), player.blockPosition()), player.getYRot(), 0.0F);
        created.setStance(NpcTaskEngine.Stance.FOLLOW);
        created.setStatus("已来到 " + player.getGameProfile().getName() + " 身边");
        if (!player.serverLevel().addFreshEntity(created)) {
            Entity conflict = player.serverLevel().getEntity(created.getUUID());
            if (conflict instanceof WayfellowNpcEntity npc && npc.isOwnedBy(player)) return npc;
            throw new IllegalStateException("Unable to add companion NPC to the world");
        }
        remember(player, created);
        discardOwnedDuplicates(player, created);
        WayfellowNetwork.sendSpeech(player, "我来了，" + player.getGameProfile().getName() + "。");
        return created;
    }

    public static WayfellowNpcEntity find(ServerPlayer player) {
        UUID remembered = remembered(player);
        if (remembered != null) {
            for (ServerLevel level : player.server.getAllLevels()) {
                Entity entity = level.getEntity(remembered);
                if (entity instanceof WayfellowNpcEntity npc && npc.isOwnedBy(player)) return npc;
            }
            if (hasRememberedBackup(player)) return null;
        }
        for (ServerLevel level : player.server.getAllLevels()) {
            WayfellowNpcEntity nearby = level.getEntitiesOfClass(
                WayfellowNpcEntity.class,
                player.getBoundingBox().inflate(256),
                npc -> npc.isOwnedBy(player)
            ).stream().findFirst().orElse(null);
            if (nearby != null) {
                remember(player, nearby);
                return nearby;
            }
        }
        return null;
    }

    public static WayfellowNpcEntity recall(ServerPlayer player, WayfellowNpcEntity npc) {
        BlockPos destination = safePosition(player.serverLevel(), player.blockPosition());
        Vec3 recallPosition = recallPosition(destination);
        if (npc.level() == player.level()) {
            npc.getNavigation().stop();
            npc.setTarget(null);
            npc.stopRiding();
            npc.teleportTo(recallPosition.x, recallPosition.y, recallPosition.z);
            npc.setNoGravity(false);
            npc.setDeltaMovement(Vec3.ZERO);
            npc.fallDistance = 0;
            npc.setOnGround(player.onGround());
            npc.tasks().onRecalled();
            remember(player, npc);
            WayfellowNetwork.sendSnapshot(player, npc);
            return npc;
        }

        CompoundTag saved = new CompoundTag();
        npc.saveWithoutId(saved);
        UUID uuid = npc.getUUID();
        npc.remove(Entity.RemovalReason.CHANGED_DIMENSION);
        WayfellowNpcEntity moved = ModEntities.CODEX_NPC.get().create(player.serverLevel());
        if (moved == null) throw new IllegalStateException("Unable to move companion NPC between dimensions");
        moved.load(saved);
        moved.setUUID(uuid);
        moved.setOwner(player);
        applyConfiguredName(moved);
        moved.moveTo(recallPosition.x, recallPosition.y, recallPosition.z, player.getYRot(), 0.0F);
        moved.setNoGravity(false);
        moved.setDeltaMovement(Vec3.ZERO);
        moved.fallDistance = 0;
        moved.setOnGround(player.onGround());
        moved.tasks().onRecalled();
        if (!player.serverLevel().addFreshEntity(moved)) {
            Entity conflict = player.serverLevel().getEntity(uuid);
            if (conflict instanceof WayfellowNpcEntity existing && existing.isOwnedBy(player)) {
                remember(player, existing);
                WayfellowNetwork.sendSnapshot(player, existing);
                return existing;
            }
            throw new IllegalStateException("Unable to move companion NPC between dimensions");
        }
        remember(player, moved);
        WayfellowNetwork.sendSnapshot(player, moved);
        return moved;
    }

    public static WayfellowNpcEntity recall(ServerPlayer player) {
        WayfellowNpcEntity npc = find(player);
        if (npc == null) npc = ensure(player);
        if (npc != null) {
            PENDING_RECALLS.remove(player.getUUID());
            return recall(player, npc);
        }
        PENDING_RECALLS.put(player.getUUID(), RECALL_RETRY_TICKS);
        return null;
    }

    public static void forget(ServerPlayer player) {
        CompoundTag data = player.getPersistentData();
        data.remove(NPC_RECORD);
        data.remove(NPC_UUID);
        data.remove(NPC_BACKUP);
        data.remove(NPC_DIMENSION);
    }

    private static UUID remembered(ServerPlayer player) {
        CompoundTag record = npcRecord(player);
        return record.hasUUID(RECORD_UUID) ? record.getUUID(RECORD_UUID) : null;
    }

    private static boolean hasRememberedBackup(ServerPlayer player) {
        CompoundTag record = npcRecord(player);
        return record.hasUUID(RECORD_UUID) && record.contains(RECORD_BACKUP, Tag.TAG_COMPOUND);
    }

    private static void remember(ServerPlayer player, WayfellowNpcEntity npc) {
        CompoundTag saved = new CompoundTag();
        npc.saveWithoutId(saved);
        saved.putUUID("UUID", npc.getUUID());
        CompoundTag record = new CompoundTag();
        record.putInt(RECORD_VERSION, 1);
        record.putUUID(RECORD_UUID, npc.getUUID());
        record.put(RECORD_BACKUP, saved);
        record.putString(RECORD_DIMENSION, npc.level().dimension().location().toString());
        CompoundTag data = player.getPersistentData();
        data.put(NPC_RECORD, record);
        data.remove(NPC_UUID);
        data.remove(NPC_BACKUP);
        data.remove(NPC_DIMENSION);
    }

    private static CompoundTag npcRecord(ServerPlayer player) {
        CompoundTag data = player.getPersistentData();
        if (data.contains(NPC_RECORD, Tag.TAG_COMPOUND)) return data.getCompound(NPC_RECORD);
        if (!data.hasUUID(NPC_UUID)) return new CompoundTag();

        CompoundTag record = new CompoundTag();
        record.putInt(RECORD_VERSION, 1);
        UUID uuid = data.getUUID(NPC_UUID);
        record.putUUID(RECORD_UUID, uuid);
        if (data.contains(NPC_BACKUP, Tag.TAG_COMPOUND)) {
            CompoundTag saved = data.getCompound(NPC_BACKUP).copy();
            saved.putUUID("UUID", uuid);
            record.put(RECORD_BACKUP, saved);
        }
        if (data.contains(NPC_DIMENSION, Tag.TAG_STRING)) {
            record.putString(RECORD_DIMENSION, data.getString(NPC_DIMENSION));
        }
        data.put(NPC_RECORD, record);
        data.remove(NPC_UUID);
        data.remove(NPC_BACKUP);
        data.remove(NPC_DIMENSION);
        return record;
    }

    private static WayfellowNpcEntity restoreRemembered(ServerPlayer player) {
        CompoundTag record = npcRecord(player);
        if (!record.hasUUID(RECORD_UUID) || !record.contains(RECORD_BACKUP, Tag.TAG_COMPOUND)) return null;

        UUID uuid = record.getUUID(RECORD_UUID);
        CompoundTag saved = record.getCompound(RECORD_BACKUP).copy();
        if (saved.hasUUID("UUID") && !saved.getUUID("UUID").equals(uuid)) {
            forget(player);
            return null;
        }
        saved.putUUID("UUID", uuid);
        String dimension = record.getString(RECORD_DIMENSION);
        String ownerDimension = player.serverLevel().dimension().location().toString();
        boolean restoreBesideOwner = shouldRestoreBesideOwner(dimension, ownerDimension);
        ServerLevel targetLevel = restoreBesideOwner ? player.serverLevel() : null;
        if (targetLevel == null) {
            for (ServerLevel level : player.server.getAllLevels()) {
                if (level.dimension().location().toString().equals(dimension)) {
                    targetLevel = level;
                    break;
                }
            }
        }
        if (targetLevel == null) {
            targetLevel = player.serverLevel();
            restoreBesideOwner = true;
        }

        ListTag position = saved.getList("Pos", Tag.TAG_DOUBLE);
        if (position.size() < 3) return null;
        BlockPos savedPosition = BlockPos.containing(
            position.getDouble(0),
            position.getDouble(1),
            position.getDouble(2)
        );
        BlockPos restoredPosition;
        if (restoreBesideOwner) {
            restoredPosition = safePosition(targetLevel, player.blockPosition());
        } else {
            targetLevel.getChunkAt(savedPosition);
            if (!targetLevel.areEntitiesLoaded(new ChunkPos(savedPosition).toLong())) return null;
            restoredPosition = savedPosition;
        }
        Entity loaded = targetLevel.getEntity(uuid);
        if (loaded instanceof WayfellowNpcEntity npc && npc.isOwnedBy(player)) return npc;

        WayfellowNpcEntity restored = ModEntities.CODEX_NPC.get().create(targetLevel);
        if (restored == null) return null;
        restored.load(saved);
        restored.setUUID(uuid);
        restored.setOwner(player);
        applyConfiguredName(restored);
        if (restoreBesideOwner) {
            Vec3 destination = recallPosition(restoredPosition);
            restored.moveTo(destination.x, destination.y, destination.z, player.getYRot(), 0.0F);
            restored.setNoGravity(false);
            restored.setDeltaMovement(Vec3.ZERO);
            restored.fallDistance = 0;
            restored.setOnGround(player.onGround());
        }
        if (!targetLevel.addFreshEntity(restored)) {
            Entity conflict = targetLevel.getEntity(uuid);
            return conflict instanceof WayfellowNpcEntity npc && npc.isOwnedBy(player) ? npc : null;
        }
        remember(player, restored);
        return restored;
    }

    static boolean shouldRestoreBesideOwner(String rememberedDimension, String ownerDimension) {
        return rememberedDimension == null
            || rememberedDimension.isBlank()
            || ownerDimension == null
            || ownerDimension.isBlank()
            || !rememberedDimension.equals(ownerDimension);
    }

    static int nextRecallRetryTicks(int remainingTicks) {
        return Math.max(0, remainingTicks - 1);
    }

    private static void retryPendingRecall(ServerPlayer player) {
        Integer remainingTicks = PENDING_RECALLS.get(player.getUUID());
        if (remainingTicks == null) return;
        if (!player.isAlive() || player.isRemoved()) {
            PENDING_RECALLS.remove(player.getUUID());
            return;
        }

        WayfellowNpcEntity npc = find(player);
        if (npc == null) npc = ensure(player);
        if (npc != null) {
            PENDING_RECALLS.remove(player.getUUID());
            recall(player, npc);
            return;
        }

        int next = nextRecallRetryTicks(remainingTicks);
        if (next == 0) PENDING_RECALLS.remove(player.getUUID());
        else PENDING_RECALLS.put(player.getUUID(), next);
    }

    private static WayfellowNpcEntity findLoadedByUuid(ServerPlayer player, UUID uuid) {
        for (ServerLevel level : player.server.getAllLevels()) {
            Entity entity = level.getEntity(uuid);
            if (entity instanceof WayfellowNpcEntity npc && npc.isOwnedBy(player)) return npc;
        }
        return null;
    }

    private static void discardOwnedDuplicates(ServerPlayer player, WayfellowNpcEntity canonical) {
        List<WayfellowNpcEntity> duplicates = new ArrayList<>();
        for (ServerLevel level : player.server.getAllLevels()) {
            for (Entity entity : level.getAllEntities()) {
                if (entity instanceof WayfellowNpcEntity npc
                    && npc != canonical
                    && npc.isOwnedBy(player)) duplicates.add(npc);
            }
        }
        for (WayfellowNpcEntity duplicate : duplicates) duplicate.discard();
    }

    private static void applyConfiguredName(WayfellowNpcEntity npc) {
        npc.setCustomName(Component.literal(npc.companionName()));
        npc.setCustomNameVisible(true);
    }

    static BlockPos safePosition(ServerLevel level, BlockPos ownerPosition) {
        BlockPos best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        if (isSafeRecallPosition(level, ownerPosition)) {
            best = ownerPosition;
            bestScore = 2.5D;
        }
        int[][] offsets = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {2, 0}, {-2, 0}, {0, 2}, {0, -2},
            {3, 1}, {-3, 1}, {1, 3}, {1, -3}
        };
        for (int[] offset : offsets) {
            BlockPos base = ownerPosition.offset(offset[0], 0, offset[1]);
            for (int dy = 2; dy >= -3; dy--) {
                BlockPos candidate = base.offset(0, dy, 0);
                if (!isSafeRecallPosition(level, candidate)) continue;
                double score = recallPositionScore(ownerPosition, candidate);
                if (score < bestScore) {
                    best = candidate;
                    bestScore = score;
                }
            }
        }
        for (int radius = 4; radius <= 12; radius += 2) {
            for (int direction = 0; direction < 24; direction++) {
                double angle = direction * Math.PI / 12.0D;
                int dx = (int) Math.round(Math.cos(angle) * radius);
                int dz = (int) Math.round(Math.sin(angle) * radius);
                BlockPos base = ownerPosition.offset(dx, 0, dz);
                for (int dy = 4; dy >= -4; dy--) {
                    BlockPos candidate = base.offset(0, dy, 0);
                    if (!isSafeRecallPosition(level, candidate)) continue;
                    double score = recallPositionScore(ownerPosition, candidate);
                    if (score < bestScore) {
                        best = candidate;
                        bestScore = score;
                    }
                }
            }
        }
        for (int radius = 2; radius <= 16; radius += 2) {
            for (int direction = 0; direction < 24; direction++) {
                double angle = direction * Math.PI / 12.0D;
                int x = ownerPosition.getX() + (int) Math.round(Math.cos(angle) * radius);
                int z = ownerPosition.getZ() + (int) Math.round(Math.sin(angle) * radius);
                BlockPos column = new BlockPos(x, ownerPosition.getY(), z);
                if (!chunkLoaded(level, column)) continue;
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                BlockPos candidate = new BlockPos(x, y, z);
                if (!isSafeRecallPosition(level, candidate)) continue;
                double score = recallPositionScore(ownerPosition, candidate);
                if (score < bestScore) {
                    best = candidate;
                    bestScore = score;
                }
            }
        }
        return best == null ? ownerPosition.above() : best;
    }

    static Vec3 recallPosition(BlockPos destination) {
        return new Vec3(destination.getX() + 0.5D, destination.getY(), destination.getZ() + 0.5D);
    }

    private static double recallPositionScore(BlockPos ownerPosition, BlockPos candidate) {
        double horizontal = Math.hypot(
            candidate.getX() - ownerPosition.getX(),
            candidate.getZ() - ownerPosition.getZ()
        );
        return horizontal + Math.abs(candidate.getY() - ownerPosition.getY()) * 8.0D;
    }

    private static boolean isSafeRecallPosition(ServerLevel level, BlockPos candidate) {
        if (!chunkLoaded(level, candidate)) return false;
        BlockState floor = level.getBlockState(candidate.below());
        BlockState feet = level.getBlockState(candidate);
        BlockState head = level.getBlockState(candidate.above());
        return floor.isSolidRender(level, candidate.below())
            && feet.getCollisionShape(level, candidate).isEmpty()
            && head.getCollisionShape(level, candidate.above()).isEmpty()
            && level.getFluidState(candidate).isEmpty()
            && level.getFluidState(candidate.above()).isEmpty();
    }

    private static boolean chunkLoaded(ServerLevel level, BlockPos position) {
        return level.getChunkSource().hasChunk(position.getX() >> 4, position.getZ() >> 4);
    }
}
