package io.github.wuhanhao456.wayfellow.forge.magic;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import io.github.wuhanhao456.wayfellow.forge.WayfellowNpcEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.TraceableEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.EntityHitResult;
import org.jetbrains.annotations.Nullable;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.EntityMobGriefingEvent;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;

import java.util.Optional;
import java.util.UUID;

/**
 * Keeps companion spells from hitting their own side. The caster FakePlayer carries the owner's
 * UUID, so magic projectiles it fires belong to the owner: they pass through the owner's
 * companion, and spell damage from that FakePlayer never lands on the real owner.
 *
 * <p>While the server forbids block-altering spells, it also stops blocks being broken, placed
 * or blown up by the companion's caster and by the spell entities it or the NPC created. This
 * backs up the spell classification for spells that only grief through the usual events
 * (mob griefing checks, explosions, player break and place events).
 */
@EventBusSubscriber(modid = WayfellowMod.MOD_ID)
public final class MagicEvents {
    private MagicEvents() {
    }

    @SubscribeEvent
    public static void onProjectileImpact(ProjectileImpactEvent event) {
        if (!(event.getRayTraceResult() instanceof EntityHitResult hit)) return;
        if (!(hit.getEntity() instanceof WayfellowNpcEntity npc)) return;
        Entity shooter = event.getProjectile().getOwner();
        if (shooter == null) return;
        Optional<UUID> owner = npc.ownerUuid();
        boolean ownSpell = shooter == npc
            || shooter instanceof FakePlayer && owner.isPresent() && owner.get().equals(shooter.getUUID());
        if (ownSpell) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onIncomingDamage(LivingIncomingDamageEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer victim) || victim instanceof FakePlayer) return;
        Entity attacker = event.getSource().getEntity();
        if (attacker instanceof FakePlayer fake && fake.getUUID().equals(victim.getUUID())) {
            event.setCanceled(true);
        } else if (attacker instanceof WayfellowNpcEntity npc
            && npc.ownerUuid().map(victim.getUUID()::equals).orElse(false)
            && npc.magic().casting()) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onBreak(BlockEvent.BreakEvent event) {
        if (!blocksProtected()) return;
        if (CompanionMagic.isCompanionCaster(event.getPlayer())) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onPlace(BlockEvent.EntityPlaceEvent event) {
        if (blocksProtected() && fromCompanionSpell(event.getEntity())) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onMobGriefing(EntityMobGriefingEvent event) {
        if (blocksProtected() && fromCompanionSpell(event.getEntity())) event.setCanGrief(false);
    }

    @SubscribeEvent
    public static void onDetonate(ExplosionEvent.Detonate event) {
        if (!blocksProtected()) return;
        if (fromCompanionSpell(event.getExplosion().getDirectSourceEntity())
            || fromCompanionSpell(event.getExplosion().getIndirectSourceEntity())) {
            event.getAffectedBlocks().clear();
        }
    }

    private static boolean blocksProtected() {
        return !io.github.wuhanhao456.wayfellow.forge.CompanionServerPolicy.get().allowBlockAlteringSpells;
    }

    /** The caster itself, or a projectile or spell entity whose owner is a caster or a self-casting companion. */
    static boolean fromCompanionSpell(@Nullable Entity entity) {
        for (int depth = 0; entity != null && depth < 4; depth++) {
            if (CompanionMagic.isCompanionCaster(entity)) return true;
            if (entity instanceof WayfellowNpcEntity) return depth > 0;
            Entity owner = entity instanceof Projectile projectile ? projectile.getOwner()
                : entity instanceof TraceableEntity traceable ? traceable.getOwner()
                : null;
            if (owner == entity) return false;
            entity = owner;
        }
        return false;
    }
}
