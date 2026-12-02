package cn.codex.minecraftbridge.forge.client.settings;

import cn.codex.minecraftbridge.client.BridgeConfig;
import cn.codex.minecraftbridge.client.ClientBridgeEvents;
import cn.codex.minecraftbridge.forge.CodexNetwork;
import cn.codex.minecraftbridge.forge.client.model.ClientModelLibrary;
import cn.codex.minecraftbridge.forge.client.ui.ClientUiConfig;
import cn.codex.minecraftbridge.forge.settings.SettingsSchema;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Where the settings screen's values come from and go to:
 * <ul>
 *   <li>{@code local}: config/minecraft-codex-companion.json (companion, behaviour, connection)</li>
 *   <li>{@code ui}: config/minecraft-codex-companion-client.json (key and marks)</li>
 *   <li>{@code control}: the control program (AI, persona, autonomy), over the bridge</li>
 *   <li>{@code server}: the server rules, over the mod's network channel, permission-checked there</li>
 * </ul>
 */
public final class SettingsSources {
    private static final long TIMEOUT_MILLIS = 6_000L;
    private static final String LAUNCHER = "启动器";
    private static final String RESTART = "重启生效";
    private static final String LAUNCHER_NOTE = "通过启动器启动游戏时，这一项会被启动器里的设置覆盖；想长期修改请同时改启动器。";
    private static final Map<String, Consumer<JsonObject>> PENDING_CONTROL = new HashMap<>();
    private static final Map<String, Consumer<JsonObject>> PENDING_SERVER = new HashMap<>();
    private static long requestCounter;

    private SettingsSources() {
    }

    public enum State { LOADING, READY, UNAVAILABLE, SAVING }

    public abstract static class Source {
        public final String id;
        public State state = State.LOADING;
        public String message = "正在读取…";
        public JsonObject descriptor;
        public Map<String, String> lastErrors = Map.of();
        Runnable listener = () -> { };
        long waitingSince;

        Source(String id) {
            this.id = id;
        }

        public void setListener(Runnable listener) {
            this.listener = listener == null ? () -> { } : listener;
        }

        public abstract void load();

        public abstract void apply(JsonObject patch);

        public void tick() {
            if ((state == State.LOADING || state == State.SAVING) && waitingSince > 0
                && System.currentTimeMillis() - waitingSince > TIMEOUT_MILLIS) {
                boolean saving = state == State.SAVING;
                state = descriptor == null ? State.UNAVAILABLE : State.READY;
                message = saving ? "保存超时，修改可能没有生效" : "读取超时";
                waitingSince = 0;
                lastErrors = saving ? Map.of("*", message) : Map.of();
                listener.run();
            }
        }

        void finish(JsonObject newDescriptor, Map<String, String> errors) {
            if (newDescriptor != null) descriptor = newDescriptor;
            lastErrors = errors == null ? Map.of() : errors;
            state = descriptor == null ? State.UNAVAILABLE : State.READY;
            waitingSince = 0;
            listener.run();
        }

        void fail(String reason) {
            message = reason;
            state = descriptor == null ? State.UNAVAILABLE : State.READY;
            lastErrors = descriptor == null ? Map.of() : Map.of("*", reason);
            waitingSince = 0;
            listener.run();
        }
    }

    public static List<Source> create() {
        return List.of(new LocalSource(), new UiSource(), new ControlSource(), new ServerSource());
    }

    // ------------------------------------------------------------------
    // Local bridge config
    // ------------------------------------------------------------------

    static final class LocalSource extends Source {
        LocalSource() {
            super("local");
        }

        private static BridgeConfig config() {
            return ClientBridgeEvents.client().config();
        }

        @Override
        public void load() {
            finish(describe(config()), null);
        }

