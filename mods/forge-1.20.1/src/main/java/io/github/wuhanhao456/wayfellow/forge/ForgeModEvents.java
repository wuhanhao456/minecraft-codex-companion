package io.github.wuhanhao456.wayfellow.forge;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = WayfellowMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class ForgeModEvents {
    private ForgeModEvents() {
    }

    @SubscribeEvent
    public static void createAttributes(EntityAttributeCreationEvent event) {
        event.put(ModEntities.CODEX_NPC.get(), WayfellowNpcEntity.createAttributes().build());
    }
}
