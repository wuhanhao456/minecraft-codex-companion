package io.github.wuhanhao456.wayfellow.forge.client.settings;

import net.neoforged.fml.ModContainer;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/** Client-only: kept out of the mod class so a dedicated server never loads screen classes. */
public final class ConfigScreenHook {
    private ConfigScreenHook() {
    }

    public static void register(ModContainer container) {
        container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> new CompanionSettingsScreen(parent));
    }
}
