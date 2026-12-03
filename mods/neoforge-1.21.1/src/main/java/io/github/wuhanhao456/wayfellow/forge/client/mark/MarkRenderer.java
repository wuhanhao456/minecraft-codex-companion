package io.github.wuhanhao456.wayfellow.forge.client.mark;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import io.github.wuhanhao456.wayfellow.forge.client.ui.ClientUiConfig;
import io.github.wuhanhao456.wayfellow.forge.client.ui.CompanionKeyEvents;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;

/**
 * Draws marks in the world: a coloured outline around each marked block or
 * entity and a "#n name" label above it (optionally visible through walls),
 * plus a pulsing white outline around the target while the key is held.
 */
@EventBusSubscriber(modid = WayfellowMod.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.GAME)
public final class MarkRenderer {
    private static HitResult preview;

    private MarkRenderer() {
    }

    /** What the crosshair points at while the key is held (refreshed every frame), or null. */
    public static HitResult preview() {
        return preview;
    }

    @SubscribeEvent
    public static void onRender(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) return;
        float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        ClientUiConfig config = ClientUiConfig.get();
        preview = CompanionKeyEvents.isHolding() && !CompanionKeyEvents.holdFinished()
            ? MarkTargeting.pick(minecraft, config.markRange, config.markFluids, partialTick)
            : null;
        if (ClientMarks.marks().isEmpty() && preview == null) return;

        Camera camera = event.getCamera();
        Vec3 cameraPosition = camera.getPosition();
        PoseStack pose = event.getPoseStack();
        MultiBufferSource.BufferSource buffers = minecraft.renderBuffers().bufferSource();
        String dimension = minecraft.level.dimension().location().toString();

        pose.pushPose();
        pose.translate(-cameraPosition.x, -cameraPosition.y, -cameraPosition.z);
        VertexConsumer lines = buffers.getBuffer(RenderType.lines());
        for (ClientMarks.Mark mark : ClientMarks.marks()) {
            if (!mark.dimension.equals(dimension)) continue;
            AABB box = bounds(minecraft, mark, partialTick);
            float alpha = mark.present ? 1F : 0.45F;
            int color = mark.color;
            LevelRenderer.renderLineBox(pose, lines, box,
                ((color >> 16) & 0xFF) / 255F, ((color >> 8) & 0xFF) / 255F, (color & 0xFF) / 255F, alpha);
        }
        if (preview != null) {
            AABB box = previewBounds(minecraft, preview, partialTick);
            if (box != null) {
                float pulse = 0.55F + 0.45F * (float) Math.sin(System.currentTimeMillis() / 120.0D);
                LevelRenderer.renderLineBox(pose, lines, box.inflate(0.01D), 1F, 1F, 1F, pulse);
            }
        }
        buffers.endBatch(RenderType.lines());

        if (config.showMarkLabels) {
            Font font = minecraft.font;
            for (ClientMarks.Mark mark : ClientMarks.marks()) {
                if (!mark.dimension.equals(dimension)) continue;
                AABB box = bounds(minecraft, mark, partialTick);
                Vec3 anchor = new Vec3((box.minX + box.maxX) / 2, box.maxY + 0.35D, (box.minZ + box.maxZ) / 2);
                double distance = anchor.distanceTo(cameraPosition);
                String text = mark.title() + (mark.present ? "" : "（不在了）") + "  " + Math.round(distance) + "m";
                drawLabel(pose, buffers, font, camera, anchor, distance, text, mark.color, config.labelsThroughWalls);
            }
            buffers.endBatch();
        }
        pose.popPose();
    }

    private static void drawLabel(
        PoseStack pose, MultiBufferSource buffers, Font font, Camera camera, Vec3 anchor,
        double distance, String text, int color, boolean throughWalls
    ) {
        pose.pushPose();
        pose.translate(anchor.x, anchor.y, anchor.z);
        pose.mulPose(camera.rotation());
        // Grow with distance so far labels stay readable; capped so near ones stay small.
        float scale = 0.025F * (float) Math.max(1.0D, Math.min(6.0D, distance / 8.0D));
        pose.scale(scale, -scale, scale);
        Matrix4f matrix = pose.last().pose();
        float x = -font.width(text) / 2F;
        int background = (int) (Minecraft.getInstance().options.getBackgroundOpacity(0.35F) * 255F) << 24;
        font.drawInBatch(text, x, 0, (color & 0x00FFFFFF) | 0x80000000, false, matrix, buffers,
            throughWalls ? Font.DisplayMode.SEE_THROUGH : Font.DisplayMode.NORMAL, background, LightTexture.FULL_BRIGHT);
        font.drawInBatch(text, x, 0, color | 0xFF000000, false, matrix, buffers, Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
        pose.popPose();
    }

    static AABB bounds(Minecraft minecraft, ClientMarks.Mark mark, float partialTick) {
        if (mark.isEntity()) {
            Entity entity = mark.present ? minecraft.level.getEntity(mark.entityId) : null;
            if (entity != null && entity.getUUID().equals(mark.entityUuid)) return entityBounds(entity, partialTick);
            return new AABB(mark.position.x - 0.3D, mark.position.y, mark.position.z - 0.3D,
                mark.position.x + 0.3D, mark.position.y + 1.8D, mark.position.z + 0.3D);
        }
        return blockBounds(minecraft, mark.blockPos);
    }

    private static AABB previewBounds(Minecraft minecraft, HitResult hit, float partialTick) {
        if (hit instanceof EntityHitResult entityHit) return entityBounds(entityHit.getEntity(), partialTick);
        if (hit instanceof BlockHitResult blockHit) return blockBounds(minecraft, blockHit.getBlockPos());
        return null;
    }

    private static AABB entityBounds(Entity entity, float partialTick) {
        Vec3 offset = entity.getPosition(partialTick).subtract(entity.position());
        return entity.getBoundingBox().move(offset).inflate(0.05D);
    }

    private static AABB blockBounds(Minecraft minecraft, BlockPos pos) {
        BlockState state = minecraft.level.getBlockState(pos);
        VoxelShape shape = state.getShape(minecraft.level, pos);
        AABB box = shape.isEmpty() ? new AABB(0, 0, 0, 1, 1, 1) : shape.bounds();
        return box.move(pos).inflate(0.004D);
    }
}
