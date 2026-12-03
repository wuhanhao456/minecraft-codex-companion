package io.github.wuhanhao456.wayfellow.forge.client.mark;

import io.github.wuhanhao456.wayfellow.client.ClientBridgeEvents;
import io.github.wuhanhao456.wayfellow.forge.WayfellowNetwork;
import io.github.wuhanhao456.wayfellow.forge.client.ui.ClientUiConfig;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The player's marks: blocks and entities pointed at with the companion key.
 *
 * <p>Lifecycle: a new mark shows at once with what the client knows (name,
 * position); the server's details (container contents, owner, health) arrive a
 * moment later. Only then, or after two seconds without an answer, is the mark
 * announced to the control program, so the AI sees the full picture. Marks
 * ride along in every snapshot as {@code markedTargets}.
 */
public final class ClientMarks {
    /** Mark colours, cycled by mark number (ARGB). */
    public static final int[] COLORS = {
        0xFF4FC3F7, 0xFFFFB74D, 0xFF81C784, 0xFFE57373, 0xFFBA68C8, 0xFFFFF176, 0xFF4DB6AC, 0xFFF06292,
    };
    private static final int ANNOUNCE_TIMEOUT_TICKS = 40;
    private static final int REFRESH_INTERVAL_TICKS = 400;
    private static final int ENTITY_LOST_TICKS = 60;

    private static final List<Mark> MARKS = new ArrayList<>();
    private static final Map<String, Mark> PENDING = new HashMap<>();
    private static int nextIndex = 1;
    private static long requestCounter;
    private static long ticks;

    private ClientMarks() {
    }

    public static final class Mark {
        public final int index;
        public final String kind;
        public final String dimension;
        public final long markedAtMillis;
        public final int color;
        public String typeId;
        public String label;
        public BlockPos blockPos;
        public Direction face;
        Vec3 hit;
        public UUID entityUuid;
        int entityId;
        public Vec3 position;
        public boolean present = true;
        public JsonObject details = new JsonObject();
        public List<String> facts = List.of();
        public boolean detailsPending = true;
        boolean announced;
        long createdTick;
        long lastInspectTick;
        long lastSeenTick;

        private Mark(int index, String kind, String dimension) {
            this.index = index;
            this.kind = kind;
            this.dimension = dimension;
            this.markedAtMillis = System.currentTimeMillis();
            this.color = COLORS[(index - 1) % COLORS.length];
        }

        public boolean isEntity() {
            return "entity".equals(kind);
        }

        /** "#2 橡木箱子" */
        public String title() {
            return "#" + index + " " + label;
        }

        public String coordinates() {
            if (blockPos != null) return blockPos.getX() + ", " + blockPos.getY() + ", " + blockPos.getZ();
            return Math.round(position.x) + ", " + Math.round(position.y) + ", " + Math.round(position.z);
        }
    }

    public static List<Mark> marks() {
        return Collections.unmodifiableList(MARKS);
    }

    /** The existing mark for whatever the crosshair hits, if any. */
    public static Mark find(Minecraft minecraft, HitResult hit) {
        if (hit == null || minecraft.level == null) return null;
        String dimension = minecraft.level.dimension().location().toString();
        for (Mark mark : MARKS) {
            if (!mark.dimension.equals(dimension)) continue;
            if (hit instanceof EntityHitResult entityHit && mark.isEntity() && entityHit.getEntity().getUUID().equals(mark.entityUuid)) return mark;
            if (hit instanceof BlockHitResult blockHit && !mark.isEntity() && blockHit.getBlockPos().equals(mark.blockPos)) return mark;
        }
        return null;
    }

    /** Marks the target, or removes its mark when it is already marked. */
    public static void toggle(Minecraft minecraft, HitResult hit) {
        if (hit == null) {
            overlay(minecraft, Component.literal("准星没有指向方块或实体").withStyle(ChatFormatting.GRAY));
            return;
        }
        Mark existing = find(minecraft, hit);
        if (existing != null) {
            remove(existing, true);
            overlay(minecraft, Component.literal("已取消标记 " + existing.title()).withStyle(ChatFormatting.YELLOW));
            sound(minecraft, 0.7F);
            return;
        }
        Mark mark = add(minecraft, hit);
        if (mark != null) {
            overlay(minecraft, Component.literal("已标记 " + mark.title() + "（" + mark.coordinates() + "）")
                .withColor(mark.color & 0xFFFFFF));
            sound(minecraft, 1.6F);
        }
    }

