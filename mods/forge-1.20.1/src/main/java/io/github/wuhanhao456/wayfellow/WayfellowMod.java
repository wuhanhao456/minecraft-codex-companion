package io.github.wuhanhao456.wayfellow;

import io.github.wuhanhao456.wayfellow.forge.WayfellowNetwork;
import io.github.wuhanhao456.wayfellow.forge.ModEntities;
import io.github.wuhanhao456.wayfellow.forge.ModMenus;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.common.Mod;

@Mod(WayfellowMod.MOD_ID)
public final class WayfellowMod {
    public static final String MOD_ID = "wayfellow";

    @SuppressWarnings("removal")
    public WayfellowMod() {
        var modBus = FMLJavaModLoadingContext.get().getModEventBus();
        ModEntities.ENTITY_TYPES.register(modBus);
        ModMenus.MENU_TYPES.register(modBus);
        WayfellowNetwork.register();
    }
}