        static JsonObject describe(BridgeConfig config) {
            BridgeConfig defaults = new BridgeConfig();
            SettingsSchema.Descriptor descriptor = SettingsSchema.descriptor("local", true)
                .note("保存在 config/minecraft-codex-companion.json，只影响你自己的伙伴。");

            SettingsSchema.Section companion = descriptor.section("companion", "伙伴", "名字、外观和日常习惯。服务器可能会限制其中一些选项。");
            launcher(companion.string("name", "伙伴名字", config.name, defaults.name, 32)
                .describe("伙伴在聊天里和头顶显示的名字。"));
            companion.choice("npcMaterialMode", "材料模式", config.npcMaterialMode, defaults.npcMaterialMode,
                    SettingsSchema.options("survival", "生存：自己收集材料", "owner", "跟随你的游戏模式", "creative", "创造：材料不消耗"))
                .describe("伙伴干活用的材料从哪来。服务器上只有被允许的玩家才能用创造材料，否则按生存运行。");
            companion.integer("npcFoodReserveCount", "常备口粮（份）", config.npcFoodReserveCount, defaults.npcFoodReserveCount, 0, 64)
                .describe("伙伴背包里保持多少份安全食物，不够时会自己去补。0 表示关闭。");
            Map<String, String> models = new LinkedHashMap<>();
            models.put("", "默认外观");
            for (String model : ClientModelLibrary.available()) models.put(model, model);
            if (!config.npcModel.isEmpty() && !models.containsKey(config.npcModel)) models.put(config.npcModel, config.npcModel + "（找不到）");
            companion.choice("npcModel", "人物模型", config.npcModel, "", models)
                .describe("基岩版或 YSM 模型（文件夹或 .zip）放在 " + ClientModelLibrary.LIBRARY.toString().replace('\\', '/')
                    + "，放好后重新打开设置即可选择。其他玩家也会看到。");
            launcher(companion.string("npcSkinPath", "皮肤文件", config.npcSkinPath, defaults.npcSkinPath, 260)
                .describe("没有使用人物模型时伙伴用的皮肤图片路径。"));
            companion.bool("npcAutoSpawn", "进入世界时自动召唤", config.npcAutoSpawn, defaults.npcAutoSpawn)
                .describe("重启游戏后生效。").badge(RESTART);
            companion.integer("npcRecallDistance", "召回距离（格）", config.npcRecallDistance, defaults.npcRecallDistance, 16, 256)
                .describe("伙伴离你超过这个距离且没有任务时，会被召回到你身边。");
            companion.integer("npcRecoveryTicks", "脱困等待（tick）", config.npcRecoveryTicks, defaults.npcRecoveryTicks, 40, 1200)
                .describe("伙伴卡住多久后自动脱困（20 tick = 1 秒）。");

            SettingsSchema.Section behavior = descriptor.section("behavior", "行为与安全",
                "伙伴能做什么、能看多远。单人和局域网世界里由房主的设置决定，保存后几秒内生效；专用服务器上以服务器自己的配置为准。");
            launcher(behavior.bool("allowPvp", "允许攻击玩家", config.allowPvp, defaults.allowPvp)
                .describe("关闭时伙伴不会攻击任何玩家。"));
            launcher(behavior.bool("allowBreakingContainers", "允许破坏容器", config.allowBreakingContainers, defaults.allowBreakingContainers)
                .describe("关闭时伙伴不会挖掉箱子、熔炉等装有东西的方块。"));
            launcher(behavior.list("hostileEntityAllowlist", "额外视为敌对的生物", config.hostileEntityAllowlist)
                .describe("实体 ID，用逗号分隔，例如 minecraft:wolf。伙伴会把它们当作敌人。"));
            launcher(behavior.integer("observeRadius", "观察半径（格）", config.observeRadius, defaults.observeRadius, 8, 96)
                .describe("报告给 AI 的附近实体范围。越大 AI 知道得越多，消息也越大。"));
            launcher(behavior.integer("snapshotIntervalTicks", "状态上报间隔（tick）", config.snapshotIntervalTicks, defaults.snapshotIntervalTicks, 2, 200)
                .describe("多久把一次实时状态发给控制程序。"));
            behavior.bool("keepSingleplayerRunningInBackground", "切到后台时不暂停", config.keepSingleplayerRunningInBackground,
                    defaults.keepSingleplayerRunningInBackground)
                .describe("单人游戏切出窗口时继续运行，伙伴的任务不会中断。");

            SettingsSchema.Section connection = descriptor.section("connection", "连接", "怎样连接控制程序（AI 和 MCP 所在的程序）。");
            launcher(connection.string("serverUrl", "控制程序地址", config.serverUrl, defaults.serverUrl, 256)
                .describe("WebSocket 地址，以 /bridge 结尾。本机默认 ws://127.0.0.1:8765/bridge。"));
            launcher(connection.secret("token", "桥接令牌", config.token != null && !config.token.isEmpty())
                .describe("控制程序 bridge-token.txt 里的令牌，至少 16 位。不会显示已保存的值，留空表示不修改。"));
            connection.string("companionId", "伙伴 ID", config.companionId, defaults.companionId, 64)
                .readOnly("由启动器分配，改了会让控制程序认不出这个伙伴")
                .describe("控制程序用来区分伙伴的 ID。");
            launcher(connection.string("ownerName", "主人玩家名", config.ownerName, "", 64)
                .describe("单人和局域网世界里只有这个玩家能拥有伙伴；留空表示不限制。"));
            launcher(connection.bool("autoReconnect", "断线自动重连", config.autoReconnect, defaults.autoReconnect));
            return descriptor.toJson();
        }

