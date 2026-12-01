package cn.codex.minecraftbridge.forge.client.viewer;

import cn.codex.minecraftbridge.MinecraftCodexBridge;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;

/**
 * Discovered by JEI through its annotation scan; never loaded when JEI is
 * absent. It only keeps a reference to the runtime for read-only lookups.
 */
@JeiPlugin
public final class CodexJeiPlugin implements IModPlugin {
    private static final ResourceLocation UID =
        ResourceLocation.fromNamespaceAndPath(MinecraftCodexBridge.MOD_ID, "recipe_reader");

    @Override
    public ResourceLocation getPluginUid() {
        return UID;
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
        JeiRecipeViewer.runtime = jeiRuntime;
    }

    @Override
    public void onRuntimeUnavailable() {
        JeiRecipeViewer.runtime = null;
    }
}