    private static Mark add(Minecraft minecraft, HitResult hit) {
        if (minecraft.level == null || minecraft.player == null) return null;
        ClientUiConfig config = ClientUiConfig.get();
        while (MARKS.size() >= config.maxMarks) {
            Mark oldest = MARKS.get(0);
            remove(oldest, true);
        }
        String dimension = minecraft.level.dimension().location().toString();
        Mark mark;
        if (hit instanceof EntityHitResult entityHit) {
            Entity entity = entityHit.getEntity();
            mark = new Mark(nextIndex++, "entity", dimension);
            mark.entityUuid = entity.getUUID();
            mark.entityId = entity.getId();
            mark.typeId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
            mark.label = clip(entity.getDisplayName().getString(), 60);
            mark.position = entity.position();
            if (entity instanceof LivingEntity living) {
                mark.details.addProperty("health", round(living.getHealth()));
                mark.details.addProperty("maxHealth", round(living.getMaxHealth()));
            }
        } else if (hit instanceof BlockHitResult blockHit) {
            BlockPos pos = blockHit.getBlockPos().immutable();
            BlockState state = minecraft.level.getBlockState(pos);
            mark = new Mark(nextIndex++, "block", dimension);
            mark.blockPos = pos;
            mark.face = blockHit.getDirection();
            mark.hit = blockHit.getLocation();
            mark.typeId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
            mark.label = clip(state.getBlock().getName().getString(), 60);
            mark.position = Vec3.atCenterOf(pos);
        } else {
            return null;
        }
        if (mark.label.isBlank()) mark.label = mark.typeId;
        mark.createdTick = ticks;
        mark.lastSeenTick = ticks;
        mark.facts = MarkFacts.build(mark.kind, mark.details, ClientMarks::itemName, ClientMarks::fluidName);
        MARKS.add(mark);
        requestDetails(mark);
        return mark;
    }

    public static void remove(Mark mark, boolean announce) {
        if (!MARKS.remove(mark)) return;
        PENDING.values().removeIf(pending -> pending == mark);
        if (announce && mark.announced) sendEvent("remove", mark, false);
        if (MARKS.isEmpty()) nextIndex = 1;
    }

    public static void clear(boolean announce) {
        boolean any = MARKS.stream().anyMatch(mark -> mark.announced);
        MARKS.clear();
        PENDING.clear();
        nextIndex = 1;
        if (announce && any) sendEvent("clear", null, false);
    }

    public static Mark byIndex(int index) {
        for (Mark mark : MARKS) if (mark.index == index) return mark;
        return null;
    }

    /** Sends this mark to the AI as a notice it answers, regardless of the notify setting. */
    public static boolean tellAi(Mark mark) {
        return sendEvent("add", mark, true);
    }

    public static void onLogout() {
        MARKS.clear();
        PENDING.clear();
        nextIndex = 1;
    }

    public static void tick(Minecraft minecraft) {
        ticks++;
        if (minecraft.level == null || minecraft.player == null || MARKS.isEmpty()) return;
        String dimension = minecraft.level.dimension().location().toString();
        ClientUiConfig config = ClientUiConfig.get();
        long now = System.currentTimeMillis();
        for (Mark mark : new ArrayList<>(MARKS)) {
            if (config.markExpireMinutes > 0 && now - mark.markedAtMillis > config.markExpireMinutes * 60_000L) {
                remove(mark, true);
                continue;
            }
            if (!mark.announced && (!mark.detailsPending || ticks - mark.createdTick >= ANNOUNCE_TIMEOUT_TICKS)) {
                mark.announced = true;
                sendEvent("add", mark, "always".equals(config.markNotifyAi));
            }
            if (!mark.dimension.equals(dimension)) continue;
            if (mark.isEntity()) trackEntity(minecraft, mark);
            else if (ticks % 20 == 0) trackBlock(minecraft, mark);
        }
        // Refresh one stale mark at a time (container contents, health) while it is in range.
        if (ticks % 40 == 0) {
            for (Mark mark : MARKS) {
                if (!mark.dimension.equals(dimension) || !mark.present || mark.detailsPending) continue;
                if (ticks - mark.lastInspectTick < REFRESH_INTERVAL_TICKS) continue;
                if (minecraft.player.position().distanceTo(mark.position) > config.markRange + 8) continue;
                requestDetails(mark);
                break;
            }
        }
    }

