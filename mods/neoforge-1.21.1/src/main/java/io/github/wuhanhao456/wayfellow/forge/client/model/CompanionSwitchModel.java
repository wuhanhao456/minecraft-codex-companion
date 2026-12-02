package io.github.wuhanhao456.wayfellow.forge.client.model;

import io.github.wuhanhao456.wayfellow.forge.WayfellowNpcEntity;
import io.github.wuhanhao456.wayfellow.forge.client.WayfellowCatgirlModel;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.model.ArmedModel;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import org.joml.Matrix4f;

/**
 * The model the companion renderer draws: the built-in catgirl, or the owner's custom Bedrock/YSM
 * model once every client has it. Switching per entity keeps all of {@code LivingEntityRenderer}
 * (hurt flash, death tilt, invisibility, name tag, render events) for both.
 */
public final class CompanionSwitchModel extends EntityModel<WayfellowNpcEntity> implements ArmedModel {
    private static final float MIN_SCALE = 1.0E-4F;

    private final WayfellowCatgirlModel fallback;
    private ClientModelLibrary.Ready custom;
    private CompanionAnimator animator;
    private float partialTick;
    private final Matrix4f baseInverse = new Matrix4f();
    private final Matrix4f rightHand = new Matrix4f();
    private final Matrix4f leftHand = new Matrix4f();
    private boolean hasRightHand;
    private boolean hasLeftHand;

    private static final class Holder {
        CompanionSwitchModel model;

        RenderType renderType(ResourceLocation texture) {
            ClientModelLibrary.Ready custom = model.custom;
            if (custom == null) return model.fallback.renderType(texture);
            return custom.model().allCutout ? RenderType.entityCutoutNoCull(texture) : RenderType.entityTranslucent(texture);
        }
    }

    public static CompanionSwitchModel create(WayfellowCatgirlModel fallback) {
        Holder holder = new Holder();
        CompanionSwitchModel model = new CompanionSwitchModel(fallback, holder);
        holder.model = model;
        return model;
    }

    private CompanionSwitchModel(WayfellowCatgirlModel fallback, Holder holder) {
        super(holder::renderType);
        this.fallback = fallback;
    }

    public WayfellowCatgirlModel fallback() {
        return fallback;
    }

    /** Chooses what to draw for the entity about to render; null draws the catgirl. */
    public void use(WayfellowNpcEntity entity, ClientModelLibrary.Ready ready) {
        custom = ready;
        animator = ready == null ? null : CompanionModelRenderState.animator(entity, ready.model());
        hasRightHand = false;
        hasLeftHand = false;
    }

    public ClientModelLibrary.Ready custom() {
        return custom;
    }

    @Override
    public void prepareMobModel(WayfellowNpcEntity entity, float limbSwing, float limbSwingAmount, float partialTick) {
        this.partialTick = partialTick;
        fallback.attackTime = attackTime;
        fallback.riding = riding;
        fallback.young = young;
        if (custom == null) fallback.prepareMobModel(entity, limbSwing, limbSwingAmount, partialTick);
    }

    @Override
    public void setupAnim(WayfellowNpcEntity entity, float limbSwing, float limbSwingAmount, float ageInTicks, float netHeadYaw, float headPitch) {
        if (custom == null) {
            fallback.setupAnim(entity, limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch);
            return;
        }
        CompanionAnimator.State state = new CompanionAnimator.State();
        float tick = partialTick;
        state.seconds = (entity.tickCount + tick) / 20.0;
        state.lifeTime = state.seconds;
        state.gameTime = entity.level().getGameTime() + tick;
        state.groundSpeed = Math.hypot(entity.getX() - entity.xo, entity.getZ() - entity.zo) * 20.0;
        state.verticalSpeed = (entity.getY() - entity.yo) * 20.0;
        state.yawSpeed = (entity.yBodyRot - entity.yBodyRotO) * 20.0;
        state.limbSwing = limbSwing;
        state.limbSwingAmount = limbSwingAmount;
        state.headYaw = netHeadYaw;
        state.headPitch = headPitch;
        state.bodyYaw = entity.yBodyRot;
        state.health = entity.getHealth();
        state.maxHealth = entity.getMaxHealth();
        state.hurtTime = entity.hurtTime;
        state.foodLevel = entity.foodLevel();
        state.onGround = entity.onGround();
        state.inWater = entity.isInWater();
        state.swimming = entity.isSwimming();
        state.sleeping = entity.isSleeping();
        state.riding = entity.isPassenger();
        state.crouching = entity.isCrouching();
        state.sprinting = entity.isSprinting();
        state.fallFlying = entity.isFallFlying();
        state.climbing = entity.onClimbable();
        state.dead = entity.isDeadOrDying() || entity.isDowned();
        state.usingItem = entity.isUsingItem();
        state.usingOffhand = entity.getUsedItemHand() == InteractionHand.OFF_HAND;
        state.swingSequence = entity.workAnimationSequence();
        state.swingOffhand = entity.clientWorkAnimationHand() == InteractionHand.OFF_HAND;
        state.hasMainhand = !entity.getMainHandItem().isEmpty();
        state.hasOffhand = !entity.getOffhandItem().isEmpty();
        state.armor = entity.getArmorValue();
        animator.update(state);
    }

