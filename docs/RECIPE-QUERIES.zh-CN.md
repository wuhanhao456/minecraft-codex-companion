# 配方与物品获取查询（NeoForge 1.21.1）

AI（Codex、Claude、Antigravity、Hermes 等 MCP 客户端）可以向正在运行的游戏查询“某个物品怎么做、有什么用、从哪里掉落”，并让控制面展开成合成树。整合包里 KubeJS 或数据包改过的配方也会被正确读到。

## MCP 工具

| 工具 | 作用 |
| --- | --- |
| `mc_find_item` | 把中文或英文物品名解析成物品 ID（使用客户端当前语言） |
| `mc_recipe_lookup` | 查询某物品的制作配方（`role=output`）或用途（`role=input`），支持分页 |
| `mc_item_sources` | 查询哪些方块、生物、箱子、钓鱼或考古战利品表会掉落该物品 |
| `mc_recipe_index_status` | 查看配方总数，以及 KubeJS/数据包新增、修改、删除了多少配方，并列出已安装的配方查看器 |
| `mc_acquisition_plan` | 结合 NPC 当前背包，把物品展开成合成树，列出需要采集或掉落获得的原料、要用到的工作台和机器，以及 NPC 目前无法自动执行的步骤 |

所有工具都是只读的，不会让 NPC 执行任何动作。

## 数据来源

1. **服务端配方表（权威来源）**：KubeJS 的 `ServerEvents.recipes` 是在服务端加载数据时直接修改配方表，所以服务端读到的就是最终配方，无需解析脚本。
2. **魔改标注**：把每条配方和数据包里原始的配方 JSON 对比。没有对应 JSON 的标为 `added`；JSON 存在但内容不同的标为 `modified`；`origin` 字段说明改动来自 `kubejs`、`datapack` 还是 `mod`。
3. **战利品表**：通过公开的编解码器把战利品表编码回 JSON，再扫描其中的物品条目和标签条目。
4. **JEI / EMI（可选，客户端）**：补充配方需要的机器（催化剂），标记在 JEI 中被隐藏的配方，并加入不属于配方表的分类，例如 Create 鼓风机处理和 JER 掉落。两个模组都没有装时，只返回服务端结果。

## 执行方式标注

- `npc`：NPC 现在就能自动执行，包括工作台合成和熔炉、高炉、烟熏炉烧炼。
- `machine`：需要模组机器，由模组交互适配器负责执行。
- `manual`：需要玩家手动完成，例如切石机、锻造台、营火，以及特殊合成。

## 已知限制

- 只能通过全局战利品修改器（例如 LootJS）在运行时加入的掉落，在静态扫描里看不到。
- `removed` 统计里也包含因为某个模组未安装、条件不满足而没有加载的配方。
- 部分模组配方的 `getResultItem` 返回空（例如 Mekanism）。这时会依次尝试 `getOutputDefinition`、`getRollableResults` 等常见方法来读取产物；仍然读不到时，以 JEI/EMI 的数据为准。
- Forge 1.20.1 版本的桥接会明确回复 `RECIPE_QUERY_UNSUPPORTED`（该版本只做缺陷修复）。

## 离线构建

JEI API 只在编译时需要，不会打包进模组。网络无法访问 `maven.blamejared.com` 时，可以把 `jei-api.jar` 放到某个目录下，然后运行：

```powershell
.\gradlew build -PrecipeViewerApiDir=C:\path\to\dir
```
