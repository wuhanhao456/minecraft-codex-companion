package io.github.wuhanhao456.wayfellow.forge.client;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import io.github.wuhanhao456.wayfellow.client.BridgeConfig;
import io.github.wuhanhao456.wayfellow.forge.WayfellowNpcEntity;
import io.github.wuhanhao456.wayfellow.forge.client.model.ClientModelLibrary;
import io.github.wuhanhao456.wayfellow.forge.client.model.CompanionItemInHandLayer;
import io.github.wuhanhao456.wayfellow.forge.client.model.CompanionSwitchModel;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.resources.ResourceLocation;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

public final class WayfellowNpcRenderer extends MobRenderer<WayfellowNpcEntity, CompanionSwitchModel> {
    private static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath(
        WayfellowMod.MOD_ID,
        "textures/entity/wayfellow_catgirl.png"
    );
    private static final ResourceLocation CUSTOM_TEXTURE = ResourceLocation.fromNamespaceAndPath(
        WayfellowMod.MOD_ID,
        "dynamic/wayfellow_catgirl_custom"
    );

    /** Bumped when the skin path is saved in the settings screen; renderers reload on the render thread. */
    private static volatile int skinGeneration;

    private ResourceLocation texture;
    private int loadedSkinGeneration;

    public WayfellowNpcRenderer(EntityRendererProvider.Context context) {
        super(context, CompanionSwitchModel.create(new WayfellowCatgirlModel(context.bakeLayer(WayfellowCatgirlModel.LAYER))), 0.5F);
        loadedSkinGeneration = skinGeneration;
        texture = loadConfiguredTexture();
        addLayer(new CompanionItemInHandLayer(this, context.getItemInHandRenderer()));
    }

    @Override
    public void render(WayfellowNpcEntity entity, float yaw, float partialTick, PoseStack poseStack, MultiBufferSource buffers, int light) {
        // Every client draws the model the server put on the companion, once it has the bundle.
        getModel().use(entity, ClientModelLibrary.get(entity.modelHash()));
        super.render(entity, yaw, partialTick, poseStack, buffers, light);
    }

    @Override
    public ResourceLocation getTextureLocation(WayfellowNpcEntity entity) {
        ClientModelLibrary.Ready custom = getModel().custom();
        if (custom != null) return custom.texture();
        if (loadedSkinGeneration != skinGeneration) {
            loadedSkinGeneration = skinGeneration;
            texture = loadConfiguredTexture();
        }
        return texture;
    }

    /** Asks every companion renderer to load the configured skin again before its next frame. */
    public static void requestSkinReload() {
        skinGeneration++;
    }

    private static ResourceLocation loadConfiguredTexture() {
        try {
            BridgeConfig config = BridgeConfig.load();
            Path configured = Path.of(config.npcSkinPath);
            Path skinPath = configured.isAbsolute()
                ? configured
                : Minecraft.getInstance().gameDirectory.toPath().resolve(configured).normalize();
            if (!Files.isRegularFile(skinPath)) return TEXTURE;
            try (InputStream input = Files.newInputStream(skinPath)) {
                NativeImage image = NativeImage.read(input);
                if (image.getWidth() != 128 || image.getHeight() != 64) {
                    image.close();
                    return TEXTURE;
                }
                Minecraft.getInstance().getTextureManager().register(CUSTOM_TEXTURE, new DynamicTexture(image));
                return CUSTOM_TEXTURE;
            }
        } catch (IOException | RuntimeException ignored) {
            return TEXTURE;
        }
    }

    @Override
    protected void scale(WayfellowNpcEntity entity, PoseStack poseStack, float partialTick) {
        if (getModel().custom() != null) return;
        poseStack.scale(0.9375F, 0.9375F, 0.9375F);
    }

    @Override
    protected void setupRotations(WayfellowNpcEntity entity, PoseStack poseStack, float ageInTicks, float rotationYaw, float partialTick, float scale) {
        super.setupRotations(entity, poseStack, ageInTicks, rotationYaw, partialTick, scale);
        ClientModelLibrary.Ready custom = getModel().custom();
        // A custom model with its own death animation lies down by itself.
        boolean animatedDeath = custom != null && custom.model().animations.containsKey("death");
        if (entity.isDowned() && !animatedDeath) {
            poseStack.translate(0.15, 0.05, 0);
            poseStack.mulPose(Axis.ZP.rotationDegrees(82.0F));
        }
    }
}
