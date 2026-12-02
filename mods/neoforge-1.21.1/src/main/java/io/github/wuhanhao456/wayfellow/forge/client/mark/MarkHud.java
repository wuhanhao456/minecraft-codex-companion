package io.github.wuhanhao456.wayfellow.forge.client.mark;

import io.github.wuhanhao456.wayfellow.forge.client.ui.ClientUiConfig;
import io.github.wuhanhao456.wayfellow.forge.client.ui.CompanionKeyEvents;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * Screen overlay for marks: while the key is held, the target's name above
 * the crosshair and a bar below it that fills until the mark is placed; and a
 * small list of current marks in a corner.
 */
public final class MarkHud {
    private static final int LIST_MAX_WIDTH = 170;

    private MarkHud() {
    }

    public static void render(GuiGraphics graphics, DeltaTracker delta) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.options.hideGui) return;
        Font font = minecraft.font;
        renderHold(minecraft, graphics, font);
        renderList(minecraft, graphics, font);
    }

    private static void renderHold(Minecraft minecraft, GuiGraphics graphics, Font font) {
        float progress = CompanionKeyEvents.holdProgress();
        if (progress < 0 || CompanionKeyEvents.holdFinished()) return;
        int centerX = graphics.guiWidth() / 2;
        int centerY = graphics.guiHeight() / 2;
        HitResult target = MarkRenderer.preview();
        String text;
        int color = 0xFFFFFFFF;
        if (target == null) {
            text = "没有可标记的目标";
            color = 0xFFAAAAAA;
        } else {
            ClientMarks.Mark existing = ClientMarks.find(minecraft, target);
            String name = targetName(minecraft, target);
            text = existing != null ? "取消标记 " + existing.title() : "标记：" + name;
            if (existing != null) color = 0xFFFFE082;
        }
        graphics.drawCenteredString(font, text, centerX, centerY - 20, color);
        int width = 40;
        int left = centerX - width / 2;
        int top = centerY + 10;
        graphics.fill(left - 1, top - 1, left + width + 1, top + 3, 0x90000000);
        graphics.fill(left, top, left + Math.round(width * progress), top + 2, target == null ? 0xFF888888 : 0xFFFFFFFF);
    }

    private static String targetName(Minecraft minecraft, HitResult target) {
        if (target instanceof EntityHitResult entityHit) return entityHit.getEntity().getDisplayName().getString();
        if (target instanceof BlockHitResult blockHit && minecraft.level != null) {
            var state = minecraft.level.getBlockState(blockHit.getBlockPos());
            String name = state.getBlock().getName().getString();
            return name.isBlank() ? BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString() : name;
        }
        return "";
    }

    private static void renderList(Minecraft minecraft, GuiGraphics graphics, Font font) {
        ClientUiConfig config = ClientUiConfig.get();
        if ("off".equals(config.markListHud) || ClientMarks.marks().isEmpty()) return;
        if (minecraft.getDebugOverlay().showDebugScreen()) return;
        boolean right = "top-right".equals(config.markListHud);
        String dimension = minecraft.level == null ? "" : minecraft.level.dimension().location().toString();
        int y = 4;
        int lineHeight = font.lineHeight + 2;
        for (ClientMarks.Mark mark : ClientMarks.marks()) {
            String distance = mark.dimension.equals(dimension)
                ? Math.round(minecraft.player.position().distanceTo(mark.position)) + "m"
                : "其他维度";
            String text = mark.title() + " · " + distance + (mark.present ? "" : " · 不在了");
            if (font.width(text) > LIST_MAX_WIDTH) text = font.plainSubstrByWidth(text, LIST_MAX_WIDTH - font.width("…")) + "…";
            int width = font.width(text) + 10;
            int x = right ? graphics.guiWidth() - width - 4 : 4;
            graphics.fill(x - 2, y - 1, x + width, y + lineHeight - 1, 0x60000000);
            graphics.fill(x, y + 1, x + 5, y + 6, mark.color);
            graphics.drawString(font, text, x + 8, y, mark.present ? 0xFFFFFFFF : 0xFFAAAAAA, false);
            y += lineHeight;
        }
    }
}
