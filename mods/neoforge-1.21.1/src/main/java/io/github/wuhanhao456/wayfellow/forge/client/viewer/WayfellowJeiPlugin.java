package io.github.wuhanhao456.wayfellow.forge.client.viewer;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;

/**
 * Discovered by JEI through its annotation scan; never loaded when JEI is
 * absent. It only keeps a reference to the runtime for read-only lookups.
 */
@JeiPlugin
public final class WayfellowJeiPlugin implements IModPlugin {
    private static final ResourceLocation UID =
        ResourceLocation.fromNamespaceAndPath(WayfellowMod.MOD_ID, "recipe_reader");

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
