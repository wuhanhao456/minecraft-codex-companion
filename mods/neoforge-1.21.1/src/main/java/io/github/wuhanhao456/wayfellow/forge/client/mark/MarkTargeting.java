package io.github.wuhanhao456.wayfellow.forge.client.mark;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** What the crosshair points at within the marking range (longer than the normal reach). */
public final class MarkTargeting {
    private MarkTargeting() {
    }

    /** The nearest entity or block along the view ray, or null when nothing is in range. */
    public static HitResult pick(Minecraft minecraft, double range, boolean fluids, float partialTick) {
        Entity camera = minecraft.getCameraEntity();
        if (camera == null || minecraft.level == null) return null;
        Vec3 eye = camera.getEyePosition(partialTick);
        Vec3 look = camera.getViewVector(partialTick);
        Vec3 end = eye.add(look.scale(range));
        BlockHitResult block = minecraft.level.clip(new ClipContext(
            eye, end, ClipContext.Block.OUTLINE, fluids ? ClipContext.Fluid.SOURCE_ONLY : ClipContext.Fluid.NONE, camera));
        double reach = block.getType() == HitResult.Type.MISS ? range : block.getLocation().distanceTo(eye);
        Vec3 entityEnd = eye.add(look.scale(reach));
        AABB area = camera.getBoundingBox().expandTowards(look.scale(reach)).inflate(1.0D);
        EntityHitResult entity = ProjectileUtil.getEntityHitResult(
            camera, eye, entityEnd, area,
            candidate -> !candidate.isSpectator() && candidate.isPickable() && candidate != minecraft.player,
            reach * reach);
        if (entity != null) return entity;
        return block.getType() == HitResult.Type.MISS ? null : block;
    }
}
