# wu's Wayfellow

<p align="center">
  <img src="assets/branding/app-icon.png" alt="wu's Wayfellow 图标" width="180">
</p>

<p align="center">
  <strong>给 Minecraft 世界加一个真的会动手的 AI 同路人。</strong><br>
  NeoForge 1.21.1 · 本地 MCP · Codex / Claude / Hermes / DSH / 反重力
</p>

<p align="center">
  <a href="https://github.com/wuhanhao456/wus-wayfellow/releases/latest"><img alt="最新版本" src="https://img.shields.io/github/v/release/wuhanhao456/wus-wayfellow?display_name=tag&amp;sort=semver"></a>
  <a href="LICENSE"><img alt="PolyForm Noncommercial 1.0.0" src="https://img.shields.io/badge/license-PolyForm%20Noncommercial%201.0.0-8a2be2"></a>
  <img alt="NeoForge 1.21.1" src="https://img.shields.io/badge/NeoForge-1.21.1-e07b39">
  <img alt="本地 MCP" src="https://img.shields.io/badge/MCP-local--first-6f42c1">
</p>

<p align="center">
  <a href="https://github.com/wuhanhao456/wus-wayfellow/releases/latest"><strong>下载</strong></a>
  · <a href="#快速开始">快速开始</a>
  · <a href="#文档">文档</a>
  · <a href="README.md">English</a>
</p>

wu's Wayfellow 会在你的世界里放一个看得见、摸得着的伙伴 NPC。它有自己的生命、饥饿、背包和装备，能跟你聊天，也能自己去砍树、挖矿、做东西、盖房子、打怪、施法，再把成果亲手交给你。

伙伴的"手脚"是游戏里的执行器，不是模拟鼠标键盘的脚本。AI 只负责听懂你的话、做计划、在失败时想办法；每个动作在执行前都会被游戏侧重新校验权限、配方和安全规则。所有服务都跑在你自己的电脑上，默认只监听本机地址。

## 能做什么

| 场景 | 伙伴怎么做 |
| --- | --- |
| 聊天 | 在游戏里按 `T` 直接说话，伙伴用你设定的人格回复 |
| 干活 | 采集、制作、熔炼、种地、钓鱼、整理箱子、建造、战斗，结果实物交付 |
| 多步任务 | 缺工具就先做工具，缺工作台就先放工作台，缺原料就去采，直到做完 |
| 被打断 | 打怪、护主时暂停，结束后接着做；重启游戏或控制服务后能续上 |
| 模组整合包 | 铁魔法、新生魔艺施法，精妙储存/背包，Create 6 物流，领地模组权限 |
| 查配方 | 通过 JEI 和服务端配方表回答"这个东西怎么做、从哪来" |
| 换模型 | 伙伴可以用基岩版或 YSM 人物模型，联机时其他玩家也能看到 |
| 自主游玩 | 空闲时按长期目标自己找事做，任务失败后自己重新规划 |
| 联机 | 专用服务器上每个玩家都可以有自己的伙伴，服主可限制人数和权限 |

## 下载

