package io.github.wuhanhao456.wayfellow.forge.client.settings;

import io.github.wuhanhao456.wayfellow.client.ClientBridgeEvents;
import io.github.wuhanhao456.wayfellow.forge.client.mark.ClientMarks;
import io.github.wuhanhao456.wayfellow.forge.client.ui.CompanionKeyRegistration;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The companion settings screen (Alt + companion key).
 *
 * <pre>
 * ┌ Wayfellow 设置 ───────────── 状态 ──── [搜索设置…] ┐
 * │ 伙伴        │ ── 分组标题 · 说明 ──────────────────── │
 * │ 行为与安全  │ • 名字 [启动器]          [ Codex    ] ↺ │
 * │ AI 与聊天   │   材料模式               [ 生存 ▸  ]    │
 * │ 人格        │   …                                     │
 * │ 自主模式    ├─────────────────────────────────────────┤
 * │ 标记        │ 说明：悬停项的说明、默认值、范围、来源   │
 * │ 服务器      │                                         │
 * │ 连接        │                                         │
 * └ [恢复本页默认] [撤销修改]        [取消] [应用] [完成] ┘
 * </pre>
 *
 * <p>Edits stay pending (marked with a yellow dot) until 应用 or 完成, and are
 * saved to wherever each value lives: the bridge config file, the client
 * preferences file, the control program, or the server (operators only).
 */
public final class CompanionSettingsScreen extends Screen {
    private static final int TOP = 30;
    private static final int ROW_HEIGHT = 22;
    private static final int HELP_HEIGHT = 46;
    private static final int BOTTOM = 28;
    private static String lastCategory = "companion";

    private record Category(String id, String title, String sourceId, Set<String> sections) {
    }

    private static final List<Category> CATEGORIES = List.of(
        new Category("companion", "伙伴", "local", Set.of("companion")),
        new Category("behavior", "行为与安全", "local", Set.of("behavior")),
        new Category("ai", "AI 与聊天", "control", Set.of("ai")),
        new Category("persona", "人格", "control", Set.of("persona")),
        new Category("autonomy", "自主模式", "control", Set.of("autonomy")),
        new Category("marks", "标记", "ui", Set.of("marks")),
        new Category("server", "服务器", "server", Set.of()),
        new Category("connection", "连接", "local", Set.of("connection"))
    );

    private final Screen parent;
    private final List<SettingsSources.Source> sources = SettingsSources.create();
    private final Map<String, List<SettingsField>> fieldsBySource = new HashMap<>();
    private String category = lastCategory;
    private String query = "";
    private EditBox search;
    private SettingsList list;
    private Button applyButton;
    private Button doneButton;
    private Button revertButton;
    private Button resetButton;
    private SettingsField helpField;
    private String helpText;
    private String status = "";
    private int statusColor = 0xA0A0A0;
    private long statusUntil;
    private boolean closeAfterSave;
    private boolean saveHadErrors;
    private boolean loaded;

    public CompanionSettingsScreen(Screen parent) {
        super(Component.literal("wu's Wayfellow 设置"));
        this.parent = parent;
        for (SettingsSources.Source source : sources) source.setListener(() -> onSourceChanged(source));
    }

    // ------------------------------------------------------------------
    // Layout
    // ------------------------------------------------------------------

    private int sidebarWidth() {
        return Math.max(76, Math.min(110, width / 5));
    }

    private int contentLeft() {
        return 8 + sidebarWidth() + 6;
    }

