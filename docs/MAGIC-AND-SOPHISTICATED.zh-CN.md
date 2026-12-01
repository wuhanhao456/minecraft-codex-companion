# 魔法模组与精妙系列兼容（NeoForge 1.21.1）

只在 NeoForge 1.21.1 版本生效。没有安装这些模组时，相关功能自动关闭，不影响其他任务。

## 伙伴被当作真实玩家

每个 AI 伙伴都有一个使用主人身份（主人的 UUID 和名字）的 FakePlayer。施法时这个玩家站在伙伴的位置、拿着伙伴背包里那本法术书的副本，然后走模组给玩家用的同一条施法路径。因此：

- 法力、冷却、施法事件、领地/保护模组的权限判断、召唤物归属，都和主人自己施法一样处理；
- 治疗、增益这类落在施法者身上的法术，以伙伴本身作为施法者，效果落在伙伴身上，法力仍从同一个法力池扣；
- 伙伴有自己的法力池（按模组自己的公式恢复），保存在伙伴的存档里；
- 伙伴必须真的携带法术书、卷轴或施法物品，才会施放其中的法术。

伙伴自己的法术弹体不会打中伙伴，伙伴的法术也不会伤到主人。

## 铁魔法（Iron's Spells 'n Spellbooks 3.x）

- 读取伙伴背包里的法术书、卷轴和带法术的武器；
- 支持瞬发、蓄力、持续施法，持续施法最长 30 秒；
- 卷轴是一次性的，只有 `cast-spell` 指定或战斗任务 `useScrolls=true` 时才会用掉；
- 传送、回城、口袋维度、骑马、冲刺类等需要玩家自己操控的法术默认不施放；
- 铁魔法附属模组的法术（注册在铁魔法法术表里，ID 不以 `irons_spellbooks:` 开头）按法术 ID 单独判断，详见 [整合包兼容说明](MODPACK-COMPAT.zh-CN.md)。没核对过的附属法术一律按“可能改地形”处理，默认不施放；
- 铁魔法自己的服务器选项 `spellGriefing` 打开时，火球、火焰箭、烈焰风暴、火焰弹幕、黑洞、火焰吐息也算改动方块的法术。

## 新生魔艺（Ars Nouveau 5.x）

- 读取伙伴携带的法术书（每一格是一个法术），法术 ID 形如 `ars_nouveau:slot2/glyph_projectile+glyph_harm`，也可以只写 `ars_nouveau:slot2`；
- 只含治疗、驱散等辅助效果的法术视为自我增益；以 `Self` 开头但带伤害等其他效果的法术（如 Self + Harm）会伤到伙伴自己，不施放；
- 破坏、放置、改变方块的雕文（如 Break、Explosion、Place Block）默认不施放；Blink、Ender Inventory 等不施放。

## 任务

| 任务 | 用途 | 主要参数 |
| --- | --- | --- |
| `inspect-magic` | 查看可用法术、法力、冷却 | 无 |
| `cast-spell` | 施放一个法术 | `spellId`（法术 ID、显示名或新生魔艺书槽）、`mod`、`target=hostile`/`targetEntityId`/`position`、`repeat`（1–10） |
| `combat` | 战斗，自动施法 | `useSpells`：`full`（默认，治疗+增益+攻击）、`support`（只治疗和增益）、`off`（只近战）；`useScrolls` |
| `inspect-backpack` | 查看伙伴携带的精妙背包 | `owner=true` 时同时只读查看主人身上的背包（含饰品栏） |
| `backpack-store` | 把伙伴身上的物品放进它携带的背包 | `itemId`、`count`、`backpackSlot` |
| `backpack-take` | 从伙伴携带的背包取物 | `itemId`（必填）、`count`、`backpackSlot` |

战斗中伙伴每 1.5 秒最多施法一次：生命低于一半时优先治疗，然后补没用过的增益，最后在射程内用攻击法术，其余时间照常近战。护卫和协助主人战斗时同样会施法（不使用卷轴）。

## 精妙储存 / 精妙背包

- 精妙储存的箱子、木桶、潜影盒和放在地上的精妙背包都算家园仓库，`store`、`retrieve`、`provision-food` 等任务直接可用；
- 存取都走仓库自己的插入/取出，所以过滤升级、记忆槽、堆叠升级照常生效；仓库拒收的物品不会消失；
- `organize-storage` 对精妙仓库按它自己的排序按钮整理，不改写它的格子；
- `inspect-machine` 对精妙仓库会额外列出格子占用、每格上限、排序方式和已装升级；
- 控制器、输入输出口和储罐不当作仓库，避免重复计数。

## 服务器设置

专用服务器的 `config/minecraft-codex-companion-server.json` 新增：

```json
{
  "allowSpellcasting": true,
  "allowBlockAlteringSpells": false,
  "spellBlacklist": ["irons_spellbooks:black_hole", "ars_nouveau:glyph_explosion"],
  "maxSpellLevel": 0,
  "blockAlteringSpells": ["some_addon:*"],
  "trustedSpells": ["some_addon:harmless_bolt"]
}
```

`spellBlacklist` 可以写铁魔法法术 ID，也可以写新生魔艺雕文 ID（含该雕文的法术都会被禁用），还可以写 `命名空间:*` 一次禁用整个附属模组。`maxSpellLevel` 为 0 表示不限制。`blockAlteringSpells` 把更多法术归为“改动方块”，`trustedSpells` 放行服务器确认不会改动方块的法术（包括还没核对过的附属法术）。

## 尚未在游戏内验证

代码按照这些模组 1.21.1 分支的源码编写，编译和单元测试通过，但还没有在真实游戏中跑过。魔法工作台（铭文台、附魔仪式、新生魔艺的仪式与生物）留到后续版本。
