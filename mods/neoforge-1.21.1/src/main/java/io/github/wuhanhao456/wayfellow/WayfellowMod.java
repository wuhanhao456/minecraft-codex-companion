package io.github.wuhanhao456.wayfellow;

import io.github.wuhanhao456.wayfellow.forge.WayfellowNetwork;
import io.github.wuhanhao456.wayfellow.forge.ModEntities;
import io.github.wuhanhao456.wayfellow.forge.ModMenus;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;

@Mod(WayfellowMod.MOD_ID)
public final class WayfellowMod {
    public static final String MOD_ID = "wayfellow";

    public WayfellowMod(IEventBus modBus) {
        ModEntities.ENTITY_TYPES.register(modBus);
        ModMenus.MENU_TYPES.register(modBus);
        modBus.addListener(WayfellowNetwork::register);
    }
}
