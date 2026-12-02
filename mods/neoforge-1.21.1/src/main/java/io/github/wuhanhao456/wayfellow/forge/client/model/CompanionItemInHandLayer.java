package io.github.wuhanhao456.wayfellow.forge.client.model;

import io.github.wuhanhao456.wayfellow.forge.WayfellowNpcEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

/**
 * Held items: on the catgirl's arms as before, or on a custom model's hand locators
 * ({@code RightHandLocator}/{@code LeftHandLocator} as in YSM, or Bedrock's
 * {@code rightItem}/{@code leftItem}). Custom models without locators draw no held items.
 */
public final class CompanionItemInHandLayer extends ItemInHandLayer<WayfellowNpcEntity, CompanionSwitchModel> {
    private final ItemInHandRenderer itemRenderer;

    public CompanionItemInHandLayer(RenderLayerParent<WayfellowNpcEntity, CompanionSwitchModel> parent, ItemInHandRenderer itemRenderer) {
        super(parent, itemRenderer);
        this.itemRenderer = itemRenderer;
    }

    @Override
    protected void renderArmWithItem(
        LivingEntity entity,
        ItemStack stack,
        ItemDisplayContext context,
        HumanoidArm arm,
        PoseStack poseStack,
        MultiBufferSource buffers,
        int light
    ) {
        CompanionSwitchModel model = getParentModel();
        if (model.custom() == null) {
            super.renderArmWithItem(entity, stack, context, arm, poseStack, buffers, light);
            return;
        }
        if (stack.isEmpty()) return;
        poseStack.pushPose();
        if (model.translateToLocator(arm, poseStack)) {
            itemRenderer.renderItem(entity, stack, context, arm == HumanoidArm.LEFT, poseStack, buffers, light);
        }
        poseStack.popPose();
    }
}
