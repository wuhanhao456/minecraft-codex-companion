# wu's Wayfellow

<p align="center">
  <img src="assets/branding/app-icon.png" alt="wu's Wayfellow 图标" width="180">
</p>

<p align="center">
  <strong>给 Minecraft 世界加一个由你自己的 AI 操控的伙伴。</strong><br>
  NeoForge 1.21.1 · 一个通用 MCP 地址 · 任何支持 MCP 的 AI
</p>

<p align="center">
  <a href="https://github.com/wuhanhao456/wus-wayfellow/releases/latest"><img alt="最新版本" src="https://img.shields.io/github/v/release/wuhanhao456/wus-wayfellow?display_name=tag&amp;sort=semver"></a>
  <a href="LICENSE"><img alt="PolyForm Noncommercial 1.0.0" src="https://img.shields.io/badge/license-PolyForm%20Noncommercial%201.0.0-8a2be2"></a>
  <img alt="NeoForge 1.21.1" src="https://img.shields.io/badge/NeoForge-1.21.1-e07b39">
  <img alt="MCP" src="https://img.shields.io/badge/MCP-Streamable%20HTTP-6f42c1">
</p>

<p align="center">
  <a href="https://github.com/wuhanhao456/wus-wayfellow/releases/latest"><strong>下载</strong></a>
  · <a href="#快速开始">快速开始</a>
  · <a href="#文档">文档</a>
  · <a href="README.md">English</a>
</p>

wu's Wayfellow 在你的世界里放一个伙伴 NPC。它有生命、饥饿、背包和装备，能砍树、挖矿、做东西、种地、打怪、施法、按蓝图盖房子，再把东西亲手交给你。

它的"大脑"是你自己的 AI。控制程序只提供**一个 MCP 地址**，Claude、ChatGPT、Hermes 或其他任何支持 MCP 的 AI 都用同一份配置接入，不用分品牌设置。AI 连上后会先给自己取名、写人设、挑外观，然后一边等你在游戏里说话，一边自己安排任务、自己找蓝图建造。

## 能做什么

| 场景 | 伙伴怎么做 |
| --- | --- |
| 聊天 | 在游戏里按 `T` 说话，AI 收到后用它自己的人设在游戏里回你 |
| 干活 | 采集、制作、熔炼、种地、养殖、钓鱼、整理箱子、战斗，成果实物交付 |
| 建筑 | AI 自己搜索蓝图、挑一个、选地方建；能读 Create 原理图、Litematica、WorldEdit 和结构方块文件 |
| 被打断 | 打怪、护主时暂停，结束后接着做；重启游戏或控制程序后能续上 |
| 模组整合包 | 铁魔法、新生魔艺施法，精妙储存/背包，Create 6 物流，领地模组权限 |
| 查配方 | 读正在运行的游戏的配方（含 KubeJS 和数据包改动） |
| 外观 | AI 可以从你放进去的基岩版或 YSM 人物模型里挑一个 |

## 快速开始

需要：装了 NeoForge 1.21.1 的游戏，Node.js 24+，一个支持 MCP 的 AI。