        private static void launcher(SettingsSchema.Field field) {
            field.badge(LAUNCHER);
        }

        @Override
        public void apply(JsonObject patch) {
            Map<String, String> errors = new LinkedHashMap<>();
            JsonObject changes = new JsonObject();
            boolean modelChanged = false;
            boolean skinChanged = false;
            for (Map.Entry<String, JsonElement> entry : patch.entrySet()) {
                String key = entry.getKey();
                JsonElement value = entry.getValue();
                try {
                    switch (key) {
                        case "name" -> {
                            String name = SettingsSchema.readString(value, 32).trim();
                            if (name.isEmpty()) throw new SettingsSchema.InvalidValue("名字不能为空");
                            changes.addProperty(key, name);
                        }
                        case "npcMaterialMode" -> changes.addProperty(key, SettingsSchema.readChoice(value, List.of("survival", "owner", "creative")));
                        case "npcFoodReserveCount" -> changes.addProperty(key, SettingsSchema.readInt(value, 0, 64));
                        case "npcModel" -> {
                            String model = SettingsSchema.readString(value, 128).trim();
                            if (!model.isEmpty() && ClientModelLibrary.resolve(model) == null) throw new SettingsSchema.InvalidValue("找不到这个模型");
                            changes.addProperty(key, model);
                            modelChanged = true;
                        }
                        case "npcSkinPath" -> {
                            changes.addProperty(key, SettingsSchema.readString(value, 260).trim());
                            skinChanged = true;
                        }
                        case "npcAutoSpawn", "allowPvp", "allowBreakingContainers", "keepSingleplayerRunningInBackground", "autoReconnect" ->
                            changes.addProperty(key, SettingsSchema.readBool(value));
                        case "npcRecallDistance" -> changes.addProperty(key, SettingsSchema.readInt(value, 16, 256));
                        case "npcRecoveryTicks" -> changes.addProperty(key, SettingsSchema.readInt(value, 40, 1200));
                        case "hostileEntityAllowlist" -> {
                            com.google.gson.JsonArray array = new com.google.gson.JsonArray();
                            for (String id : SettingsSchema.readList(value, 128, 128)) {
                                if (!id.matches("[a-z0-9_.-]+:[a-z0-9/._-]+")) throw new SettingsSchema.InvalidValue("“" + id + "” 不是实体 ID");
                                array.add(id);
                            }
                            changes.add(key, array);
                        }
                        case "observeRadius" -> changes.addProperty(key, SettingsSchema.readInt(value, 8, 96));
                        case "snapshotIntervalTicks" -> changes.addProperty(key, SettingsSchema.readInt(value, 2, 200));
                        case "serverUrl" -> {
                            String url = SettingsSchema.readString(value, 256).trim();
                            if (!url.matches("(?i)wss?://[^\\s/?#]+/bridge")) throw new SettingsSchema.InvalidValue("应形如 ws://主机:端口/bridge");
                            changes.addProperty(key, url);
                        }
                        case "token" -> {
                            String token = SettingsSchema.readString(value, 512).trim();
                            if (token.isEmpty()) continue;
                            if (token.length() < 16) throw new SettingsSchema.InvalidValue("令牌至少 16 位");
                            changes.addProperty(key, token);
                        }
                        case "ownerName" -> changes.addProperty(key, SettingsSchema.readString(value, 64).trim());
                        default -> throw new SettingsSchema.InvalidValue("不能在这里修改");
                    }
                } catch (SettingsSchema.InvalidValue error) {
                    errors.put(key, error.getMessage());
                }
            }
            if (!changes.isEmpty()) {
                if (!config().saveFields(changes)) {
                    errors.put("*", "保存失败，请检查 config/minecraft-codex-companion.json 是否可写");
                } else {
                    ClientBridgeEvents.reloadConfigNow();
                    if (modelChanged) ClientModelLibrary.reloadSelection();
                    if (skinChanged) cn.codex.minecraftbridge.forge.client.CodexNpcRenderer.requestSkinReload();
                }
            }
            finish(describe(config()), errors);
        }
    }

    // ------------------------------------------------------------------
    // Client UI preferences
    // ------------------------------------------------------------------

