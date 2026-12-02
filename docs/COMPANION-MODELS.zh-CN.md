# 伙伴人物模型（基岩版 / YSM）

NeoForge 1.21.1 版的伙伴 NPC 可以换成自己的人物模型。支持基岩版实体模型和 Yes Steve Model（YSM）的文件夹 / 压缩包格式，联机时其他玩家看到的也是同一个模型。Forge 1.20.1 不支持这个功能。

## 支持哪些格式

| 格式 | 怎么认出来 | 说明 |
| --- | --- | --- |
| 基岩版模型 | 文件夹或 `.zip` 里有 `minecraft:geometry` 模型（通常是 `*.geo.json`）和一张 PNG 贴图 | 可附带 `*.animation.json` 动画。多个模型文件时优先 `*.geo.json`；贴图优先与模型同名的 PNG |
| YSM 2.x | 文件夹或 `.zip` 根目录有 `ysm.json` | 读取 `files.player` 的主模型、贴图（按 `default_texture` 选择）和 `main` / `extra` 动画 |
| YSM 1.x | 文件夹或 `.zip` 根目录有 `main.json` | 读取 `main.json`、根目录 PNG（优先 `default.png`）、`main.animation.json`、`extra.animation.json` |
| 加密 `.ysm` 文件 | 扩展名 `.ysm` | **不支持**。加密是模型作者防止修改和转用的手段，本模组不做解密。请使用作者提供的文件夹或压缩包版本 |

压缩包里多套一层文件夹没关系；Windows 旧工具用 GBK 保存中文文件名的压缩包也能读。贴图只支持 PNG，单边最大 8192 像素。

## 怎么用

1. 把模型文件夹或 `.zip` 放进游戏目录的 `config/minecraft-codex-companion/models/`。
2. 进入世界后输入客户端命令：
   - `/companionmodel list`：查看当前模型和可用模型；
   - `/companionmodel use <名称>`：换成该模型（名称就是文件夹名或 zip 文件名，可 Tab 补全）；
   - `/companionmodel default`：恢复默认猫娘外观；
   - `/companionmodel reload`：改了模型文件后重新打包。
3. 也可以直接在 `config/minecraft-codex-companion.json` 里写 `"npcModel": "<名称>"`，留空就是默认外观。命令只改这一项，不会覆盖启动器写入的其他设置。

模型改动（文件夹里任一文件的修改时间变化）会在几秒内自动重新打包并同步。

## 联机时的同步

联机沿用“服务器和客户端都装本模组”的方案，不需要服务器管理员手动放模型：

1. 主人的客户端把选中的模型整理成一个精简模型包（只含模型、贴图和用到的动画），计算 SHA-256；
2. 服务器没有这个包时会请求上传，客户端分块上传（每块 24 KiB），服务器校验哈希并重新解析一遍，确认是可用的模型后保存到服务器目录的 `codex-companion-models/cache/<哈希>.zip`；
3. 伙伴实体同步这个哈希，附近每个玩家的客户端看到后按哈希向服务器下载一次，并缓存到自己游戏目录的同名文件夹，下次进服直接读缓存；
4. 模型还没准备好时先显示默认外观，准备好后自动切换。

单人和局域网世界里服务端与客户端在同一个游戏目录，不会发生实际下载。

### 服务器设置

`config/minecraft-codex-companion-server.json`（仅专用服务器生效）新增两项：

| 字段 | 默认值 | 说明 |
| --- | --- | --- |
| `customModels` | `"all"` | 谁可以给伙伴换模型：`all` 所有人、`ops` 仅管理员、`never` 关闭 |
| `maxModelBytes` | `16777216`（16 MiB） | 单个精简模型包的上限，最大 64 MiB |

服务器关闭自定义模型或模型超限时，主人会在聊天栏看到原因，伙伴保持默认外观。客户端无论服务器怎么设置，都不接受超过 64 MiB 的模型包。

## 动画

动画名称沿用 YSM 的玩家动画，所以 YSM 模型直接能动；纯基岩版模型想要动画，按同样的名字命名即可。

