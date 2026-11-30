package cn.codex.minecraftbridge.forge;

import cn.codex.minecraftbridge.MinecraftCodexBridge;
import net.minecraft.world.inventory.MenuType;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.minecraft.core.registries.Registries;
import net.neoforged.neoforge.registries.DeferredHolder;

public final class ModMenus {
    public static final DeferredRegister<MenuType<?>> MENU_TYPES =
        DeferredRegister.create(Registries.MENU, MinecraftCodexBridge.MOD_ID);

    public static final DeferredHolder<MenuType<?>, MenuType<CodexNpcMenu>> CODEX_NPC = MENU_TYPES.register(
        "codex_npc",
        () -> IMenuTypeExtension.create(CodexNpcMenu::fromNetwork)
    );

    private ModMenus() {
    }
}
