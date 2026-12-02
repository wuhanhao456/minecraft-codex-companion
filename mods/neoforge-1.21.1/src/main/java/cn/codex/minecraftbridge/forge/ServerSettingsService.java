package cn.codex.minecraftbridge.forge;

import cn.codex.minecraftbridge.forge.settings.SettingsSchema;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * The server rules ({@code config/minecraft-codex-companion-server.json}) as a
 * settings descriptor for the in-game settings screen, and applying edits.
 *
 * <p>Who may edit: on a dedicated server only operators (permission level 2);
 * in a single-player or LAN world the host, plus operators. Everyone else sees
 * the rules read-only, so players know what the server allows.
 */
public final class ServerSettingsService {
    static final String DEDICATED_ONLY = "仅专用服务器";
    private static final List<String> ROLE_VALUES = List.of("all", "ops", "never");
    private static final int MIB = 1024 * 1024;

    private ServerSettingsService() {
    }

    public static boolean mayEdit(boolean operator, boolean host, boolean dedicated) {
        return operator || (!dedicated && host);
    }

    public static JsonObject describe(CompanionServerPolicy policy, boolean editable, boolean dedicated) {
        CompanionServerPolicy defaults = new CompanionServerPolicy();
        defaults.normalize();
        String reason = editable ? null : (dedicated ? "只有服务器管理员（OP）可以修改" : "只有房主可以修改");
        SettingsSchema.Descriptor descriptor = SettingsSchema.descriptor("server", editable)
            .note(dedicated
                ? "这些规则保存在服务器的 config/minecraft-codex-companion-server.json，对所有玩家生效。"
                : "单人和局域网世界里，标有“仅专用服务器”的规则不生效，可以先在这里配好再上传到服务器；标记相关规则在任何世界都生效。");

        SettingsSchema.Section members = descriptor.section("members", "成员与任务", "谁能拥有伙伴、能同时有几个，以及任务节奏。");
        dedicatedOnly(members.list("allowedPlayers", "允许拥有伙伴的玩家", policy.allowedPlayers)
            .describe("用逗号分隔的玩家名。留空表示所有玩家都可以。"), dedicated, reason);
        dedicatedOnly(members.integer("maxCompanions", "伙伴数量上限", policy.maxCompanions, defaults.maxCompanions, 0, 256)
            .describe("服务器上同时存在的伙伴数，0 表示不限制。"), dedicated, reason);
        dedicatedOnly(members.integer("taskCooldownTicks", "任务冷却（tick）", policy.taskCooldownTicks, defaults.taskCooldownTicks, 0, 1200)
            .describe("同一玩家两次开始任务之间至少间隔多少 tick（20 tick = 1 秒）。"), dedicated, reason);
        dedicatedOnly(members.choice("creativeMaterials", "谁能用创造模式材料", policy.creativeMaterials, defaults.creativeMaterials,
                SettingsSchema.options("ops", "仅管理员", "never", "任何人都不行", "all", "所有玩家"))
            .describe("伙伴使用创造模式材料（不消耗、凭空取得）的权限。"), dedicated, reason);
        dedicatedOnly(members.integer("speechBroadcastRadius", "伙伴说话可见范围", policy.speechBroadcastRadius, defaults.speechBroadcastRadius, 0, 128)
            .describe("其他玩家在伙伴这么多格内能看到它说的话；0 表示只有主人看得到。"), dedicated, reason);
        dedicatedOnly(members.bool("forceLoadTaskChunks", "工作时强制加载区块", policy.forceLoadTaskChunks, defaults.forceLoadTaskChunks)
            .describe("伙伴干活时保持所在区块加载，主人走远也不会停下。"), dedicated, reason);
        members.choice("offlineOwnerIdentity", "主人离线时伙伴的身份", policy.offlineOwnerIdentity, defaults.offlineOwnerIdentity,
                SettingsSchema.options("owner", "沿用主人身份", "companion", "用伙伴自己的身份"))
            .describe("沿用主人身份时，领地模组（FTB Chunks、Open Parties and Claims）按主人的队伍权限对待伙伴。")
            .readOnlyIf(reason != null, reason);
        dedicatedOnly(members.bool("liveFixturesRequireOp", "实机测试动作需要管理员", policy.liveFixturesRequireOp, defaults.liveFixturesRequireOp)
            .describe("实机测试会执行命令，建议保持开启。"), dedicated, reason);

        SettingsSchema.Section magic = descriptor.section("magic", "魔法模组", "铁魔法、新生魔艺的施法限制。");
        magic.bool("allowSpellcasting", "允许伙伴施法", policy.allowSpellcasting, defaults.allowSpellcasting)
            .readOnlyIf(reason != null, reason);
        magic.bool("allowBlockAlteringSpells", "允许改变方块的法术", policy.allowBlockAlteringSpells, defaults.allowBlockAlteringSpells)
            .describe("会破坏、放置或改变方块的法术（如传送门、地形法术）。")
            .readOnlyIf(reason != null, reason);
        magic.integer("maxSpellLevel", "最高法术等级", policy.maxSpellLevel, defaults.maxSpellLevel, 0, 100)
            .describe("0 表示不限制。")
            .readOnlyIf(reason != null, reason);
        magic.list("spellBlacklist", "禁止的法术", policy.spellBlacklist)
            .describe("法术 ID（如 irons_spellbooks:teleport）或新生魔艺符文 ID，用逗号分隔。")
            .readOnlyIf(reason != null, reason);
        magic.list("blockAlteringSpells", "额外算作改变方块的法术", policy.blockAlteringSpells)
            .describe("法术 ID 或 “命名空间:*”。")
            .readOnlyIf(reason != null, reason);
        magic.list("trustedSpells", "确认无害的法术", policy.trustedSpells)
            .describe("伙伴还不认识的附属法术默认算作改变方块，确认无害后加到这里。")
            .readOnlyIf(reason != null, reason);

        SettingsSchema.Section models = descriptor.section("models", "人物模型", "玩家给自己的伙伴换基岩版 / YSM 模型。");
        dedicatedOnly(models.choice("customModels", "谁能用自定义模型", policy.customModels, defaults.customModels,
                SettingsSchema.options("all", "所有玩家", "ops", "仅管理员", "never", "任何人都不行")), dedicated, reason);
        dedicatedOnly(models.integer("maxModelMiB", "模型大小上限（MiB）", Math.max(1, policy.maxModelBytes / MIB),
                defaults.maxModelBytes / MIB, 1, CompanionServerPolicy.HARD_MAX_MODEL_BYTES / MIB)
            .describe("玩家上传的模型包（打包后）最大多少 MiB。"), dedicated, reason);

        SettingsSchema.Section marks = descriptor.section("marks", "标记", "玩家按住伙伴按键标记方块或实体时，服务器告诉他多少信息。");
        marks.integer("markInspectRange", "标记距离上限（格）", policy.markInspectRange, defaults.markInspectRange, 8, 256)
            .describe("超过这个距离的目标只记位置，不返回详细信息。")
            .readOnlyIf(reason != null, reason);
        marks.choice("markContainerContents", "谁能看到标记容器的内容", policy.markContainerContents, defaults.markContainerContents,
                SettingsSchema.options("all", "所有玩家", "ops", "仅管理员", "never", "任何人都不行"))
            .describe("标记箱子、储罐、机器等方块时，是否把里面的物品、液体和能量告诉玩家和 AI。")
            .readOnlyIf(reason != null, reason);
        marks.bool("markRequireLineOfSight", "容器内容需要能看到", policy.markRequireLineOfSight, defaults.markRequireLineOfSight)
            .describe("只有玩家真的看得到这个方块时才给出里面的物品、液体和能量，防止隔墙透视。")
            .readOnlyIf(reason != null, reason);
        return descriptor.toJson();
    }

