package cn.codex.minecraftbridge.forge.client.ui;

import cn.codex.minecraftbridge.MinecraftCodexBridge;
import cn.codex.minecraftbridge.forge.client.mark.MarkHud;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import org.lwjgl.glfw.GLFW;

/**
 * The single companion key (default G, changeable under Options → Controls):
 * hold it to mark what the crosshair points at, Alt + key opens the settings.
 */
@EventBusSubscriber(modid = MinecraftCodexBridge.MOD_ID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class CompanionKeyRegistration {
    public static final String CATEGORY = "key.categories.minecraft_codex_bridge";
    public static final KeyMapping COMPANION_KEY = new KeyMapping(
        "key.minecraft_codex_bridge.companion",
        KeyConflictContext.IN_GAME,
        InputConstants.Type.KEYSYM,
        GLFW.GLFW_KEY_G,
        CATEGORY
    );

    private CompanionKeyRegistration() {
    }

    @SubscribeEvent
    public static void registerKeys(RegisterKeyMappingsEvent event) {
        event.register(COMPANION_KEY);
    }

    @SubscribeEvent
    public static void registerLayers(RegisterGuiLayersEvent event) {
        event.registerAboveAll(ResourceLocation.fromNamespaceAndPath(MinecraftCodexBridge.MOD_ID, "marks"), MarkHud::render);
    }
}
