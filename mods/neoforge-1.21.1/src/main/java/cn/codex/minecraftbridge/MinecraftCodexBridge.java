package cn.codex.minecraftbridge;

import cn.codex.minecraftbridge.forge.CodexNetwork;
import cn.codex.minecraftbridge.forge.ModEntities;
import cn.codex.minecraftbridge.forge.ModMenus;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;

@Mod(MinecraftCodexBridge.MOD_ID)
public final class MinecraftCodexBridge {
    public static final String MOD_ID = "minecraft_codex_bridge";

    public MinecraftCodexBridge(IEventBus modBus, ModContainer container) {
        ModEntities.ENTITY_TYPES.register(modBus);
        ModMenus.MENU_TYPES.register(modBus);
        modBus.addListener(CodexNetwork::register);
        // The Mods list "Config" button opens the same screen as Alt + companion key.
        if (FMLEnvironment.dist.isClient()) cn.codex.minecraftbridge.forge.client.settings.ConfigScreenHook.register(container);
    }
}