    static final class UiSource extends Source {
        UiSource() {
            super("ui");
        }

        @Override
        public void load() {
            finish(describe(ClientUiConfig.get()), null);
        }

        static JsonObject describe(ClientUiConfig config) {
            ClientUiConfig defaults = new ClientUiConfig();
            SettingsSchema.Descriptor descriptor = SettingsSchema.descriptor("ui", true)
                .note("保存在 config/minecraft-codex-companion-client.json，只在这台电脑上生效。");
            SettingsSchema.Section marks = descriptor.section("marks", "标记设置", "按住伙伴按键标记方块或实体，把位置和信息告诉 AI。");
            marks.integer("markHoldMillis", "按住多久算标记（毫秒）", config.markHoldMillis, defaults.markHoldMillis, 100, 2000)
                .describe("按住时准星下方的进度条走满就会标记，提前松开不会标记。");
            marks.integer("markRange", "标记距离（格）", config.markRange, defaults.markRange, 8, 256)
                .describe("准星能标记多远的目标。服务器另有详细信息的距离上限。");
            marks.integer("maxMarks", "最多保留几个标记", config.maxMarks, defaults.maxMarks, 1, 16)
                .describe("超过时最早的标记会被移除。");
            marks.choice("markNotifyAi", "标记后告诉 AI", config.markNotifyAi, defaults.markNotifyAi,
                    SettingsSchema.options("off", "只作参考：你下次说话时 AI 能看到", "always", "立刻告诉 AI，让它回应一句"))
                .describe("不论选哪项，AI 随时都能在状态和工具里看到全部标记；说“这个”“#2”时它就知道你指什么。立刻告诉需要开启自由聊天。");
            marks.integer("markExpireMinutes", "标记自动消失（分钟）", config.markExpireMinutes, defaults.markExpireMinutes, 0, 1440)
                .describe("0 表示一直保留，直到你取消或退出世界。");
            marks.bool("showMarkLabels", "在世界里显示编号和名字", config.showMarkLabels, defaults.showMarkLabels);
            marks.bool("labelsThroughWalls", "名字穿墙可见", config.labelsThroughWalls, defaults.labelsThroughWalls);
            marks.choice("markListHud", "屏幕上的标记列表", config.markListHud, defaults.markListHud,
                SettingsSchema.options("top-left", "左上角", "top-right", "右上角", "off", "不显示"));
            marks.bool("markSounds", "标记音效", config.markSounds, defaults.markSounds);
            marks.bool("markFluids", "可以标记水和岩浆", config.markFluids, defaults.markFluids)
                .describe("开启后准星会停在水面、岩浆面上，而不是穿过去。");
            return descriptor.toJson();
        }

        @Override
        public void apply(JsonObject patch) {
            ClientUiConfig next = ClientUiConfig.get().copy();
            Map<String, String> errors = new LinkedHashMap<>();
            int applied = 0;
            for (Map.Entry<String, JsonElement> entry : patch.entrySet()) {
                JsonElement value = entry.getValue();
                try {
                    switch (entry.getKey()) {
                        case "markHoldMillis" -> next.markHoldMillis = SettingsSchema.readInt(value, 100, 2000);
                        case "markRange" -> next.markRange = SettingsSchema.readInt(value, 8, 256);
                        case "maxMarks" -> next.maxMarks = SettingsSchema.readInt(value, 1, 16);
                        case "markNotifyAi" -> next.markNotifyAi = SettingsSchema.readChoice(value, ClientUiConfig.NOTIFY_VALUES);
                        case "markExpireMinutes" -> next.markExpireMinutes = SettingsSchema.readInt(value, 0, 1440);
                        case "showMarkLabels" -> next.showMarkLabels = SettingsSchema.readBool(value);
                        case "labelsThroughWalls" -> next.labelsThroughWalls = SettingsSchema.readBool(value);
                        case "markListHud" -> next.markListHud = SettingsSchema.readChoice(value, ClientUiConfig.HUD_VALUES);
                        case "markSounds" -> next.markSounds = SettingsSchema.readBool(value);
                        case "markFluids" -> next.markFluids = SettingsSchema.readBool(value);
                        default -> throw new SettingsSchema.InvalidValue("未知设置项");
                    }
                    applied++;
                } catch (SettingsSchema.InvalidValue error) {
                    errors.put(entry.getKey(), error.getMessage());
                }
            }
            if (applied > 0 && !ClientUiConfig.install(next)) errors.put("*", "保存失败，请检查 config 文件夹是否可写");
            finish(describe(ClientUiConfig.get()), errors);
        }
    }

