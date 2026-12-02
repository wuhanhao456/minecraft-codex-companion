package io.github.wuhanhao456.wayfellow.forge.client.settings;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** Comfortable editor for long texts (persona, long-term objective). */
final class TextEditScreen extends Screen {
    private final Screen parent;
    private final SettingsField field;
    private final Runnable onDone;
    private MultiLineEditBox editor;
    private String text;

    TextEditScreen(Screen parent, SettingsField field, Runnable onDone) {
        super(Component.literal(field.label));
        this.parent = parent;
        this.field = field;
        this.onDone = onDone;
        this.text = field.currentText();
    }

    @Override
    protected void init() {
        int width = Math.min(360, this.width - 32);
        int left = (this.width - width) / 2;
        int height = Math.max(60, this.height - 110);
        editor = new MultiLineEditBox(font, left, 44, width, height, Component.literal("在这里输入…"), Component.literal(field.label));
        editor.setCharacterLimit(Math.max(1, field.maxLength));
        editor.setValue(text);
        editor.setValueListener(value -> text = value);
        addRenderableWidget(editor);
        setInitialFocus(editor);
        int buttonY = 44 + height + 10;
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> {
            field.setFromText(text);
            onDone.run();
            minecraft.setScreen(parent);
        }).bounds(this.width / 2 - 104, buttonY, 100, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> minecraft.setScreen(parent))
            .bounds(this.width / 2 + 4, buttonY, 100, 20).build());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, this.width / 2, 16, 0xFFFFFF);
        String counter = text.codePointCount(0, text.length()) + " / " + field.maxLength;
        graphics.drawCenteredString(font, field.description.isEmpty() ? counter : counter + " · " + field.description,
            this.width / 2, 30, 0xA0A0A0);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }
}
