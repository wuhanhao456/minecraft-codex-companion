package io.github.wuhanhao456.wayfellow.forge;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import net.minecraft.world.inventory.MenuType;
import net.minecraftforge.common.extensions.IForgeMenuType;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class ModMenus {
    public static final DeferredRegister<MenuType<?>> MENU_TYPES =
        DeferredRegister.create(ForgeRegistries.MENU_TYPES, WayfellowMod.MOD_ID);

    public static final RegistryObject<MenuType<WayfellowNpcMenu>> CODEX_NPC = MENU_TYPES.register(
        "companion",
        () -> IForgeMenuType.create(WayfellowNpcMenu::fromNetwork)
    );

    private ModMenus() {
    }
}