    private static void trackEntity(Minecraft minecraft, Mark mark) {
        Entity entity = minecraft.level.getEntity(mark.entityId);
        if (entity == null || !entity.getUUID().equals(mark.entityUuid)) {
            // The client id changes when the entity is reloaded; look it up by UUID nearby.
            entity = null;
            for (Entity candidate : minecraft.level.entitiesForRendering()) {
                if (candidate.getUUID().equals(mark.entityUuid)) {
                    entity = candidate;
                    mark.entityId = candidate.getId();
                    break;
                }
            }
        }
        if (entity == null || !entity.isAlive()) {
            if (mark.present && ticks - mark.lastSeenTick > ENTITY_LOST_TICKS) {
                mark.present = false;
                refreshFacts(mark);
            }
            return;
        }
        mark.lastSeenTick = ticks;
        mark.position = entity.position();
        if (!mark.present) {
            mark.present = true;
            refreshFacts(mark);
        }
        if (ticks % 20 == 0 && entity instanceof LivingEntity living) {
            double health = round(living.getHealth());
            if (!mark.details.has("health") || mark.details.get("health").getAsDouble() != health) {
                mark.details.addProperty("health", health);
                mark.details.addProperty("maxHealth", round(living.getMaxHealth()));
                refreshFacts(mark);
            }
        }
    }

    private static void trackBlock(Minecraft minecraft, Mark mark) {
        if (!minecraft.level.isLoaded(mark.blockPos)) return;
        BlockState state = minecraft.level.getBlockState(mark.blockPos);
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        if (id.equals(mark.typeId)) {
            if (!mark.present) {
                mark.present = true;
                refreshFacts(mark);
            }
            return;
        }
        if (state.isAir()) {
            if (mark.present) {
                mark.present = false;
                refreshFacts(mark);
            }
            return;
        }
        // The block was replaced: keep the mark on the position and describe the new block.
        mark.typeId = id;
        mark.label = clip(state.getBlock().getName().getString(), 60);
        mark.present = true;
        requestDetails(mark);
    }

    private static void requestDetails(Mark mark) {
        String localId = "mk-" + (++requestCounter);
        PENDING.values().removeIf(pending -> pending == mark);
        PENDING.put(localId, mark);
        if (PENDING.size() > 64) PENDING.keySet().removeIf(key -> !key.equals(localId) && PENDING.size() > 64);
        mark.lastInspectTick = ticks;
        JsonObject request = new JsonObject();
        request.addProperty("localId", localId);
        request.addProperty("kind", mark.kind);
        request.addProperty("dimension", mark.dimension);
        if (mark.isEntity()) {
            request.addProperty("entityId", mark.entityId);
            request.addProperty("uuid", mark.entityUuid.toString());
        } else {
            JsonObject pos = new JsonObject();
            pos.addProperty("x", mark.blockPos.getX());
            pos.addProperty("y", mark.blockPos.getY());
            pos.addProperty("z", mark.blockPos.getZ());
            request.add("pos", pos);
            if (mark.face != null) request.addProperty("face", mark.face.getName());
            if (mark.hit != null) request.add("hit", vector(mark.hit));
        }
        try {
            WayfellowNetwork.sendToServer("mark-inspect", request);
        } catch (RuntimeException ignored) {
            // A server without this mod cannot answer; the mark keeps the client-side facts.
            mark.detailsPending = false;
            PENDING.remove(localId);
        }
    }

    /** Server answer to a mark-inspect request. */
    public static void acceptInspectResult(JsonObject payload) {
        if (!payload.has("localId")) return;
        Mark mark = PENDING.remove(payload.get("localId").getAsString());
        if (mark == null || !MARKS.contains(mark)) return;
        if (payload.has("busy") && payload.get("busy").getAsBoolean()) {
            // Try again on the next refresh round, about a second from now.
            mark.lastInspectTick = ticks - REFRESH_INTERVAL_TICKS + 20;
            mark.detailsPending = false;
            return;
        }
        if (payload.has("details") && payload.get("details").isJsonObject()) {
            JsonObject details = payload.getAsJsonObject("details");
            if (details.has("unavailable") && "gone".equals(details.get("unavailable").getAsString())) mark.present = false;
            mark.details = details;
        }
        mark.detailsPending = false;
        refreshFacts(mark);
    }

