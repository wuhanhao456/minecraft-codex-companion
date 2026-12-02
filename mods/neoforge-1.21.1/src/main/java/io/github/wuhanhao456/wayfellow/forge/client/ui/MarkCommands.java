package io.github.wuhanhao456.wayfellow.forge.client.ui;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import io.github.wuhanhao456.wayfellow.forge.client.mark.ClientMarks;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

/**
 * Keyboard-free access to marks and settings:
 * {@code /companionmark [list|clear|remove <n>|tell <n>]} and {@code /companionsettings}.
 */
@EventBusSubscriber(modid = WayfellowMod.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.GAME)
public final class MarkCommands {
    private MarkCommands() {
    }

    @SubscribeEvent
    public static void register(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("companionmark")
            .executes(MarkCommands::list)
            .then(Commands.literal("list").executes(MarkCommands::list))
            .then(Commands.literal("clear").executes(context -> {
                int count = ClientMarks.marks().size();
                ClientMarks.clear(true);
                reply(context, "已清除 " + count + " 个标记", ChatFormatting.YELLOW);
                return count;
            }))
            .then(Commands.literal("remove").then(Commands.argument("number", IntegerArgumentType.integer(1))
                .executes(context -> {
                    ClientMarks.Mark mark = ClientMarks.byIndex(IntegerArgumentType.getInteger(context, "number"));
                    if (mark == null) return missing(context);
                    ClientMarks.remove(mark, true);
                    reply(context, "已取消标记 " + mark.title(), ChatFormatting.YELLOW);
                    return 1;
                })))
            .then(Commands.literal("tell").then(Commands.argument("number", IntegerArgumentType.integer(1))
                .executes(context -> {
                    ClientMarks.Mark mark = ClientMarks.byIndex(IntegerArgumentType.getInteger(context, "number"));
                    if (mark == null) return missing(context);
                    boolean sent = ClientMarks.tellAi(mark);
                    reply(context, sent ? "已把 " + mark.title() + " 告诉 AI" : "没有连接控制程序，AI 收不到",
                        sent ? ChatFormatting.GREEN : ChatFormatting.RED);
                    return sent ? 1 : 0;
                }))));
        event.getDispatcher().register(Commands.literal("companionsettings").executes(context -> {
            CompanionKeyEvents.requestOpenSettings();
            return 1;
        }));
    }

    private static int list(CommandContext<CommandSourceStack> context) {
        if (ClientMarks.marks().isEmpty()) {
            String key = CompanionKeyRegistration.COMPANION_KEY.getTranslatedKeyMessage().getString();
            reply(context, "没有标记。按住 " + key + " 标记准星指向的方块或实体。", ChatFormatting.GRAY);
            return 0;
        }
        for (ClientMarks.Mark mark : ClientMarks.marks()) {
            reply(context, mark.title() + "（" + mark.coordinates() + "）" + (mark.present ? "" : " 不在了"), ChatFormatting.WHITE);
            for (String fact : mark.facts) reply(context, "  " + fact, ChatFormatting.GRAY);
        }
        return ClientMarks.marks().size();
    }

    private static int missing(CommandContext<CommandSourceStack> context) {
        reply(context, "没有这个编号的标记，用 /companionmark list 查看", ChatFormatting.RED);
        return 0;
    }

    private static void reply(CommandContext<CommandSourceStack> context, String message, ChatFormatting color) {
        context.getSource().sendSystemMessage(Component.literal(message).withStyle(color));
    }
}
