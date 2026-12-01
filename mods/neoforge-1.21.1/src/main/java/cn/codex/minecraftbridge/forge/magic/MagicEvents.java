package cn.codex.minecraftbridge.forge.magic;

import cn.codex.minecraftbridge.MinecraftCodexBridge;
import cn.codex.minecraftbridge.forge.CodexNpcEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.EntityHitResult;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;

import java.util.Optional;
import java.util.UUID;

/**
 * Keeps companion spells from hitting their own side. The caster FakePlayer carries the owner's
 * UUID, so magic projectiles it fires belong to the owner: they pass through the owner's
 * companion, and spell damage from that FakePlayer never lands on the real owner.
 */
@EventBusSubscriber(modid = MinecraftCodexBridge.MOD_ID)
public final class MagicEvents {
    private MagicEvents() {
    }

    @SubscribeEvent
    public static void onProjectileImpact(ProjectileImpactEvent event) {
        if (!(event.getRayTraceResult() instanceof EntityHitResult hit)) return;
        if (!(hit.getEntity() instanceof CodexNpcEntity npc)) return;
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
        } else if (attacker instanceof CodexNpcEntity npc
            && npc.ownerUuid().map(victim.getUUID()::equals).orElse(false)
            && npc.magic().casting()) {
            event.setCanceled(true);
        }
    }
}
