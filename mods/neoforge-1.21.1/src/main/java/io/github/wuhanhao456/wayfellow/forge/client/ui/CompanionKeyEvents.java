package io.github.wuhanhao456.wayfellow.forge.client.ui;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import io.github.wuhanhao456.wayfellow.forge.client.mark.ClientMarks;
import io.github.wuhanhao456.wayfellow.forge.client.mark.MarkTargeting;
import io.github.wuhanhao456.wayfellow.forge.client.settings.CompanionSettingsScreen;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.settings.KeyModifier;
import org.lwjgl.glfw.GLFW;

/**
 * Companion key behaviour.
 *
 * <ul>
 *   <li>Alt + key: open the settings screen.</li>
 *   <li>Hold the key: the target under the crosshair is outlined and a bar
 *       fills under the crosshair; when it is full the target is marked, or
 *       unmarked when it already was.</li>
 *   <li>Tap the key: a reminder of what the key does and how many marks exist.</li>
 * </ul>
 *
 * <p>Raw key events are used instead of {@code KeyMapping#isDown}, because the
 * key mapping does not fire while Alt is held.
 */
@EventBusSubscriber(modid = WayfellowMod.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.GAME)
public final class CompanionKeyEvents {
    private static boolean holding;
    private static boolean holdDone;
    private static boolean suppressUntilRelease;
    private static boolean openSettingsNextTick;
    private static long holdStartNanos;

    private CompanionKeyEvents() {
    }

    /** 0..1 progress of the current hold, or -1 when the key is not held. */
    public static float holdProgress() {
        if (!holding) return -1F;
        if (holdDone) return 1F;
        float millis = (System.nanoTime() - holdStartNanos) / 1_000_000F;
        return Math.min(1F, millis / Math.max(1, ClientUiConfig.get().markHoldMillis));
    }

    /** Opens the settings screen on the next tick (after a chat command closes the chat). */
    public static void requestOpenSettings() {
        openSettingsNextTick = true;
    }

    public static boolean isHolding() {
        return holding;
    }

    public static boolean holdFinished() {
        return holding && holdDone;
    }

    @SubscribeEvent
    public static void onKey(InputEvent.Key event) {
        handle(InputConstants.Type.KEYSYM, event.getKey(), event.getScanCode(), event.getAction(), event.getModifiers());
    }

    @SubscribeEvent
    public static void onMouse(InputEvent.MouseButton.Pre event) {
        handle(InputConstants.Type.MOUSE, event.getButton(), -1, event.getAction(), event.getModifiers());
    }

    private static void handle(InputConstants.Type type, int code, int scanCode, int action, int modifiers) {
        if (!matches(type, code, scanCode)) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (action == GLFW.GLFW_PRESS) {
            if (minecraft.screen != null || minecraft.player == null || minecraft.level == null) return;
            if ((modifiers & GLFW.GLFW_MOD_ALT) != 0) {
                // Opened on the next tick so the key's own character never lands in a text box.
                openSettingsNextTick = true;
                suppressUntilRelease = true;
                holding = false;
                return;
            }
            KeyModifier required = CompanionKeyRegistration.COMPANION_KEY.getKeyModifier();
            if (required != KeyModifier.NONE && required != KeyModifier.ALT && !required.isActive(null)) return;
            holding = true;
            holdDone = false;
            holdStartNanos = System.nanoTime();
        } else if (action == GLFW.GLFW_RELEASE) {
            if (suppressUntilRelease) {
                suppressUntilRelease = false;
                return;
            }
            if (holding && !holdDone) showHint(minecraft);
            holding = false;
            holdDone = false;
        }
    }

    private static boolean matches(InputConstants.Type type, int code, int scanCode) {
        InputConstants.Key key = CompanionKeyRegistration.COMPANION_KEY.getKey();
        if (key.getType() != type && !(key.getType() == InputConstants.Type.SCANCODE && type == InputConstants.Type.KEYSYM)) return false;
        if (key.getType() == InputConstants.Type.SCANCODE) return key.getValue() == scanCode;
        return key.getValue() == code;
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        // Presses are read from raw input events; drain the mapping's own click counter.
        while (CompanionKeyRegistration.COMPANION_KEY.consumeClick()) {
            // nothing: handled in onKey / onMouse
        }
        if (openSettingsNextTick) {
            openSettingsNextTick = false;
            if (minecraft.screen == null && minecraft.player != null) minecraft.setScreen(new CompanionSettingsScreen(null));
        }
        if (holding) {
            if (minecraft.screen != null || minecraft.player == null || !physicallyDown(minecraft)) {
                holding = false;
                holdDone = false;
            } else if (!holdDone && holdProgress() >= 1F) {
                holdDone = true;
                ClientUiConfig config = ClientUiConfig.get();
                ClientMarks.toggle(minecraft, MarkTargeting.pick(minecraft, config.markRange, config.markFluids, 1F));
            }
        }
        ClientMarks.tick(minecraft);
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        holding = false;
        holdDone = false;
        suppressUntilRelease = false;
        ClientMarks.onLogout();
    }

    private static boolean physicallyDown(Minecraft minecraft) {
        InputConstants.Key key = CompanionKeyRegistration.COMPANION_KEY.getKey();
        long window = minecraft.getWindow().getWindow();
        if (key.getType() == InputConstants.Type.MOUSE) return GLFW.glfwGetMouseButton(window, key.getValue()) == GLFW.GLFW_PRESS;
        if (key.getType() == InputConstants.Type.KEYSYM) return InputConstants.isKeyDown(window, key.getValue());
        return true;
    }

    private static void showHint(Minecraft minecraft) {
        String key = CompanionKeyRegistration.COMPANION_KEY.getTranslatedKeyMessage().getString();
        int count = ClientMarks.marks().size();
        minecraft.gui.setOverlayMessage(Component.literal(
            "按住 " + key + " 标记准星指向的方块或实体 · Alt+" + key + " 打开伙伴设置"
                + (count > 0 ? " · 当前 " + count + " 个标记" : "")).withStyle(ChatFormatting.GRAY), false);
    }
}
