package io.github.wuhanhao456.wayfellow.forge;

import io.github.wuhanhao456.wayfellow.forge.magic.CompanionMagic;
import io.github.wuhanhao456.wayfellow.forge.magic.MagicAdapter;
import io.github.wuhanhao456.wayfellow.forge.magic.MagicSpellPolicy;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * NPC tasks for magic mods: {@code inspect-magic} and {@code cast-spell}.
 *
 * <p>The runner picks the spell and the aim, and starts the casts through {@link CompanionMagic};
 * {@link NpcTaskEngine} walks the NPC into range and reports progress.
 */
final class MagicTaskRunner {
    static final int MAX_REPEAT = 10;
    /** How long a repeated cast waits for mana or a cooldown before giving up. */
    static final int MAX_WAIT_TICKS = 20 * 30;
    static final double DEFAULT_SEARCH_RADIUS = 24.0D;

    sealed interface Step permits Approach, Progress, Done, Failed {
    }

    record Approach(BlockPos target, double reach) implements Step {
    }

    record Progress(double value, String message) implements Step {
    }

    record Done(String message) implements Step {
    }

    record Failed(String message, String code) implements Step {
    }

    private final String kind;
    private final JsonObject spec;
    private final WayfellowNpcEntity npc;
    private final int repeat;
    /** Combat eligibility from the engine: never the owner, allies, other companions or (without PvP) players. */
    private final Predicate<LivingEntity> mayAttack;
    private int casts;
    private boolean started;
    /** The cast this runner started; other casts (combat automation) are never touched. */
    private long sessionId;
    private int waitedTicks;
    private @Nullable LivingEntity targetEntity;

    private MagicTaskRunner(String kind, JsonObject spec, WayfellowNpcEntity npc, int alreadyCast, Predicate<LivingEntity> mayAttack) {
        this.kind = kind;
        this.mayAttack = mayAttack;
        this.spec = spec;
        this.npc = npc;
        this.repeat = Math.max(1, Math.min(MAX_REPEAT, integer(spec, "repeat", 1)));
        this.casts = Math.max(0, alreadyCast);
    }

    static MagicTaskRunner start(String kind, JsonObject spec, WayfellowNpcEntity npc, int alreadyCast, Predicate<LivingEntity> mayAttack) {
        return new MagicTaskRunner(kind, spec, npc, alreadyCast, mayAttack);
    }

    /** Stops a cast this task started. */
    void cancel() {
        if (started && npc.magic().currentSessionId() == sessionId) npc.magic().cancel();
        if (started) npc.magic().forgetResult(sessionId);
    }

