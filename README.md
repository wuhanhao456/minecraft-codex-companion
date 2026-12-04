# wu's Wayfellow

<p align="center">
  <img src="assets/branding/app-icon.png" alt="wu's Wayfellow icon" width="180">
</p>

<p align="center">
  <strong>A Minecraft companion driven by your own AI.</strong><br>
  NeoForge 1.21.1 · one generic MCP endpoint · any MCP-capable AI
</p>

<p align="center">
  <a href="https://github.com/wuhanhao456/wus-wayfellow/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/wuhanhao456/wus-wayfellow?display_name=tag&amp;sort=semver"></a>
  <a href="LICENSE"><img alt="PolyForm Noncommercial 1.0.0" src="https://img.shields.io/badge/license-PolyForm%20Noncommercial%201.0.0-8a2be2"></a>
  <img alt="NeoForge 1.21.1" src="https://img.shields.io/badge/NeoForge-1.21.1-e07b39">
  <img alt="MCP" src="https://img.shields.io/badge/MCP-Streamable%20HTTP-6f42c1">
</p>

<p align="center">
  <a href="https://github.com/wuhanhao456/wus-wayfellow/releases/latest"><strong>Download</strong></a>
  · <a href="#quick-start">Quick start</a>
  · <a href="#documentation">Documentation</a>
  · <a href="README.zh-CN.md">简体中文</a>
</p>

wu's Wayfellow puts one companion NPC into your world. It has health, hunger, an inventory and equipment. It chops trees, mines, crafts, farms, fights, casts spells, builds from blueprints and hands you the results in person.

Its brain is your own AI. The control program exposes **one MCP endpoint**, and every MCP-capable AI uses the same config: no per-vendor setup. Once connected, the AI names itself, writes its own personality and picks a look, then waits for you to talk in game while it plans tasks and finds blueprints to build on its own.

## What it does

| Situation | What the companion does |
| --- | --- |
| Chat | Press `T` in game and talk; the AI answers in game in its own voice |
| Work | Gather, craft, smelt, farm, ranch, fish, sort chests and fight, delivering real items |
| Building | The AI searches blueprints, picks one and a site, and builds it. Reads Create schematics, Litematica, WorldEdit and structure-block files |
| Interruptions | Pauses for fights and resumes afterwards, also across game or control-program restarts |
| Modpacks | Iron's Spells and Ars Nouveau casting, Sophisticated Storage/Backpacks, Create 6 logistics, claim-mod permissions |
| Recipes | Reads the running game's recipes, including KubeJS and datapack changes |
| Looks | The AI can choose one of the Bedrock or YSM character models you add |

## Quick start

You need NeoForge 1.21.1, Node.js 24+ and an AI that speaks MCP.

