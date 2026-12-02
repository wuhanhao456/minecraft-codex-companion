package cn.codex.minecraftbridge.forge.client.model;

import cn.codex.minecraftbridge.MinecraftCodexBridge;
import cn.codex.minecraftbridge.client.BridgeConfig;
import cn.codex.minecraftbridge.forge.client.ForgeNpcActor;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

import java.util.List;

/**
 * Client hooks for custom companion models and the {@code /companionmodel} client command:
 * {@code list}, {@code use <name>}, {@code default} and {@code reload}.
 */
@EventBusSubscriber(modid = MinecraftCodexBridge.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.GAME)
public final class CompanionModelClientEvents {
    private CompanionModelClientEvents() {
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        ClientModelLibrary.tick();
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientModelLibrary.clear();
    }

    @SubscribeEvent
    public static void registerCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("companionmodel")
            .executes(CompanionModelClientEvents::list)
            .then(Commands.literal("list").executes(CompanionModelClientEvents::list))
            .then(Commands.literal("default").executes(context -> select(context, "")))
            .then(Commands.literal("reload").executes(context -> {
                ClientModelLibrary.reloadSelection();
                reply(context, "已重新读取伙伴模型，几秒内生效", ChatFormatting.GREEN);
                return 1;
            }))
            .then(Commands.literal("use").then(Commands.argument("name", StringArgumentType.greedyString())
                .suggests((context, builder) -> SharedSuggestionProvider.suggest(ClientModelLibrary.available(), builder))
                .executes(context -> select(context, StringArgumentType.getString(context, "name")))))
        );
    }

    private static int list(CommandContext<CommandSourceStack> context) {
        List<String> models = ClientModelLibrary.available();
        BridgeConfig config = config();
        String current = config.npcModel.isEmpty() ? "默认外观" : config.npcModel;
        reply(context, "当前伙伴模型：" + current, ChatFormatting.YELLOW);
        if (models.isEmpty()) {
            reply(context, "把基岩版或 YSM 模型（文件夹或 .zip）放到 "
                + ClientModelLibrary.LIBRARY.toAbsolutePath().normalize() + "，再用 /companionmodel use <名称>", ChatFormatting.GRAY);
        } else {
            reply(context, "可用模型：" + String.join("，", models), ChatFormatting.GRAY);
        }
        return models.size();
    }

    private static int select(CommandContext<CommandSourceStack> context, String name) {
        String value = name == null ? "" : name.trim();
        if (!value.isEmpty() && ClientModelLibrary.resolve(value) == null) {
            reply(context, "找不到模型 " + value + "，用 /companionmodel list 查看可用模型", ChatFormatting.RED);
            return 0;
        }
        if (!config().setNpcModel(value)) {
            reply(context, "保存设置失败，请检查 config/minecraft-codex-companion.json 是否可写", ChatFormatting.RED);
            return 0;
        }
        ClientModelLibrary.reloadSelection();
        reply(context, value.isEmpty() ? "伙伴恢复默认外观" : "伙伴模型设为 " + value + "，正在打包并同步……", ChatFormatting.GREEN);
        return 1;
    }

    private static BridgeConfig config() {
        BridgeConfig config = ForgeNpcActor.activeConfig();
        return config != null ? config : BridgeConfig.load();
    }

    private static void reply(CommandContext<CommandSourceStack> context, String message, ChatFormatting color) {
        context.getSource().sendSystemMessage(Component.literal(message).withStyle(color));
    }
}
