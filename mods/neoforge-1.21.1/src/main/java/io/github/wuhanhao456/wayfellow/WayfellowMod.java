package io.github.wuhanhao456.wayfellow;

import io.github.wuhanhao456.wayfellow.forge.WayfellowNetwork;
import io.github.wuhanhao456.wayfellow.forge.ModEntities;
import io.github.wuhanhao456.wayfellow.forge.ModMenus;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;

@Mod(WayfellowMod.MOD_ID)
public final class WayfellowMod {
    public static final String MOD_ID = "wayfellow";

    public WayfellowMod(IEventBus modBus, ModContainer container) {
        ModEntities.ENTITY_TYPES.register(modBus);
        ModMenus.MENU_TYPES.register(modBus);
        modBus.addListener(WayfellowNetwork::register);
        // The Mods list "Config" button opens the same screen as Alt + companion key.
        if (FMLEnvironment.dist.isClient()) io.github.wuhanhao456.wayfellow.forge.client.settings.ConfigScreenHook.register(container);
    }
}
