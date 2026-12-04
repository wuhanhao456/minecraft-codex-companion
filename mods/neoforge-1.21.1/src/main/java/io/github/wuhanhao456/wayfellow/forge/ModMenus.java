package io.github.wuhanhao456.wayfellow.forge;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import net.minecraft.world.inventory.MenuType;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.minecraft.core.registries.Registries;
import net.neoforged.neoforge.registries.DeferredHolder;

public final class ModMenus {
    public static final DeferredRegister<MenuType<?>> MENU_TYPES =
        DeferredRegister.create(Registries.MENU, WayfellowMod.MOD_ID);

    public static final DeferredHolder<MenuType<?>, MenuType<WayfellowNpcMenu>> COMPANION_NPC = MENU_TYPES.register(
        "companion",
        () -> IMenuTypeExtension.create(WayfellowNpcMenu::fromNetwork)
    );

    private ModMenus() {
    }
}