    @Override
    protected void init() {
        if (!loaded) {
            loaded = true;
            for (SettingsSources.Source source : sources) {
                source.load();
                refreshFields(source, Set.of());
            }
        }
        int searchWidth = Math.max(90, Math.min(170, width / 4));
        search = new EditBox(font, width - 8 - searchWidth, 7, searchWidth, 16, Component.literal("搜索设置"));
        search.setHint(Component.literal("搜索设置…").withStyle(ChatFormatting.DARK_GRAY));
        search.setValue(query);
        search.setResponder(value -> {
            if (value.equals(query)) return;
            query = value;
            rebuildList(true);
        });
        addRenderableWidget(search);

        int y = TOP;
        int sidebar = sidebarWidth();
        for (Category entry : CATEGORIES) {
            Button button = Button.builder(Component.literal(entry.title()), pressed -> selectCategory(entry.id()))
                .bounds(8, y, sidebar, 18).build();
            addRenderableWidget(button);
            y += 20;
        }

        int left = contentLeft();
        int listHeight = Math.max(ROW_HEIGHT * 2, height - TOP - HELP_HEIGHT - BOTTOM - 6);
        list = new SettingsList(minecraft, width - left - 8, listHeight, TOP, left);
        addRenderableWidget(list);

        int buttonY = height - 24;
        int buttonWidth = Math.max(50, Math.min(88, (width - 16 - 4 * 4) / 5));
        resetButton = addRenderableWidget(Button.builder(Component.literal("恢复本页默认"), pressed -> resetCategory())
            .bounds(8, buttonY, buttonWidth, 20)
            .tooltip(Tooltip.create(Component.literal("把当前页面可修改的项目改回默认值（还需要应用）"))).build());
        revertButton = addRenderableWidget(Button.builder(Component.literal("撤销修改"), pressed -> revertAll())
            .bounds(8 + buttonWidth + 4, buttonY, buttonWidth, 20)
            .tooltip(Tooltip.create(Component.literal("放弃所有还没应用的修改"))).build());
        doneButton = addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, pressed -> applyAll(true))
            .bounds(width - 8 - buttonWidth, buttonY, buttonWidth, 20).build());
        applyButton = addRenderableWidget(Button.builder(Component.literal("应用"), pressed -> applyAll(false))
            .bounds(width - 8 - buttonWidth * 2 - 4, buttonY, buttonWidth, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, pressed -> onClose())
            .bounds(width - 8 - buttonWidth * 3 - 8, buttonY, buttonWidth, 20).build());
        rebuildList(false);
        updateButtons();
    }

    private void selectCategory(String id) {
        category = id;
        lastCategory = id;
        if (!query.isEmpty()) {
            query = "";
            search.setValue("");
        }
        rebuildList(true);
    }

    // ------------------------------------------------------------------
    // Data
    // ------------------------------------------------------------------

    private SettingsSources.Source source(String id) {
        for (SettingsSources.Source source : sources) if (source.id.equals(id)) return source;
        throw new IllegalArgumentException(id);
    }

    /** Re-reads a source's fields, keeping edits that failed so the player can fix them. */
    private void refreshFields(SettingsSources.Source source, Set<String> keepPending) {
        Map<String, SettingsField> previous = new HashMap<>();
        for (SettingsField field : fieldsBySource.getOrDefault(source.id, List.of())) previous.put(field.key, field);
        List<SettingsField> fresh = SettingsField.parse(source.id, source.descriptor);
        for (SettingsField field : fresh) {
            SettingsField old = previous.get(field.key);
            if (old == null) continue;
            if (source.lastErrors.containsKey(field.key) || (keepPending.contains(field.key) && old.pending != null)) {
                field.pending = old.pending;
                if (source.lastErrors.containsKey(field.key)) {
                    field.error = source.lastErrors.get(field.key);
                    field.errorFromSave = true;
                } else {
                    field.error = old.error;
                    field.errorFromSave = old.errorFromSave;
                }
            }
        }
        fieldsBySource.put(source.id, fresh);
    }

    private void onSourceChanged(SettingsSources.Source source) {
        boolean finished = source.state == SettingsSources.State.READY || source.state == SettingsSources.State.UNAVAILABLE;
        boolean wasSave = finished && savingSources.remove(source.id);
        Map<String, JsonElement> sent = wasSave ? submitted.remove(source.id) : null;
        boolean keepAll = !wasSave || source.lastErrors.containsKey("*");
        Set<String> keep = new java.util.HashSet<>();
        for (SettingsField field : fieldsBySource.getOrDefault(source.id, List.of())) {
            if (!field.isDirty()) continue;
            // A plain (re)load keeps every edit the player has not applied yet, and so does a
            // save that failed as a whole (file not writable, disconnected, timed out), so the
            // player can retry. After a save, edits made while it was in flight are kept too.
            if (keepAll || sent == null || !java.util.Objects.equals(sent.get(field.key), field.pending)) keep.add(field.key);
        }
        refreshFields(source, keep);
        if (wasSave) {
            Map<String, String> errors = source.lastErrors;
            if (errors.isEmpty()) {
                if (savingSources.isEmpty() && !saveHadErrors) setStatus("已保存", 0x55FF55);
            } else {
                saveHadErrors = true;
                setStatus(errors.containsKey("*") ? errors.get("*") : errors.size() + " 项没有保存，见红色项目", 0xFF5555);
                closeAfterSave = false;
            }
            if (closeAfterSave && savingSources.isEmpty() && !hasDirty()) {
                closeAfterSave = false;
                minecraft.setScreen(parent);
                return;
            }
        }
        if (list != null) rebuildList(false);
        updateButtons();
    }

    private final Set<String> savingSources = new java.util.HashSet<>();
    /** The values each saving source was sent, to tell them apart from edits made while it saved. */
    private final Map<String, Map<String, JsonElement>> submitted = new HashMap<>();

    private List<SettingsField> allFields() {
        List<SettingsField> all = new ArrayList<>();
        for (SettingsSources.Source source : sources) all.addAll(fieldsBySource.getOrDefault(source.id, List.of()));
        return all;
    }

    private boolean hasDirty() {
        return allFields().stream().anyMatch(SettingsField::isDirty);
    }

    private List<SettingsField> fieldsOf(Category entry) {
        List<SettingsField> result = new ArrayList<>();
        for (SettingsField field : fieldsBySource.getOrDefault(entry.sourceId(), List.of())) {
            boolean belongs = entry.sections().isEmpty() || entry.sections().contains(field.sectionId)
                // Sections a newer control program adds land on the AI page.
                || (entry.id().equals("ai") && field.sourceId.equals("control") && !Set.of("persona", "autonomy").contains(field.sectionId));
            if (belongs) result.add(field);
        }
        return result;
    }

    private void applyAll(boolean close) {
        // Only what the player typed blocks a save; errors from the last save (e.g. "同组设置有误")
        // stay visible but the group can be sent again once the real mistake is fixed.
        List<SettingsField> invalid = allFields().stream()
            .filter(field -> field.isDirty() && field.error != null && !field.errorFromSave).toList();
        if (!invalid.isEmpty()) {
            setStatus(invalid.size() + " 项填写有误：" + invalid.get(0).label + " " + invalid.get(0).error, 0xFF5555);
            return;
        }
        Map<SettingsSources.Source, JsonObject> patches = new LinkedHashMap<>();
        for (SettingsSources.Source source : sources) {
            JsonObject patch = new JsonObject();
            Map<String, JsonElement> sent = new HashMap<>();
            for (SettingsField field : fieldsBySource.getOrDefault(source.id, List.of())) {
                if (field.isDirty() && !field.readOnly) {
                    patch.add(field.key, field.pending.deepCopy());
                    sent.put(field.key, field.pending.deepCopy());
                }
            }
            if (!patch.isEmpty()) {
                patches.put(source, patch);
                submitted.put(source.id, sent);
            }
        }
        if (patches.isEmpty()) {
            if (close) minecraft.setScreen(parent);
            else setStatus("没有需要保存的修改", 0xA0A0A0);
            return;
        }
        // Register every save first, so the screen only closes after the last one answers.
        closeAfterSave = close;
        saveHadErrors = false;
        patches.keySet().forEach(source -> savingSources.add(source.id));
        setStatus("正在保存…", 0xFFFF55);
        updateButtons();
        patches.forEach(SettingsSources.Source::apply);
    }

    private void revertAll() {
        allFields().forEach(SettingsField::revert);
        rebuildList(false);
        updateButtons();
        setStatus("已撤销未应用的修改", 0xA0A0A0);
    }

    private void resetCategory() {
        if (!query.isEmpty()) return;
        Category entry = currentCategory();
        int changed = 0;
        for (SettingsField field : fieldsOf(entry)) {
            if (field.readOnly || field.defaultValue == null || !field.differsFromDefault()) continue;
            field.set(field.defaultValue.deepCopy());
            changed++;
        }
        rebuildList(false);
        updateButtons();
        setStatus(changed == 0 ? "这一页已经都是默认值" : "已把 " + changed + " 项改回默认，点“应用”生效", 0xFFFF55);
    }

    private Category currentCategory() {
        for (Category entry : CATEGORIES) if (entry.id().equals(category)) return entry;
        return CATEGORIES.get(0);
    }

    void onEdited() {
        updateButtons();
    }

    private void updateButtons() {
        if (applyButton == null) return;
        boolean dirty = hasDirty();
        boolean saving = !savingSources.isEmpty();
        applyButton.active = dirty && !saving;
        revertButton.active = dirty && !saving;
        doneButton.active = !saving;
        resetButton.active = query.isEmpty() && !saving;
    }

    private void setStatus(String text, int color) {
        status = text;
        statusColor = color;
        statusUntil = System.currentTimeMillis() + 6_000L;
    }

    @Override
    public void tick() {
        super.tick();
        for (SettingsSources.Source source : sources) source.tick();
    }

    @Override
    public void onClose() {
        if (hasDirty()) {
            minecraft.setScreen(new ConfirmScreen(discard -> minecraft.setScreen(discard ? parent : this),
                Component.literal("放弃未保存的修改？"),
                Component.literal("有修改还没有应用。选“是”关闭并放弃这些修改。")));
            return;
        }
        minecraft.setScreen(parent);
    }

    // ------------------------------------------------------------------
    // Rows
    // ------------------------------------------------------------------

    private void rebuildList(boolean resetScroll) {
        if (list == null) return;
        double scroll = list.getScrollAmount();
        list.clear();
        if (!query.isBlank()) {
            buildSearchResults();
        } else {
            Category entry = currentCategory();
            SettingsSources.Source source = source(entry.sourceId());
            if (entry.id().equals("marks")) buildMarkRows();
            if (entry.id().equals("connection")) buildConnectionRows();
            addSourceStatus(source);
            String section = null;
            for (SettingsField field : fieldsOf(entry)) {
                if (!field.sectionId.equals(section)) {
                    section = field.sectionId;
                    list.add(new HeaderRow(field.sectionTitle, sectionDescription(source, section)));
                }
                list.add(new FieldRow(field));
            }
        }
        list.setScrollAmount(resetScroll ? 0 : scroll);
    }

    private void buildSearchResults() {
        int matches = 0;
        for (Category entry : CATEGORIES) {
            boolean header = false;
            for (SettingsField field : fieldsOf(entry)) {
                if (!field.matches(query)) continue;
                if (!header) {
                    list.add(new HeaderRow(entry.title(), ""));
                    header = true;
                }
                list.add(new FieldRow(field));
                matches++;
            }
        }
        if (matches == 0) list.add(new StatusRow("没有找到包含“" + query.trim() + "”的设置", 0xA0A0A0));
    }

    private String sectionDescription(SettingsSources.Source source, String sectionId) {
        if (source.descriptor == null || !source.descriptor.has("sections")) return "";
        for (JsonElement element : source.descriptor.getAsJsonArray("sections")) {
            JsonObject section = element.getAsJsonObject();
            if (section.has("id") && section.get("id").getAsString().equals(sectionId) && section.has("description")) {
                return section.get("description").getAsString();
            }
        }
        return "";
    }

    private void addSourceStatus(SettingsSources.Source source) {
        switch (source.state) {
            case LOADING -> list.add(new StatusRow(source.message, 0xFFFF55));
            case UNAVAILABLE -> {
                List<Button> buttons = new ArrayList<>();
                buttons.add(Button.builder(Component.literal("重试"), pressed -> {
                    source.load();
                    rebuildList(false);
                }).size(44, 18).build());
                if (source.id.equals("control")) buttons.add(dashboardButton());
                list.add(new StatusRow(source.message, 0xFF8080, buttons));
            }
            case SAVING -> list.add(new StatusRow(source.message, 0xFFFF55));
            case READY -> {
                if (source.descriptor != null && source.descriptor.has("editable") && !source.descriptor.get("editable").getAsBoolean()) {
                    list.add(new StatusRow("你可以查看这些规则，但没有修改权限（需要服务器管理员或房主）", 0xFFB060));
                }
                if (source.descriptor != null && source.descriptor.has("note")) {
                    list.add(new StatusRow(source.descriptor.get("note").getAsString(), 0x909090));
                }
            }
        }
    }

    private void buildMarkRows() {
        String key = CompanionKeyRegistration.COMPANION_KEY.getTranslatedKeyMessage().getString();
        list.add(new HeaderRow("按键", "按住 " + key + " 标记准星指向的方块或实体，再按住一次取消；Alt+" + key + " 打开本设置。"));
        list.add(new StatusRow("伙伴按键：" + key, 0xFFFFFF, List.of(Button.builder(Component.literal("修改按键"),
            pressed -> minecraft.setScreen(new KeyBindsScreen(this, minecraft.options))).size(70, 18).build())));
        List<ClientMarks.Mark> marks = ClientMarks.marks();
        list.add(new HeaderRow("当前标记（" + marks.size() + "）", marks.isEmpty()
            ? "还没有标记。标记后 AI 能看到位置和信息，你可以说“把东西放进 #1”或“去那个箱子”。"
            : "AI 能看到这些标记；“告诉 AI”会让它马上回应一句。"));
        for (ClientMarks.Mark mark : marks) list.add(new MarkRow(mark));
        if (!marks.isEmpty()) {
            list.add(new StatusRow("", 0, List.of(Button.builder(Component.literal("清除全部标记"), pressed -> {
                ClientMarks.clear(true);
                rebuildList(false);
            }).size(90, 18).build())));
        }
    }

    private void buildConnectionRows() {
        var client = ClientBridgeEvents.client();
        String state = client.isAnnounced()
            ? (client.supportsFeature("settings") ? "已连接控制程序" : "已连接控制程序（版本较旧，不能在游戏里改 AI 设置）")
            : "没有连接控制程序";
        list.add(new StatusRow(state, client.isAnnounced() ? 0x55FF55 : 0xFF8080, List.of(dashboardButton())));
    }

    private Button dashboardButton() {
        return Button.builder(Component.literal("打开控制面板"), pressed -> {
            String url = dashboardUrl(ClientBridgeEvents.client().config().serverUrl);
            if (url != null) ConfirmLinkScreen.confirmLinkNow(this, URI.create(url));
        }).size(84, 18).tooltip(Tooltip.create(Component.literal("在浏览器里打开控制程序的网页面板：AI 服务、API Key、技能、建筑等"))).build();
    }

    /** ws://host:port/bridge → http://host:port/ (wss → https). */
    static String dashboardUrl(String bridgeUrl) {
        try {
            URI uri = URI.create(bridgeUrl);
            String scheme = "wss".equalsIgnoreCase(uri.getScheme()) ? "https" : "http";
            if (uri.getHost() == null) return null;
            String host = uri.getHost().contains(":") && !uri.getHost().startsWith("[") ? "[" + uri.getHost() + "]" : uri.getHost();
            return scheme + "://" + host + (uri.getPort() > 0 ? ":" + uri.getPort() : "") + "/";
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        helpField = null;
        helpText = null;
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawString(font, title, 8, 11, 0xFFFFFF);
        // Selected category marker.
        if (query.isBlank()) {
            int index = CATEGORIES.indexOf(currentCategory());
            graphics.fill(4, TOP + index * 20 + 2, 6, TOP + index * 20 + 16, 0xFFFFFFFF);
        }
        // Source availability under the categories.
        int y = TOP + CATEGORIES.size() * 20 + 6;
        y = drawSidebarStatus(graphics, y, "控制程序", source("control"));
        drawSidebarStatus(graphics, y, "服务器", source("server"));
        if (!status.isEmpty() && System.currentTimeMillis() < statusUntil) {
            int x = 8 + font.width(title) + 12;
            int max = width - 8 - search.getWidth() - 8 - x;
            if (max > 20) graphics.drawString(font, font.plainSubstrByWidth(status, max), x, 11, statusColor);
        }
        renderHelp(graphics);
    }

    private int drawSidebarStatus(GuiGraphics graphics, int y, String label, SettingsSources.Source source) {
        String text;
        int color;
        switch (source.state) {
            case READY -> {
                boolean editable = source.descriptor == null || !source.descriptor.has("editable") || source.descriptor.get("editable").getAsBoolean();
                text = editable ? "可修改" : "只读";
                color = editable ? 0x55FF55 : 0xFFB060;
            }
            case UNAVAILABLE -> {
                text = "不可用";
                color = 0xFF8080;
            }
            default -> {
                text = "…";
                color = 0xFFFF55;
            }
        }
        if (y + font.lineHeight > height - BOTTOM - HELP_HEIGHT) return y;
        graphics.drawString(font, label + "：", 8, y, 0x909090, false);
        graphics.drawString(font, text, 8 + font.width(label + "："), y, color, false);
        return y + font.lineHeight + 2;
    }

    private void renderHelp(GuiGraphics graphics) {
        int left = contentLeft();
        int top = height - BOTTOM - HELP_HEIGHT;
        int right = width - 8;
        graphics.fill(left, top, right, top + HELP_HEIGHT - 4, 0x80000000);
        List<FormattedText> lines = new ArrayList<>();
        if (helpField != null) {
            SettingsField field = helpField;
            StringBuilder first = new StringBuilder(field.label);
            if (field.defaultValue != null && !"secret".equals(field.type)) first.append("  ·  默认 ").append(field.displayValue(field.defaultValue));
            if (field.min != null && field.max != null) first.append("  ·  范围 ").append(field.min).append("～").append(field.max);
            lines.add(FormattedText.of(first.toString(), Style.EMPTY.withColor(0xFFFFFF)));
            if (field.error != null) lines.add(FormattedText.of("⚠ " + field.error, Style.EMPTY.withColor(0xFF5555)));
            if (field.readOnly && field.readOnlyReason != null) lines.add(FormattedText.of("🔒 " + field.readOnlyReason, Style.EMPTY.withColor(0xFFB060)));
            if (!field.description.isEmpty()) lines.add(FormattedText.of(field.description, Style.EMPTY.withColor(0xC0C0C0)));
            if (field.badges.contains("启动器")) {
                lines.add(FormattedText.of("通过启动器启动时会被启动器的设置覆盖。", Style.EMPTY.withColor(0x909090)));
            }
            if (field.badges.contains("仅专用服务器")) {
                lines.add(FormattedText.of("只在专用服务器上生效。", Style.EMPTY.withColor(0x909090)));
            }
        } else if (helpText != null) {
            lines.add(FormattedText.of(helpText, Style.EMPTY.withColor(0xC0C0C0)));
        } else {
            lines.add(FormattedText.of("把鼠标移到一项上查看说明。黄点表示还没应用的修改，↺ 恢复默认值。",
                Style.EMPTY.withColor(0x909090)));
        }
        int y = top + 4;
        int maxY = top + HELP_HEIGHT - 4 - font.lineHeight;
        for (FormattedText line : lines) {
            for (FormattedCharSequence wrapped : font.split(line, right - left - 8)) {
                if (y > maxY) return;
                graphics.drawString(font, wrapped, left + 4, y, 0xFFFFFF, false);
                y += font.lineHeight + 1;
            }
        }
    }

    // ------------------------------------------------------------------
    // List widget
    // ------------------------------------------------------------------

    private final class SettingsList extends ContainerObjectSelectionList<Row> {
        SettingsList(Minecraft minecraft, int width, int height, int top, int left) {
            super(minecraft, width, height, top, ROW_HEIGHT);
            setX(left);
        }

        void clear() {
            clearEntries();
        }

        void add(Row row) {
            addEntry(row);
        }

        @Override
        public int getRowWidth() {
            return getWidth() - 14;
        }

        @Override
        public int getRowLeft() {
            return getX() + 2;
        }

        @Override
        protected int getScrollbarPosition() {
            return getX() + getWidth() - 6;
        }
    }

    private abstract static class Row extends ContainerObjectSelectionList.Entry<Row> {
        final List<AbstractWidget> widgets = new ArrayList<>();

        @Override
        public List<? extends GuiEventListener> children() {
            return widgets;
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return widgets;
        }
    }

    private final class HeaderRow extends Row {
        private final String title;
        private final String description;

        HeaderRow(String title, String description) {
            this.title = title;
            this.description = description == null ? "" : description;
        }

        @Override
        public void render(GuiGraphics graphics, int index, int top, int left, int width, int height,
                           int mouseX, int mouseY, boolean hovering, float partialTick) {
            int y = top + (height - font.lineHeight) / 2 + 1;
            graphics.drawString(font, Component.literal(title).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD), left + 2, y, 0xFFFFFF);
            int x = left + 8 + font.width(Component.literal(title).withStyle(ChatFormatting.BOLD));
            int max = left + width - x;
            if (!description.isEmpty() && max > 30) {
                String clipped = font.plainSubstrByWidth(description, max);
                graphics.drawString(font, clipped.length() < description.length() ? font.plainSubstrByWidth(description, max - font.width("…")) + "…" : clipped,
                    x, y, 0x909090, false);
                if (hovering && clipped.length() < description.length()) helpText = title + "：" + description;
            }
            graphics.fill(left, top + height - 2, left + width, top + height - 1, 0x40FFFFFF);
        }
    }

    private final class StatusRow extends Row {
        private final String text;
        private final int color;

        StatusRow(String text, int color) {
            this(text, color, List.of());
        }

        StatusRow(String text, int color, List<Button> buttons) {
            this.text = text;
            this.color = color;
            widgets.addAll(buttons);
        }

        @Override
        public void render(GuiGraphics graphics, int index, int top, int left, int width, int height,
                           int mouseX, int mouseY, boolean hovering, float partialTick) {
            int x = left + width;
            for (int i = widgets.size() - 1; i >= 0; i--) {
                AbstractWidget widget = widgets.get(i);
                x -= widget.getWidth();
                widget.setPosition(x, top + 1);
                widget.render(graphics, mouseX, mouseY, partialTick);
                x -= 4;
            }
            int max = x - left - 6;
            if (!text.isEmpty() && max > 10) {
                String clipped = font.plainSubstrByWidth(text, max);
                graphics.drawString(font, clipped, left + 6, top + (height - font.lineHeight) / 2 + 1, color, false);
                if (hovering && clipped.length() < text.length()) helpText = text;
            }
        }
    }

    private final class MarkRow extends Row {
        private final ClientMarks.Mark mark;

        MarkRow(ClientMarks.Mark mark) {
            this.mark = mark;
            widgets.add(Button.builder(Component.literal("告诉 AI"), pressed -> {
                boolean sent = ClientMarks.tellAi(mark);
                setStatus(sent ? "已把 " + mark.title() + " 告诉 AI" : "没有连接控制程序，AI 收不到", sent ? 0x55FF55 : 0xFF8080);
            }).size(52, 18).build());
            widgets.add(Button.builder(Component.literal("取消"), pressed -> {
                ClientMarks.remove(mark, true);
                rebuildList(false);
            }).size(36, 18).build());
        }

        @Override
        public void render(GuiGraphics graphics, int index, int top, int left, int width, int height,
                           int mouseX, int mouseY, boolean hovering, float partialTick) {
            int x = left + width;
            for (int i = widgets.size() - 1; i >= 0; i--) {
                AbstractWidget widget = widgets.get(i);
                x -= widget.getWidth();
                widget.setPosition(x, top + 1);
                widget.render(graphics, mouseX, mouseY, partialTick);
                x -= 4;
            }
            int textY = top + (height - font.lineHeight) / 2 + 1;
            graphics.fill(left + 4, textY, left + 10, textY + 6, mark.color);
            String text = mark.title() + "（" + mark.coordinates() + "）" + (mark.present ? "" : " 不在了")
                + (mark.facts.isEmpty() ? "" : " · " + mark.facts.get(0));
            int max = x - left - 20;
            graphics.drawString(font, font.plainSubstrByWidth(text, Math.max(10, max)), left + 14, textY, mark.present ? 0xFFFFFF : 0xA0A0A0, false);
            if (hovering) helpText = mark.title() + "（" + mark.coordinates() + "）：" + String.join("；", mark.facts);
        }
    }

    private final class FieldRow extends Row {
        private final SettingsField field;
        private final AbstractWidget editor;
        private final Button reset;
        private EditBox textBox;

        FieldRow(SettingsField field) {
            this.field = field;
            this.editor = createEditor();
            widgets.add(editor);
            if ("text".equals(field.type) && !field.readOnly) {
                Button more = Button.builder(Component.literal("…"), pressed ->
                    minecraft.setScreen(new TextEditScreen(CompanionSettingsScreen.this, field, CompanionSettingsScreen.this::onEdited)))
                    .size(20, 18).tooltip(Tooltip.create(Component.literal("在大编辑框里修改"))).build();
                widgets.add(more);
            }
            reset = Button.builder(Component.literal("↺"), pressed -> {
                if (field.defaultValue == null) return;
                field.set(field.defaultValue.deepCopy());
                rebuildList(false);
                onEdited();
            }).size(18, 18).tooltip(Tooltip.create(Component.literal("恢复默认值"))).build();
            widgets.add(reset);
        }

        private AbstractWidget createEditor() {
            AbstractWidget widget;
            switch (field.type) {
                case "bool" -> widget = CycleButton.onOffBuilder(field.currentBool()).displayOnlyValue()
                    .create(0, 0, 100, 18, Component.literal(field.label), (button, value) -> {
                        field.set(new JsonPrimitive(value));
                        onEdited();
                    });
                case "enum" -> {
                    List<SettingsField.Option> options = field.options.isEmpty() ? List.of(field.currentOption()) : field.options;
                    widget = CycleButton.<SettingsField.Option>builder(option -> Component.literal(option.label()))
                        .withValues(options)
                        .withInitialValue(field.currentOption())
                        .displayOnlyValue()
                        .create(0, 0, 100, 18, Component.literal(field.label), (button, value) -> {
                            field.set(new JsonPrimitive(value.value()));
                            onEdited();
                        });
                }
                default -> {
                    EditBox box = new EditBox(font, 0, 0, 100, 16, Component.literal(field.label));
                    box.setMaxLength(Math.max(16, "list".equals(field.type) ? 4000 : field.maxLength + 8));
                    if ("secret".equals(field.type)) {
                        box.setFormatter((text, offset) -> FormattedCharSequence.forward("•".repeat(text.length()), Style.EMPTY));
                        box.setHint(Component.literal(field.badges.contains("已设置") ? "已设置，输入新值替换" : "未设置").withStyle(ChatFormatting.DARK_GRAY));
                        box.setValue(field.pending == null ? "" : field.currentText());
                    } else {
                        box.setValue(field.currentText());
                        box.moveCursorToStart(false);
                    }
                    if ("int".equals(field.type)) box.setFilter(text -> text.matches("-?\\d{0,9}"));
                    box.setResponder(text -> {
                        if ("secret".equals(field.type) && text.isEmpty()) field.revert();
                        else field.setFromText(text);
                        onEdited();
                    });
                    box.setEditable(!field.readOnly);
                    textBox = box;
                    widget = box;
                }
            }
            if (field.readOnly) {
                widget.active = false;
                if (field.readOnlyReason != null) widget.setTooltip(Tooltip.create(Component.literal(field.readOnlyReason)));
            }
            return widget;
        }

        @Override
        public void render(GuiGraphics graphics, int index, int top, int left, int width, int height,
                           int mouseX, int mouseY, boolean hovering, float partialTick) {
            if (hovering || isFocused()) helpField = field;
            int editorWidth = Math.max(80, Math.min(170, (int) (width * 0.45F)));
            int right = left + width - 20;
            reset.setPosition(left + width - 18, top + 1);
            reset.visible = !field.readOnly && field.defaultValue != null && field.differsFromDefault();
            int x = right - editorWidth;
            if (widgets.size() == 3) {
                AbstractWidget more = widgets.get(1);
                more.setPosition(right - 20, top + 1);
                editorWidth -= 22;
            }
            editor.setWidth(editorWidth);
            editor.setPosition(x, top + (editor instanceof EditBox ? 2 : 1));
            if (textBox != null) textBox.setTextColor(field.error != null ? 0xFF5555 : (field.readOnly ? 0x909090 : 0xE0E0E0));
            for (AbstractWidget widget : widgets) widget.render(graphics, mouseX, mouseY, partialTick);

            int labelColor = field.error != null ? 0xFF5555 : field.isDirty() ? 0xFFFF55 : field.readOnly ? 0xA0A0A0 : 0xFFFFFF;
            String prefix = field.isDirty() ? "• " : "  ";
            StringBuilder label = new StringBuilder(prefix).append(field.label);
            for (String badge : field.badges) if (!badge.equals("已设置")) label.append(" [").append(badge).append("]");
            int max = x - left - 8;
            String text = font.plainSubstrByWidth(label.toString(), Math.max(10, max));
            int y = top + (height - font.lineHeight) / 2 + 1;
            graphics.drawString(font, text, left + 2, y, labelColor, false);
        }
    }
}