    Step tick() {
        if (!(npc.level() instanceof ServerLevel level)) return new Failed("NPC 不在服务端世界", "NPC_UNAVAILABLE");
        if (!CompanionMagic.anyModLoaded()) return new Failed("服务器未安装铁魔法或新生魔艺", "MAGIC_MOD_MISSING");
        CompanionMagic magic = npc.magic();
        if ("inspect-magic".equals(kind)) return new Done(magic.describe());
        if (!"cast-spell".equals(kind)) return new Failed("不支持的魔法任务：" + kind, "UNSUPPORTED_TASK");
        if (!CompanionMagic.settings().enabled()) return new Failed("服务器已禁止伙伴施法", "SPELLCASTING_DISABLED");

        if (started) {
            if (magic.currentSessionId() == sessionId) return new Progress(progress(0.5D), magic.lastResult());
            started = false;
            String result = magic.takeResult(sessionId);
            if (result == null) result = "施法结果未知";
            if (!result.startsWith("已施放")) return new Failed(result, "SPELL_FAILED");
            casts++;
            if (casts >= repeat) return new Done(repeat == 1 ? result : result + "（共 " + casts + " 次）");
            return new Progress(progress(0.0D), result + "，继续第 " + (casts + 1) + "/" + repeat + " 次");
        }

        String query = string(spec, "spellId", string(spec, "spell", ""));
        if (query.isBlank()) return new Failed("cast-spell 需要 spellId", "INVALID_MAGIC_TASK");
        String mod = string(spec, "mod", "");
        Optional<MagicAdapter.KnownSpell> found = magic.find(query, mod.isBlank() ? null : mod);
        if (found.isEmpty()) {
            return new Failed("NPC 身上没有法术 " + query + "：" + magic.describe(), "SPELL_NOT_CARRIED");
        }
        MagicAdapter.KnownSpell spell = found.get();

        MagicAdapter.Aim aim;
        if (spell.role() == MagicSpellPolicy.Role.SELF || spell.role() == MagicSpellPolicy.Role.ALLY_AREA) {
            aim = MagicAdapter.Aim.SELF;
        } else {
            Optional<MagicAdapter.Aim> resolved = resolveAim(level);
            if (resolved.isEmpty()) {
                return new Failed(spell.displayName() + " 需要可攻击的目标：targetEntityId、position 或 target=\"hostile\"（主人、盟友、其他伙伴和未开 PvP 时的玩家不可作为目标）", "SPELL_TARGET_MISSING");
            }
            aim = resolved.get();
            Vec3 point = aim.target();
            if (point != null && npc.position().distanceTo(point) > spell.range()) {
                return new Approach(BlockPos.containing(point), Math.max(2.0D, spell.range() - 1.0D));
            }
        }

        if (magic.casting()) return new Progress(progress(0.0D), "等待当前施法结束");
        Optional<String> rejected = magic.rejectReason(spell);
        if (rejected.isPresent()) {
            String reason = rejected.get();
            boolean transient_ = reason.contains("冷却") || reason.contains("法力不足");
            if (transient_ && waitedTicks++ < MAX_WAIT_TICKS) return new Progress(progress(0.0D), reason + "，等待恢复");
            return new Failed(reason, transient_ ? "SPELL_NOT_READY" : "SPELL_NOT_ALLOWED");
        }
        waitedTicks = 0;
        magic.faceNpc(aim);
        Optional<String> failure = magic.cast(spell, aim);
        if (failure.isPresent()) return new Failed(failure.get(), "SPELL_FAILED");
        started = true;
        sessionId = magic.lastStartedSessionId();
        magic.trackResult(sessionId);
        return new Progress(progress(0.1D), "正在施放 " + spell.displayName());
    }

    int casts() {
        return casts;
    }

    private double progress(double withinCast) {
        return Math.min(0.95D, (casts + withinCast) / repeat);
    }

    private Optional<MagicAdapter.Aim> resolveAim(ServerLevel level) {
        if (targetEntity != null && targetEntity.isAlive() && targetEntity.level() == level && mayAttack.test(targetEntity)) {
            return Optional.of(new MagicAdapter.Aim(targetEntity, null));
        }
        String id = string(spec, "targetEntityId", "");
        if (!id.isBlank()) {
            try {
                Entity entity = level.getEntity(UUID.fromString(id));
                if (entity instanceof LivingEntity living && living.isAlive() && living != npc && mayAttack.test(living)) {
                    targetEntity = living;
                    return Optional.of(new MagicAdapter.Aim(living, null));
                }
            } catch (IllegalArgumentException ignored) {
                // Not a UUID; fall through to the other aim fields.
            }
            return Optional.empty();
        }
        if (spec.has("position") && spec.get("position").isJsonObject()) {
            JsonObject position = spec.getAsJsonObject("position");
            return Optional.of(new MagicAdapter.Aim(null, new Vec3(
                number(position, "x", npc.getX()), number(position, "y", npc.getY()), number(position, "z", npc.getZ()))));
        }
        if ("hostile".equals(string(spec, "target", ""))) {
            double radius = Math.max(4.0D, Math.min(64.0D, number(spec, "maxDistance", DEFAULT_SEARCH_RADIUS)));
            AABB box = npc.getBoundingBox().inflate(radius);
            Optional<LivingEntity> nearest = level.getEntitiesOfClass(LivingEntity.class, box,
                    entity -> entity instanceof Enemy && entity.isAlive() && mayAttack.test(entity) && npc.hasLineOfSight(entity))
                .stream().min(Comparator.comparingDouble(npc::distanceToSqr));
            nearest.ifPresent(entity -> targetEntity = entity);
            return nearest.map(entity -> new MagicAdapter.Aim(entity, null));
        }
        return Optional.empty();
    }

    private static String string(JsonObject spec, String key, String fallback) {
        JsonElement value = spec.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : fallback;
    }

    private static int integer(JsonObject spec, String key, int fallback) {
        JsonElement value = spec.get(key);
        try {
            return value != null && value.isJsonPrimitive() ? value.getAsInt() : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static double number(JsonObject spec, String key, double fallback) {
        JsonElement value = spec.get(key);
        try {
            return value != null && value.isJsonPrimitive() ? value.getAsDouble() : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