    private static void refreshFacts(Mark mark) {
        List<String> facts = new ArrayList<>(MarkFacts.build(mark.kind, mark.details, ClientMarks::itemName, ClientMarks::fluidName));
        if (!mark.present) facts.add(0, mark.isEntity() ? "已离开视野或不在了（显示最后位置）" : "方块已被破坏");
        mark.facts = List.copyOf(facts);
    }

    /** Marks for the snapshot sent to the control program, newest last. */
    public static JsonArray snapshotJson(Minecraft minecraft) {
        JsonArray array = new JsonArray();
        if (MARKS.isEmpty()) return array;
        Vec3 player = minecraft.player == null ? null : minecraft.player.position();
        String dimension = minecraft.level == null ? "" : minecraft.level.dimension().location().toString();
        for (Mark mark : MARKS) array.add(markJson(mark, player, dimension));
        return array;
    }

    private static JsonObject markJson(Mark mark, Vec3 player, String dimension) {
        JsonObject json = new JsonObject();
        json.addProperty("id", "m" + mark.index);
        json.addProperty("index", mark.index);
        json.addProperty("kind", mark.kind);
        json.addProperty("label", clip(mark.label, 120));
        json.addProperty("typeId", clip(mark.typeId, 256));
        json.addProperty("dimension", mark.dimension);
        json.add("position", vector(mark.position));
        if (mark.blockPos != null) {
            JsonObject block = new JsonObject();
            block.addProperty("x", mark.blockPos.getX());
            block.addProperty("y", mark.blockPos.getY());
            block.addProperty("z", mark.blockPos.getZ());
            json.add("blockPosition", block);
        }
        if (mark.face != null) json.addProperty("face", mark.face.getName());
        if (mark.entityUuid != null) json.addProperty("entityUuid", mark.entityUuid.toString());
        if (player != null && mark.dimension.equals(dimension)) json.addProperty("distance", round(player.distanceTo(mark.position)));
        json.addProperty("present", mark.present);
        json.addProperty("markedAt", Instant.ofEpochMilli(mark.markedAtMillis).toString());
        JsonArray facts = new JsonArray();
        mark.facts.stream().limit(24).forEach(facts::add);
        json.add("facts", facts);
        if (mark.details.size() <= 48) json.add("details", mark.details.deepCopy());
        return json;
    }

    private static boolean sendEvent(String action, Mark mark, boolean notify) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return false;
        JsonObject body = new JsonObject();
        body.addProperty("messageId", UUID.randomUUID().toString());
        body.addProperty("action", action);
        body.addProperty("playerName", minecraft.player.getGameProfile().getName());
        body.addProperty("notify", notify);
        if (mark != null) {
            String dimension = minecraft.level == null ? "" : minecraft.level.dimension().location().toString();
            body.add("target", markJson(mark, minecraft.player.position(), dimension));
        }
        body.addProperty("remaining", MARKS.size());
        body.addProperty("at", Instant.now().toString());
        return ClientBridgeEvents.client().sendExtension("marks", "mark-event", body);
    }

    static String itemName(String id) {
        ResourceLocation location = ResourceLocation.tryParse(id);
        if (location == null || !BuiltInRegistries.ITEM.containsKey(location)) return id;
        return BuiltInRegistries.ITEM.get(location).getDescription().getString();
    }

    static String fluidName(String id) {
        ResourceLocation location = ResourceLocation.tryParse(id);
        if (location == null || !BuiltInRegistries.FLUID.containsKey(location)) return id;
        return BuiltInRegistries.FLUID.get(location).getFluidType().getDescription().getString();
    }

    private static void overlay(Minecraft minecraft, Component message) {
        minecraft.gui.setOverlayMessage(message, false);
    }

    private static void sound(Minecraft minecraft, float pitch) {
        if (!ClientUiConfig.get().markSounds) return;
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.EXPERIENCE_ORB_PICKUP, pitch, 0.35F));
    }

    private static JsonObject vector(Vec3 value) {
        JsonObject json = new JsonObject();
        json.addProperty("x", round(value.x));
        json.addProperty("y", round(value.y));
        json.addProperty("z", round(value.z));
        return json;
    }

    private static double round(double value) {
        return Math.round(value * 100.0D) / 100.0D;
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }
}
