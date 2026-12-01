package cn.codex.minecraftbridge;

import cn.codex.minecraftbridge.forge.CodexNetwork;
import cn.codex.minecraftbridge.forge.ModEntities;
import cn.codex.minecraftbridge.forge.ModMenus;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;

@Mod(MinecraftCodexBridge.MOD_ID)
public final class MinecraftCodexBridge {
    public static final String MOD_ID = "minecraft_codex_bridge";

    public MinecraftCodexBridge(IEventBus modBus) {
        ModEntities.ENTITY_TYPES.register(modBus);
        ModMenus.MENU_TYPES.register(modBus);
        modBus.addListener(CodexNetwork::register);
    }
}