| 状态 | 使用的动画（按顺序找第一个存在的） |
| --- | --- |
| 倒地 / 死亡 | `death`、`sleep`（有 `death` 动画时不再整体侧倒，由动画表现） |
| 睡觉 | `sleep` |
| 骑乘 | `ride`、`sit` |
| 鞘翅飞行 | `elytra_fly`、`fly` |
| 游泳 | `swim`；水中不动时 `swim_stand` |
| 爬梯 | `climbing`、`climb`、`ladder_up` |
| 腾空 | `jump` |
| 潜行 | 移动 `sneaking`、静止 `sneak` |
| 奔跑 / 行走 / 站立 | `run`、`walk`、`idle` |
| 挥手（挖掘、攻击、放置） | 叠加 `swing_hand` / `swing_offhand` |
| 使用物品（吃东西等） | 叠加 `use_mainhand` / `use_offhand` |
| 受伤 | 叠加 `attacked` |
| 一直播放 | `pre_parallel0`~`7`（主动画前）、`parallel0`~`7`（主动画后），如眨眼、物理摆动 |

主动画切换有 0.15 秒过渡。模型完全没有动画，或缺少当前状态的动画时，会按骨骼名（`head`、`rightArm`、`leftLeg` 等，不分大小写）做简单的看向目标和摆臂走路。

支持的动画特性：基岩版 1.8.0 动画文件、`loop`（含 `hold_on_last_frame`）、`animation_length`、线性 / `catmullrom` / `step` 关键帧、`pre` / `post`、`anim_time_update`、`blend_weight`，以及常用 Molang：四则与比较运算、`&&` `||` `!` `??`、三元表达式、`math.*`（角度制，同基岩版）、`query.*` / `q.*`、`variable.*` / `v.*`、`temp.*` / `t.*`、多语句与 `return`。常用 YSM 查询如 `ysm.head_yaw`、`ysm.head_pitch`、`ysm.food_level`、`ysm.has_mainhand` 已对应到伙伴的状态。

暂不支持：动画控制器（`animation_controllers`）、动画音效和粒子、YSM 轮盘动作（`extra0`~`7` 不会自动播放）、第一人称手臂模型、贴图切换和 PBR 贴图、YSM 的物理函数（如 `ysm.second_order`）及其他未列出的查询（一律按 0 计算）、`loop` / `for_each` 等 Molang 循环。

## 手持物品

YSM 模型的 `RightHandLocator` / `LeftHandLocator` 骨骼，或基岩版玩家模型的 `rightItem` / `leftItem` 骨骼，会作为手持物品的位置。两种都没有的模型不显示手持物品。

## 实现与许可

- 模型、动画解析和渲染都是本仓库自写的代码。坐标约定（X 轴镜像、骨骼旋转 X/Y 取反、ZYX 旋转顺序、盒 UV 展开）与 Blockbench、GeckoLib 一致，参照了 GeckoLib（MIT）和 YSM 官方开源的旧版 LegacyYSM（BSD-3-Clause）的算法，没有复制其代码。
- YSM 文件结构参照官方 Wiki 与官方开源仓库 YesSteveModel/YesSteveModel（Apache-2.0）。OpenYSM 系列仓库基于反编译的 YSM，来源不清楚，只用于了解格式，未使用其代码。
- 模型本身的许可由模型作者决定（例如 YSM 自带的酒狐模型是 CC BY-NC-SA 4.0），上传到服务器分发前请确认许可允许。
- 代码位置：`mods/neoforge-1.21.1/src/main/java/cn/codex/minecraftbridge/forge/model`（格式解析、Molang、同步，客户端与服务端共用）和 `.../forge/client/model`（烘焙、动画、渲染、命令）。

## 已验证与未验证

- 已用 YSM 官方仓库自带的 27 个模型（默认模型、酒狐系列、Steve / Alex 等）跑过解析、打包、重新读取、烘焙和动画计算，全部成功；其中 Steve 和新春酒狐用离屏光栅化画了正、侧、背视图，贴图朝向和左右与模型预期一致。
- 单元测试覆盖 Molang、关键帧插值、四种格式读取、打包往返、压缩包路径穿越、加密 `.ysm` 拒绝、骨骼与 UV 换算、服务器开关。
- **未在真实游戏中实测**：游戏内渲染效果、光照与半透明排序、上传 / 下载流程、专用服务器多人同步、手持物品位置都还需要进游戏确认。