在 [Releases](https://github.com/wuhanhao456/wus-wayfellow/releases) 下载：

- **`WusWayfellow-Portable-win-x64.zip`**：Windows 便携包。内含启动器、Node.js 运行时、控制服务、Dashboard 和游戏桥。完整解压后运行 `WusWayfellow.exe`。
- **`WusWayfellow-AgentKit-*.zip`**：给外部 AI Agent 用的 Skill 和 MCP 配置模板。
- **`wayfellow-neoforge-1.21.1-*.jar`**：NeoForge 1.21.1 模组，可单独放进客户端或服务器的 `mods` 目录。
- `wayfellow-forge-1.20.1-*.jar`：旧版 Forge 1.20.1 模组，只做维护，不再加新功能。
- `SHA256SUMS.txt`：所有文件的校验值。

便携包只有 Windows 版。在 Ubuntu 上从源码运行控制服务、MCP 和 Dashboard，见 [docs/LINUX.zh-CN.md](docs/LINUX.zh-CN.md)。游戏在 Windows、控制程序和 AI 放在局域网另一台机器上，见 [docs/REMOTE.zh-CN.md](docs/REMOTE.zh-CN.md)。

## 快速开始

1. 下载便携 ZIP，核对 SHA-256，完整解压，运行 `WusWayfellow.exe`。
2. 在向导里选 HMCL 和一个 NeoForge 1.21.1 实例，填写你的玩家名、伙伴名字和人格。想换人物模型的话，看 [docs/COMPANION-MODELS.zh-CN.md](docs/COMPANION-MODELS.zh-CN.md)。进游戏后按 **Alt + G** 打开伙伴设置，按住 **G** 可以把方块或实体指给 AI 看，见 [docs/COMPANION-KEY.zh-CN.md](docs/COMPANION-KEY.zh-CN.md)。
3. 让启动器把模组装进这个实例并启动游戏。第一次请进一个临时世界试用。
4. 打开 Dashboard，选一种 AI（见下表），决定要不要开自由聊天和智能 AI。回到游戏按 `T` 说话就行。

启动器只在桌面、下载目录、`%APPDATA%` 等少数几个固定位置查找 HMCL、`.minecraft` 和反重力配置，不会扫描整个硬盘，也不会读取账号文件。找错了可以手动浏览选择。

## 选择 AI

| 入口 | 适合 | 说明 |
| --- | --- | --- |
| Codex | 已经在用 Codex 的人 | 复用本机 Codex 登录，或填一个 Codex 兼容 API |
| Claude | 有 Anthropic Messages API 兼容接口的服务 | DeepSeek、Kimi 等网关只要兼容这个接口，也填在这里 |
| 反重力 | 想让反重力里已有的对话来控制伙伴 | 绑定一个固定会话，游戏聊天会自动送过去 |
| Hermes Agent | Nous Research Hermes 用户 | [docs/HERMES-AGENT.zh-CN.md](docs/HERMES-AGENT.zh-CN.md) |
| DeepSeek harness（DSH） | 用 `dsh` 驱动的 DeepSeek Agent | [docs/DSH-AGENT.zh-CN.md](docs/DSH-AGENT.zh-CN.md) |

API Key 只存在本机状态目录里：Windows 上用 DPAPI 加密，Linux 上用仅本人可读的密钥文件加密。Dashboard 不会把明文 Key 返回给浏览器。

不想花 Token 的话可以关掉智能 AI：常用指令（跟随、召回、采集、交付、制作、建造菜单、挖钻石等）都由本地解析器直接执行，不调用模型。两种模式的区别见[使用说明](docs/USER-GUIDE.zh-CN.md)。

## 文档

| 主题 | 文档 |
| --- | --- |
| 完整使用说明（聊天、指令、家园、建造、联机、排错） | [docs/USER-GUIDE.zh-CN.md](docs/USER-GUIDE.zh-CN.md) |
| 自主游玩与失败重规划 | [docs/AUTONOMY.zh-CN.md](docs/AUTONOMY.zh-CN.md) |
| 魔法模组与精妙储存 | [docs/MAGIC-AND-SOPHISTICATED.zh-CN.md](docs/MAGIC-AND-SOPHISTICATED.zh-CN.md) |
| 整合包兼容（铁魔法附属、领地、Create） | [docs/MODPACK-COMPAT.zh-CN.md](docs/MODPACK-COMPAT.zh-CN.md) |
| 配方与获取途径查询 | [docs/RECIPE-QUERIES.zh-CN.md](docs/RECIPE-QUERIES.zh-CN.md) |
| 伙伴人物模型 | [docs/COMPANION-MODELS.zh-CN.md](docs/COMPANION-MODELS.zh-CN.md) |
| 仓库整理规则 | [docs/STORAGE-ORGANIZATION.zh-CN.md](docs/STORAGE-ORGANIZATION.zh-CN.md) |
| 游戏事件反应 | [docs/GAME-EVENT-REACTIONS.zh-CN.md](docs/GAME-EVENT-REACTIONS.zh-CN.md) |
| 内置技能与建筑模板 | [docs/BUILTIN-SKILLS-AND-BUILDS.md](docs/BUILTIN-SKILLS-AND-BUILDS.md) |
| 外部 Agent 接入（AgentKit） | [agent-kit/README.zh-CN.md](agent-kit/README.zh-CN.md) |
| Ubuntu / Linux | [docs/LINUX.zh-CN.md](docs/LINUX.zh-CN.md) |
| 远程模式（游戏和控制程序分两台机器） | [docs/REMOTE.zh-CN.md](docs/REMOTE.zh-CN.md) |
| 实机验收流程 | [docs/LIVE-ACCEPTANCE.md](docs/LIVE-ACCEPTANCE.md) |
| 打包与发布 | [docs/SINGLE-EXE-PACKAGING.md](docs/SINGLE-EXE-PACKAGING.md)、[docs/RELEASING.zh-CN.md](docs/RELEASING.zh-CN.md) |

## 从源码运行

需要 Node.js 24+；构建 NeoForge 模组需要 Java 21，构建旧版 Forge 模组需要 Java 17。

```powershell
npm install
npm run build
npm run build:neoforge
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\start-companion.ps1 -SkipBuild -OpenDashboard
```

控制服务默认地址：Dashboard `http://127.0.0.1:8765`，MCP `http://127.0.0.1:8765/mcp`，游戏桥 `ws://127.0.0.1:8765/bridge`。本机状态（桥接令牌、加密的 AI 配置、技能、建筑计划、任务日志）放在 `%LOCALAPPDATA%\WusWayfellow`，Linux 上是 `~/.local/share/WusWayfellow`。

## 仓库结构

| 目录 | 内容 |
| --- | --- |
| `apps/control-plane` | 控制服务：HTTP API、WebSocket 游戏桥、MCP 服务、AI 驱动 |
| `apps/dashboard` | 网页控制台 |
| `apps/portable-launcher` | Windows 便携启动器与安装向导 |
| `apps/single-exe-installer` | 单文件安装器 |
| `apps/mineflayer-worker` | 可选的无界面协议机器人（最多 3 个） |
| `packages/protocol` | 各组件共用的消息结构 |
| `mods/neoforge-1.21.1` | NeoForge 1.21.1 模组（主线） |
| `mods/forge-1.20.1` | Forge 1.20.1 模组（维护） |
| `agent-kit`、`.agents/skills` | 外部 Agent 用的 Skill 与配置模板 |

## 许可证

本项目使用 [PolyForm Noncommercial License 1.0.0](LICENSE)：可以免费用于个人、学习、研究、爱好以及非营利组织等非商业用途，也可以修改和分发，但必须附上许可证和其中的 `Required Notice` 行。商业用途需要另外取得作者授权。

本项目最初分叉自 Hakurei 的一个 MIT 许可项目。来自上游的代码仍按 MIT 使用，原版权声明保存在 [NOTICE.md](NOTICE.md) 和 [LICENSES/MIT-Hakurei.txt](LICENSES/MIT-Hakurei.txt)。便携包附带的 Baritone 为 LGPL-3.0，猫娘贴图为 CC0，详见 [NOTICE.md](NOTICE.md)。

Minecraft 是 Mojang 的商标，Codex 是 OpenAI 的商标，Claude 是 Anthropic 的商标。本项目与它们没有关联。

## 反馈

- Bug 和功能建议请用 [Issue 表单](https://github.com/wuhanhao456/wus-wayfellow/issues/new/choose)。
- 贡献代码前请先看 [CONTRIBUTING.zh-CN.md](CONTRIBUTING.zh-CN.md)。
- 安全问题请按 [SECURITY.md](SECURITY.md) 私下报告。