1. 从 [Releases](https://github.com/wuhanhao456/wus-wayfellow/releases) 下载 `wayfellow-neoforge-1.21.1-*.jar`，放进游戏的 `mods` 文件夹。
2. 运行控制程序：
   ```bash
   git clone https://github.com/wuhanhao456/wus-wayfellow.git
   cd wus-wayfellow
   npm ci
   npm start
   ```
3. 打开控制面板 <http://127.0.0.1:8765>。"连接 AI"卡片里有一份通用 MCP 配置，复制进你的 AI 的 MCP 设置：
   ```json
   { "mcpServers": { "wayfellow": { "type": "http", "url": "http://127.0.0.1:8765/mcp" } } }
   ```
   AI 只支持命令行（stdio）方式时，面板里也给了一条 `npx mcp-remote …` 命令。
4. 把面板"游戏电脑上的模组设置"里的地址和令牌填进游戏目录的 `config/wayfellow.json`（模组第一次运行会生成这个文件），或者进游戏后按 **Alt + G** 在设置里填。令牌必填，地址在同一台电脑上不用改。
5. 跟 AI 说"去 Minecraft 里陪我玩"。它会先取名，然后开始等你在游戏里说话。

游戏和控制程序/AI 放在两台电脑上，见 [docs/REMOTE.zh-CN.md](docs/REMOTE.zh-CN.md)。在 Ubuntu 上常驻运行，见 [docs/LINUX.zh-CN.md](docs/LINUX.zh-CN.md)。

## AI 怎么收到游戏里的聊天

- **会自己循环的 AI**（大多数 agent）：它会反复调用 `mc_wait_events` 等消息，不需要额外设置。
- **只在收到消息时才行动的 AI**（例如提供 OpenAI 兼容接口的 agent 网关，如 Hermes）：在面板"聊天时叫醒 AI"里填它的地址，玩家每说一句话，控制程序就把这句话发给它一次。

## 文档

| 主题 | 文档 |
| --- | --- |
| 使用说明（连接、聊天、蓝图、排错） | [docs/USER-GUIDE.zh-CN.md](docs/USER-GUIDE.zh-CN.md) |
| 蓝图：AI 能找到哪些文件、怎么建 | [docs/BLUEPRINTS.zh-CN.md](docs/BLUEPRINTS.zh-CN.md) |
| 伙伴按键与标记 | [docs/COMPANION-KEY.zh-CN.md](docs/COMPANION-KEY.zh-CN.md) |
| 伙伴人物模型 | [docs/COMPANION-MODELS.zh-CN.md](docs/COMPANION-MODELS.zh-CN.md) |
| 魔法模组与精妙储存 | [docs/MAGIC-AND-SOPHISTICATED.zh-CN.md](docs/MAGIC-AND-SOPHISTICATED.zh-CN.md) |
| 整合包兼容（铁魔法附属、领地、Create） | [docs/MODPACK-COMPAT.zh-CN.md](docs/MODPACK-COMPAT.zh-CN.md) |
| 配方与获取途径查询 | [docs/RECIPE-QUERIES.zh-CN.md](docs/RECIPE-QUERIES.zh-CN.md) |
| 仓库整理规则 | [docs/STORAGE-ORGANIZATION.zh-CN.md](docs/STORAGE-ORGANIZATION.zh-CN.md) |
| Ubuntu / Linux 常驻运行 | [docs/LINUX.zh-CN.md](docs/LINUX.zh-CN.md) |
| 远程模式（游戏和控制程序分两台机器） | [docs/REMOTE.zh-CN.md](docs/REMOTE.zh-CN.md) |
| CI 与发布 | [docs/RELEASING.zh-CN.md](docs/RELEASING.zh-CN.md) |

## 从源码构建

需要 Node.js 24+，构建模组需要 Java 21。

```bash
npm ci
npm run build        # 协议、控制程序、控制面板
npm test
npm run build:mod    # 模组，产物在 mods/neoforge-1.21.1/build/libs
```

默认地址：控制面板 `http://127.0.0.1:8765`，MCP `http://127.0.0.1:8765/mcp`，游戏桥 `ws://127.0.0.1:8765/bridge`。端口用 `PORT` 环境变量改。本机状态（桥接令牌、伙伴设定、导入的蓝图、任务记录）放在 `%LOCALAPPDATA%\WusWayfellow`，Linux 上是 `~/.local/share/WusWayfellow`。

| 目录 | 内容 |
| --- | --- |
| `apps/control-plane` | 控制程序：HTTP API、游戏桥、MCP 服务、蓝图库 |
| `apps/dashboard` | 控制面板 |
| `packages/protocol` | 共用的消息结构 |
| `mods/neoforge-1.21.1` | NeoForge 1.21.1 模组 |
| `.agents/skills/play-minecraft` | 给支持 Skill 的 AI 用的简短玩法说明 |

## 许可证

本项目使用 [PolyForm Noncommercial License 1.0.0](LICENSE)：可以免费用于个人、学习、研究、爱好以及非营利组织等非商业用途，也可以修改和分发，但必须附上许可证和其中的 `Required Notice` 行。商业用途需要另外取得作者授权。

本项目最初分叉自 Hakurei 的一个 MIT 许可项目。来自上游的代码仍按 MIT 使用，原版权声明保存在 [NOTICE.md](NOTICE.md) 和 [LICENSES/MIT-Hakurei.txt](LICENSES/MIT-Hakurei.txt)。

Minecraft 是 Mojang 的商标。本项目与 Mojang 和任何 AI 厂商都没有关联。

## 反馈

- Bug 和功能建议请用 [Issue 表单](https://github.com/wuhanhao456/wus-wayfellow/issues/new/choose)。
- 贡献代码前请先看 [CONTRIBUTING.zh-CN.md](CONTRIBUTING.zh-CN.md)。
- 安全问题请按 [SECURITY.md](SECURITY.md) 私下报告。
