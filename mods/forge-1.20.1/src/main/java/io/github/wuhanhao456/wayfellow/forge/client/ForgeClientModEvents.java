package io.github.wuhanhao456.wayfellow.forge.client;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import io.github.wuhanhao456.wayfellow.forge.ModEntities;
import io.github.wuhanhao456.wayfellow.forge.ModMenus;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

@Mod.EventBusSubscriber(modid = WayfellowMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class ForgeClientModEvents {
    private ForgeClientModEvents() {
    }

    @SubscribeEvent
    public static void clientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> MenuScreens.register(ModMenus.CODEX_NPC.get(), WayfellowNpcScreen::new));
    }

    @SubscribeEvent
    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(ModEntities.CODEX_NPC.get(), WayfellowNpcRenderer::new);
    }

    @SubscribeEvent
    public static void registerLayers(EntityRenderersEvent.RegisterLayerDefinitions event) {
        event.registerLayerDefinition(WayfellowCatgirlModel.LAYER, WayfellowCatgirlModel::createBodyLayer);
    }
}
