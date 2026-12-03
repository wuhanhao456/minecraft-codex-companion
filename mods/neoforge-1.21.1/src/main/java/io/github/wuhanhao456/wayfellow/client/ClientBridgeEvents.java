package io.github.wuhanhao456.wayfellow.client;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import io.github.wuhanhao456.wayfellow.forge.client.ForgeNpcActor;
import io.github.wuhanhao456.wayfellow.forge.WayfellowNetwork;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforge.client.event.ClientChatEvent;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.common.Mod;

import java.util.UUID;

@EventBusSubscriber(modid = WayfellowMod.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.GAME)
public final class ClientBridgeEvents {
    private static final int CONFIG_RELOAD_INTERVAL_TICKS = 20;
    private static final BridgeConfig CONFIG = BridgeConfig.load();
    private static final BridgeClient CLIENT = new BridgeClient(CONFIG, ForgeNpcActor::new);
    private static final BridgeConfigWatcher CONFIG_WATCHER = new BridgeConfigWatcher(BridgeConfig.path());
    private static final BackgroundPauseLease BACKGROUND_PAUSE_LEASE = new BackgroundPauseLease();
    private static final PlayerGameEventCapture GAME_EVENTS = new PlayerGameEventCapture();
    private static int configReloadTicks;

    private ClientBridgeEvents() {
    }

    @SubscribeEvent
    public static void onLogin(ClientPlayerNetworkEvent.LoggingIn event) {
        GAME_EVENTS.reset();
        BACKGROUND_PAUSE_LEASE.clear();
        CLIENT.onLogin();
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        GAME_EVENTS.reset();
        BACKGROUND_PAUSE_LEASE.clear();
        CLIENT.onLogout();
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        if (++configReloadTicks >= CONFIG_RELOAD_INTERVAL_TICKS) {
            configReloadTicks = 0;
            CONFIG_WATCHER.changedConfiguration(CLIENT.config()).ifPresent(CLIENT::applyConfig);
        }
        keepSingleplayerTasksRunning();
        CLIENT.tick();
        GAME_EVENTS.tick(CLIENT);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onLocalChat(ClientChatEvent event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return;
        String sender = minecraft.player.getGameProfile().getName();
        String message = event.getMessage();
        var foodReserve = FoodReserveChatPolicy.requestedCount(message, CLIENT.config().name);
        if (foodReserve.isPresent()) {
            JsonObject setting = new JsonObject();
            setting.addProperty("count", foodReserve.getAsInt());
            WayfellowNetwork.sendToServer("set-food-reserve", setting);
            // On a remote server the server keeps the value per companion and
            // never writes its own config, so remember it locally for the next login.
            if (minecraft.getSingleplayerServer() == null) CLIENT.config().setFoodReserveCount(foodReserve.getAsInt());
            return;
        }
        if (!ClientChatForwardingPolicy.shouldForwardLocal(message)) return;
        CLIENT.onIncomingChat(sender, message);
    }

    @SubscribeEvent
    public static void onRemoteChat(ClientChatReceivedEvent event) {
        if (event instanceof ClientChatReceivedEvent.System system) {
            if (!system.isOverlay()) GAME_EVENTS.onSystemMessage(event.getMessage(), CLIENT);
            return;
        }
        // Only signed player messages belong here. Local T chat is captured by
        // ClientChatEvent, so its server echo must not create a second AI turn.
        if (!(event instanceof ClientChatReceivedEvent.Player) || event.isSystem()) return;
        Minecraft minecraft = Minecraft.getInstance();
        String sender = resolveSender(minecraft, event.getSender());
        String localPlayer = minecraft.player == null ? null : minecraft.player.getGameProfile().getName();
        if (!ClientChatForwardingPolicy.shouldForwardRemote(
            sender,
            localPlayer,
            CLIENT.config().name,
            event.getMessage().getString()
        )) return;
        CLIENT.onIncomingChat(sender, event.getMessage().getString());
    }

    private static String resolveSender(Minecraft minecraft, UUID senderId) {
        if (minecraft.getConnection() != null) {
            PlayerInfo info = minecraft.getConnection().getPlayerInfo(senderId);
            if (info != null) return info.getProfile().getName();
        }
        return null;
    }

    private static void keepSingleplayerTasksRunning() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            BACKGROUND_PAUSE_LEASE.clear();
            return;
        }
        boolean windowActive = minecraft.isWindowActive();
        if (windowActive) BACKGROUND_PAUSE_LEASE.clear();
        if (!windowActive && minecraft.mouseHandler.isMouseGrabbed()) {
            minecraft.mouseHandler.releaseMouse();
        }
        if (!CLIENT.config().keepSingleplayerRunningInBackground) return;
        if (minecraft.options.pauseOnLostFocus) minecraft.options.pauseOnLostFocus = false;
        if (!windowActive && minecraft.screen instanceof PauseScreen
            && !BACKGROUND_PAUSE_LEASE.isActive(System.nanoTime())) {
            // Disabling pause-on-focus-loss does not resume an already-opened
            // pause screen. Close only that vanilla screen while the game is
            // in the background; chats, inventories and mod screens remain
            // untouched.
            minecraft.setScreen(null);
        }
    }

    public static void armBackgroundPauseLease(long requestedMillis) {
        BACKGROUND_PAUSE_LEASE.arm(System.nanoTime(), requestedMillis);
    }

    /** The bridge to the control program, for the settings screen and marks. */
    public static BridgeClient client() {
        return CLIENT;
    }

    /**
     * Applies config/wayfellow.json right away after the
     * settings screen saved it. A file with working connection settings goes
     * through the normal reconnect path; otherwise only the companion and
     * behaviour settings are taken over, so a half-edited url never drops a
     * working connection.
     */
    public static void reloadConfigNow() {
        var ready = BridgeConfig.readReady(BridgeConfig.path());
        if (ready.isPresent()) {
            CLIENT.applyConfig(ready.get());
            return;
        }
        BridgeConfig.readAny(BridgeConfig.path()).ifPresent(loaded -> CLIENT.config().applyLocalSettingsFrom(loaded));
    }

    public static void acknowledgeChatDelivery(String deliveryId) {
        CLIENT.acknowledgeChatDelivery(deliveryId);
    }
}