    // ------------------------------------------------------------------
    // Control program (over the bridge)
    // ------------------------------------------------------------------

    static final class ControlSource extends Source {
        ControlSource() {
            super("control");
        }

        @Override
        public void load() {
            send("get", null);
        }

        @Override
        public void apply(JsonObject patch) {
            send("set", patch);
        }

        private void send(String action, JsonObject patch) {
            var client = ClientBridgeEvents.client();
            if (!client.supportsFeature("settings")) {
                fail(client.isAnnounced()
                    ? "控制程序版本较旧，不支持在游戏里修改 AI 设置；请更新控制程序或使用控制面板"
                    : "没有连接到控制程序。启动控制程序并连接后，重新打开设置即可修改 AI 设置");
                return;
            }
            String requestId = "s" + (++requestCounter);
            JsonObject body = new JsonObject();
            body.addProperty("requestId", requestId);
            body.addProperty("action", action);
            if (patch != null) body.add("patch", patch);
            state = patch == null ? State.LOADING : State.SAVING;
            message = patch == null ? "正在读取…" : "正在保存…";
            waitingSince = System.currentTimeMillis();
            PENDING_CONTROL.put(requestId, this::accept);
            if (!client.sendExtension("settings", "settings-request", body)) {
                PENDING_CONTROL.remove(requestId);
                fail("发送失败：控制程序连接已断开");
            }
            listener.run();
        }

        private void accept(JsonObject response) {
            boolean ok = response.has("ok") && response.get("ok").getAsBoolean();
            JsonObject newDescriptor = response.has("descriptor") && response.get("descriptor").isJsonObject()
                ? response.getAsJsonObject("descriptor") : null;
            Map<String, String> errors = readErrors(response);
            if (!ok && errors.isEmpty()) errors.put("*", response.has("message") ? response.get("message").getAsString() : "控制程序拒绝了请求");
            if (newDescriptor == null && descriptor == null) {
                fail(errors.getOrDefault("*", "控制程序没有返回设置"));
                return;
            }
            finish(newDescriptor, errors);
        }
    }

    /** Answer from the control program to a settings request. */
    public static void acceptControlResponse(JsonObject command) {
        if (!command.has("requestId")) return;
        Consumer<JsonObject> callback = PENDING_CONTROL.remove(command.get("requestId").getAsString());
        if (callback != null) callback.accept(command);
    }

    // ------------------------------------------------------------------
    // Server rules (over the mod channel)
    // ------------------------------------------------------------------

    static final class ServerSource extends Source {
        ServerSource() {
            super("server");
        }

        @Override
        public void load() {
            send("server-settings-get", null);
        }

        @Override
        public void apply(JsonObject patch) {
            send("server-settings-set", patch);
        }

        private void send(String kind, JsonObject patch) {
            if (net.minecraft.client.Minecraft.getInstance().getConnection() == null) {
                fail("进入世界或服务器后才能查看和修改服务器规则");
                return;
            }
            String requestId = "v" + (++requestCounter);
            JsonObject body = new JsonObject();
            body.addProperty("requestId", requestId);
            if (patch != null) body.add("patch", patch);
            state = patch == null ? State.LOADING : State.SAVING;
            message = patch == null ? "正在读取…" : "正在保存…";
            waitingSince = System.currentTimeMillis();
            PENDING_SERVER.put(requestId, response -> finish(
                response.has("descriptor") && response.get("descriptor").isJsonObject() ? response.getAsJsonObject("descriptor") : null,
                readErrors(response)));
            try {
                CodexNetwork.sendToServer(kind, body);
            } catch (RuntimeException error) {
                PENDING_SERVER.remove(requestId);
                fail("这个服务器没有安装伙伴模组（或版本过旧），无法读取服务器规则");
                return;
            }
            listener.run();
        }
    }

    /** Server answer with the rules descriptor (after a get or a set). */
    public static void acceptServerResponse(JsonObject payload) {
        if (!payload.has("requestId")) return;
        Consumer<JsonObject> callback = PENDING_SERVER.remove(payload.get("requestId").getAsString());
        if (callback != null) callback.accept(payload);
    }

    private static Map<String, String> readErrors(JsonObject response) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (response.has("errors") && response.get("errors").isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : response.getAsJsonObject("errors").entrySet()) {
                errors.put(entry.getKey(), entry.getValue().isJsonPrimitive() ? entry.getValue().getAsString() : "无效");
            }
        }
        return errors;
    }
}