    private static void dedicatedOnly(SettingsSchema.Field field, boolean dedicated, String reason) {
        field.badge(DEDICATED_ONLY);
        field.readOnlyIf(reason != null, reason);
    }

    /** Result of applying a patch: the edited policy (null when nothing changed) and per-key errors. */
    public record ApplyResult(CompanionServerPolicy policy, Map<String, String> errors) {
    }

    /** Applies known keys to a copy of {@code current}; unknown or invalid keys are reported, not applied. */
    static ApplyResult apply(CompanionServerPolicy current, JsonObject patch) {
        CompanionServerPolicy next = current.copy();
        Map<String, String> errors = new java.util.LinkedHashMap<>();
        int applied = 0;
        for (Map.Entry<String, JsonElement> entry : patch.entrySet()) {
            String key = entry.getKey();
            JsonElement value = entry.getValue();
            try {
                switch (key) {
                    case "allowedPlayers" -> next.allowedPlayers = SettingsSchema.readList(value, 512, 32);
                    case "maxCompanions" -> next.maxCompanions = SettingsSchema.readInt(value, 0, 256);
                    case "taskCooldownTicks" -> next.taskCooldownTicks = SettingsSchema.readInt(value, 0, 1200);
                    case "creativeMaterials" -> next.creativeMaterials = SettingsSchema.readChoice(value, ROLE_VALUES);
                    case "speechBroadcastRadius" -> next.speechBroadcastRadius = SettingsSchema.readInt(value, 0, 128);
                    case "forceLoadTaskChunks" -> next.forceLoadTaskChunks = SettingsSchema.readBool(value);
                    case "offlineOwnerIdentity" -> next.offlineOwnerIdentity = SettingsSchema.readChoice(value, List.of("owner", "companion"));
                    case "liveFixturesRequireOp" -> next.liveFixturesRequireOp = SettingsSchema.readBool(value);
                    case "allowSpellcasting" -> next.allowSpellcasting = SettingsSchema.readBool(value);
                    case "allowBlockAlteringSpells" -> next.allowBlockAlteringSpells = SettingsSchema.readBool(value);
                    case "maxSpellLevel" -> next.maxSpellLevel = SettingsSchema.readInt(value, 0, 100);
                    case "spellBlacklist" -> next.spellBlacklist = SettingsSchema.readList(value, 256, 128);
                    case "blockAlteringSpells" -> next.blockAlteringSpells = SettingsSchema.readList(value, 256, 128);
                    case "trustedSpells" -> next.trustedSpells = SettingsSchema.readList(value, 256, 128);
                    case "customModels" -> next.customModels = SettingsSchema.readChoice(value, ROLE_VALUES);
                    case "maxModelMiB" -> next.maxModelBytes = SettingsSchema.readInt(value, 1, CompanionServerPolicy.HARD_MAX_MODEL_BYTES / MIB) * MIB;
                    case "markInspectRange" -> next.markInspectRange = SettingsSchema.readInt(value, 8, 256);
                    case "markContainerContents" -> next.markContainerContents = SettingsSchema.readChoice(value, ROLE_VALUES);
                    case "markRequireLineOfSight" -> next.markRequireLineOfSight = SettingsSchema.readBool(value);
                    default -> throw new SettingsSchema.InvalidValue("未知设置项");
                }
                applied++;
            } catch (SettingsSchema.InvalidValue error) {
                errors.put(key, error.getMessage());
            }
        }
        next.normalize();
        return new ApplyResult(applied > 0 ? next : null, errors);
    }

    /** Applies and saves; returns the errors (including a save failure under the key "*"). */
    static Map<String, String> applyAndSave(JsonObject patch, Path path) {
        ApplyResult result = apply(CompanionServerPolicy.get(), patch);
        Map<String, String> errors = new java.util.LinkedHashMap<>(result.errors());
        if (result.policy() == null) return errors;
        try {
            CompanionServerPolicy.install(result.policy(), path);
        } catch (IOException | RuntimeException error) {
            errors.put("*", "保存失败：" + error.getMessage());
        }
        return errors;
    }
}