    @Override
    public void renderToBuffer(PoseStack poseStack, VertexConsumer consumer, int light, int overlay, int color) {
        if (custom == null) {
            fallback.renderToBuffer(poseStack, consumer, light, overlay, color);
            return;
        }
        poseStack.pushPose();
        // LivingEntityRenderer flips Y/X and lifts vanilla models by 1.501 blocks; Bedrock
        // models are authored feet-at-origin and Y-up, so undo both.
        poseStack.translate(0.0F, 1.501F, 0.0F);
        poseStack.scale(-1.0F, -1.0F, 1.0F);
        poseStack.last().pose().invert(baseInverse);
        BakedCompanionModel model = custom.model();
        for (int root : model.roots) renderBone(model, root, poseStack, consumer, light, overlay, color);
        poseStack.popPose();
    }

    private void renderBone(
        BakedCompanionModel model,
        int index,
        PoseStack poseStack,
        VertexConsumer consumer,
        int light,
        int overlay,
        int color
    ) {
        BakedCompanionModel.Bone bone = model.bones[index];
        float[] pose = animator.pose;
        int k = index * 9;
        float sx = pose[k + 6];
        float sy = pose[k + 7];
        float sz = pose[k + 8];
        // YSM models hide parts by scaling them to zero; skip them and their children.
        if (Math.abs(sx) < MIN_SCALE && Math.abs(sy) < MIN_SCALE && Math.abs(sz) < MIN_SCALE) return;
        poseStack.pushPose();
        poseStack.translate(pose[k + 3], pose[k + 4], pose[k + 5]);
        poseStack.translate(bone.pivotX, bone.pivotY, bone.pivotZ);
        if (pose[k + 2] != 0) poseStack.mulPose(Axis.ZP.rotation(pose[k + 2]));
        if (pose[k + 1] != 0) poseStack.mulPose(Axis.YP.rotation(pose[k + 1]));
        if (pose[k] != 0) poseStack.mulPose(Axis.XP.rotation(pose[k]));
        poseStack.scale(nonZero(sx), nonZero(sy), nonZero(sz));
        if (index == model.rightHandBone) {
            baseInverse.mul(poseStack.last().pose(), rightHand);
            hasRightHand = true;
        } else if (index == model.leftHandBone) {
            baseInverse.mul(poseStack.last().pose(), leftHand);
            hasLeftHand = true;
        }
        poseStack.translate(-bone.pivotX, -bone.pivotY, -bone.pivotZ);
        if (bone.visible && bone.quads.length > 0) emit(bone.quads, poseStack.last(), consumer, light, overlay, color);
        for (int child : bone.children) renderBone(model, child, poseStack, consumer, light, overlay, color);
        poseStack.popPose();
    }

    private static float nonZero(float scale) {
        if (Math.abs(scale) >= MIN_SCALE) return scale;
        return scale < 0 ? -MIN_SCALE : MIN_SCALE;
    }

    private static void emit(float[] quads, PoseStack.Pose pose, VertexConsumer consumer, int light, int overlay, int color) {
        for (int q = 0; q < quads.length; q += BakedCompanionModel.QUAD_FLOATS) {
            float nx = quads[q + 20];
            float ny = quads[q + 21];
            float nz = quads[q + 22];
            for (int v = 0; v < 4; v++) {
                int base = q + v * 5;
                consumer.addVertex(pose, quads[base], quads[base + 1], quads[base + 2])
                    .setColor(color)
                    .setUv(quads[base + 3], quads[base + 4])
                    .setOverlay(overlay)
                    .setLight(light)
                    .setNormal(pose, nx, ny, nz);
            }
        }
    }

    /**
     * Moves {@code poseStack} (in the renderer's model space) to the custom model's hand locator,
     * ready for the item renderer. Returns false when the model has no locator for that arm.
     */
    boolean translateToLocator(HumanoidArm arm, PoseStack poseStack) {
        boolean right = arm == HumanoidArm.RIGHT;
        if (right ? !hasRightHand : !hasLeftHand) return false;
        poseStack.translate(0.0F, 1.501F, 0.0F);
        poseStack.scale(-1.0F, -1.0F, 1.0F);
        poseStack.mulPose(right ? rightHand : leftHand);
        poseStack.translate(0.0F, -0.0625F, -0.1F);
        poseStack.mulPose(Axis.XP.rotationDegrees(-90.0F));
        return true;
    }

    @Override
    public void translateToHand(HumanoidArm arm, PoseStack poseStack) {
        fallback.translateToHand(arm, poseStack);
    }
}