1. Download `wayfellow-neoforge-1.21.1-*.jar` from [Releases](https://github.com/wuhanhao456/wus-wayfellow/releases) into the game's `mods` folder.
2. Run the control program:
   ```bash
   git clone https://github.com/wuhanhao456/wus-wayfellow.git
   cd wus-wayfellow
   npm ci
   npm start
   ```
3. Open the dashboard at <http://127.0.0.1:8765>. The "连接 AI" card shows one generic MCP config; paste it into your AI's MCP settings:
   ```json
   { "mcpServers": { "wayfellow": { "type": "http", "url": "http://127.0.0.1:8765/mcp" } } }
   ```
   For AIs that only support stdio servers, the card also shows an `npx mcp-remote …` command.
4. Put the bridge address and token from the dashboard into the game's `config/wayfellow.json` (the mod creates it on first run), or press **Alt + G** in game and enter them in settings. The token is required; the address can stay as it is on the same computer.
5. Tell your AI to go play Minecraft with you. It names itself first, then waits for your chat.

Game and AI on different machines: [docs/REMOTE.zh-CN.md](docs/REMOTE.zh-CN.md). Running as a service on Ubuntu: [docs/LINUX.zh-CN.md](docs/LINUX.zh-CN.md).

## How the AI hears in-game chat

- **AIs that loop on their own** (most agents) call `mc_wait_events`, which long-polls for chat and game events. Nothing to configure.
- **AIs that only act when messaged** (for example an agent gateway with an OpenAI-compatible API, such as Hermes): enter its address under "聊天时叫醒 AI" in the dashboard. Each player message is then sent to it once.

## Documentation

The guides are in Simplified Chinese.

| Topic | Document |
| --- | --- |
| User guide (connecting, chat, blueprints, troubleshooting) | [docs/USER-GUIDE.zh-CN.md](docs/USER-GUIDE.zh-CN.md) |
| Blueprints the AI can find and build | [docs/BLUEPRINTS.zh-CN.md](docs/BLUEPRINTS.zh-CN.md) |
| Companion key and marks | [docs/COMPANION-KEY.zh-CN.md](docs/COMPANION-KEY.zh-CN.md) |
| Character models | [docs/COMPANION-MODELS.zh-CN.md](docs/COMPANION-MODELS.zh-CN.md) |
| Magic mods and Sophisticated Storage | [docs/MAGIC-AND-SOPHISTICATED.zh-CN.md](docs/MAGIC-AND-SOPHISTICATED.zh-CN.md) |
| Modpack compatibility | [docs/MODPACK-COMPAT.zh-CN.md](docs/MODPACK-COMPAT.zh-CN.md) |
| Recipe queries | [docs/RECIPE-QUERIES.zh-CN.md](docs/RECIPE-QUERIES.zh-CN.md) |
| Storage sorting rules | [docs/STORAGE-ORGANIZATION.zh-CN.md](docs/STORAGE-ORGANIZATION.zh-CN.md) |
| Ubuntu / Linux service | [docs/LINUX.zh-CN.md](docs/LINUX.zh-CN.md) |
| Remote mode | [docs/REMOTE.zh-CN.md](docs/REMOTE.zh-CN.md) |
| CI and releases | [docs/RELEASING.zh-CN.md](docs/RELEASING.zh-CN.md) |

## Building from source

Node.js 24+; the mod needs Java 21.

```bash
npm ci
npm run build        # protocol, control program, dashboard
npm test
npm run build:mod    # mod JAR in mods/neoforge-1.21.1/build/libs
```

Defaults: dashboard `http://127.0.0.1:8765`, MCP `http://127.0.0.1:8765/mcp`, game bridge `ws://127.0.0.1:8765/bridge`. Change the port with `PORT`. Local state (bridge token, companion profile, imported blueprints, task log) lives in `%LOCALAPPDATA%\WusWayfellow`, or `~/.local/share/WusWayfellow` on Linux.

| Path | Contents |
| --- | --- |
| `apps/control-plane` | Control program: HTTP API, game bridge, MCP server, blueprint library |
| `apps/dashboard` | Dashboard |
| `packages/protocol` | Shared message schemas |
| `mods/neoforge-1.21.1` | NeoForge 1.21.1 mod |
| `.agents/skills/play-minecraft` | Short play guide for AIs that load skills |

## License

[PolyForm Noncommercial License 1.0.0](LICENSE): free for personal, study, research, hobby and non-profit use, including modification and redistribution, as long as the license and its `Required Notice` line come along. Commercial use needs separate permission from the author.

The project started as a fork of an MIT-licensed project by Hakurei. Code from upstream stays available under MIT; the original notice is kept in [NOTICE.md](NOTICE.md) and [LICENSES/MIT-Hakurei.txt](LICENSES/MIT-Hakurei.txt).

Minecraft is a trademark of Mojang. This project is not affiliated with Mojang or any AI vendor.

## Feedback

- Bugs and ideas: [issue forms](https://github.com/wuhanhao456/wus-wayfellow/issues/new/choose).
- Before contributing, read [CONTRIBUTING.md](CONTRIBUTING.md).
- Report security issues privately as described in [SECURITY.md](SECURITY.md).
