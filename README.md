# wu's Wayfellow

<p align="center">
  <img src="assets/branding/app-icon.png" alt="wu's Wayfellow icon" width="180">
</p>

<p align="center">
  <strong>An AI fellow traveller for your Minecraft world, one that actually does the work.</strong><br>
  NeoForge 1.21.1 · local MCP · Codex / Claude / Hermes / DSH / Antigravity
</p>

<p align="center">
  <a href="https://github.com/wuhanhao456/wus-wayfellow/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/wuhanhao456/wus-wayfellow?display_name=tag&amp;sort=semver"></a>
  <a href="LICENSE"><img alt="PolyForm Noncommercial 1.0.0" src="https://img.shields.io/badge/license-PolyForm%20Noncommercial%201.0.0-8a2be2"></a>
  <img alt="NeoForge 1.21.1" src="https://img.shields.io/badge/NeoForge-1.21.1-e07b39">
  <img alt="Local MCP" src="https://img.shields.io/badge/MCP-local--first-6f42c1">
</p>

<p align="center">
  <a href="https://github.com/wuhanhao456/wus-wayfellow/releases/latest"><strong>Download</strong></a>
  · <a href="#quick-start">Quick start</a>
  · <a href="#documentation">Documentation</a>
  · <a href="README.zh-CN.md">简体中文</a>
</p>

wu's Wayfellow puts a companion NPC into your world. It has its own health, hunger, inventory and equipment. You talk to it in normal Minecraft chat, and it goes off to chop trees, mine, craft, build, fight and cast spells, then hands you the result in person.

The companion's hands and feet are a game-side executor, not a keyboard-and-mouse macro. The AI only interprets what you said, plans, and works out what to do after a failure. Every action is checked again in the game for permissions, recipes and safety before it runs. All services run on your own computer and listen on loopback by default.

## What it does

| Situation | What the companion does |
| --- | --- |
| Talking | Press `T` and speak; it answers with the persona you set |
| Working | Gathers, crafts, smelts, farms, fishes, sorts chests, builds and fights, then delivers items physically |
| Multi-step goals | Makes the missing tool, places the missing workstation, fetches the missing material, and keeps going until done |
| Interruptions | Pauses to fight or protect you, then resumes; work survives game and control-service restarts |
| Modpacks | Iron's Spells and Ars Nouveau casting, Sophisticated Storage/Backpacks, Create 6 logistics, claim-mod permissions |
| Recipes | Answers "how do I make this, where does it come from" from JEI and the server's recipe data |
| Custom look | Uses a Bedrock or YSM character model that other players on the server also see |
| Autonomy | Picks its own next step toward a long-term goal when idle, and replans after a failed task |
| Multiplayer | Every player on a dedicated server can have their own companion, within limits the server owner sets |

## Download

From [Releases](https://github.com/wuhanhao456/wus-wayfellow/releases):

- **`WusWayfellow-Portable-win-x64.zip`**: the Windows portable app with launcher, Node.js runtime, control service, Dashboard and game bridges. Extract it completely and run `WusWayfellow.exe`.
- **`WusWayfellow-AgentKit-*.zip`**: Skill and MCP configuration templates for an external AI agent.
- **`wayfellow-neoforge-1.21.1-*.jar`**: the NeoForge 1.21.1 mod, for manual installs on clients and servers.
- `wayfellow-forge-1.20.1-*.jar`: the older Forge 1.20.1 mod, maintained but no longer getting new features.
- `SHA256SUMS.txt`: checksums for every file.

The portable app is Windows-only. To run the control service, MCP and Dashboard from source on Ubuntu, see [docs/LINUX.zh-CN.md](docs/LINUX.zh-CN.md) (Chinese). To run the game on Windows with the control service and AI on another machine on the LAN, see [docs/REMOTE.zh-CN.md](docs/REMOTE.zh-CN.md) (Chinese).

## Quick start

1. Download the portable ZIP, check its SHA-256, extract it and run `WusWayfellow.exe`.
2. In the setup screen, pick HMCL and a NeoForge 1.21.1 instance, then set your player name, the companion's name and its persona. For a custom character model, see [docs/COMPANION-MODELS.zh-CN.md](docs/COMPANION-MODELS.zh-CN.md). In game, **Alt + G** opens the companion settings screen and holding **G** marks a block or entity for the AI to look at; see [docs/COMPANION-KEY.zh-CN.md](docs/COMPANION-KEY.zh-CN.md).
3. Let the launcher install the mod into that instance and start the game. Use a throwaway world the first time.
4. Open the Dashboard, pick an AI (below) and decide whether to turn on free chat and Smart AI. Back in the game, press `T` and talk.

The launcher only looks in a few fixed places (Desktop, Downloads, `%APPDATA%`) for HMCL, `.minecraft` and the Antigravity configuration. It never scans whole drives or reads account files, and every guess can be replaced with Browse.

## Choosing an AI

| Entry | Good for | Notes |
| --- | --- | --- |
| Codex | People already using Codex | Reuses the local Codex login, or a Codex-compatible API profile |
| Claude | Any Anthropic Messages API-compatible service | Gateways such as DeepSeek or Kimi go here if they speak that API |
| Antigravity | Letting an existing Antigravity conversation drive the companion | Binds one fixed conversation; game chat is forwarded to it |
| Hermes Agent | Nous Research Hermes users | [docs/HERMES-AGENT.zh-CN.md](docs/HERMES-AGENT.zh-CN.md) |
| DeepSeek harness (DSH) | DeepSeek agents run through `dsh` | [docs/DSH-AGENT.zh-CN.md](docs/DSH-AGENT.zh-CN.md) |

API keys stay in the local state directory, encrypted with DPAPI on Windows and with an owner-only key file on Linux. The Dashboard never sends plaintext keys back to the browser.

To avoid token costs, turn Smart AI off. Common commands (follow, recall, gather, deliver, craft, the build menu, mining for diamonds) are then handled by local parsers without calling a model. Free chat is a separate switch and still uses the model when it is on. Smart AI adds one planning call for complex requests; providers usually bill both the input and the output of that call.

## Using it from an external agent

Point the agent at `http://127.0.0.1:8765/mcp` (Streamable HTTP). For stdio-only agents, run the ZIP's `runtime/node.exe` with the absolute path to `apps/control-plane/dist/mcp-stdio.js`. Both talk to the running local app.

Start with `mc_get_context` to find the companion and read its surroundings. Use the same explicit `owner` for the controller lease and for actions. `mc_list_goals` recovers an existing objective, `mc_wait_task` waits for a result you depend on, and `mc_retry_task` retries the same task ID after you fix a retryable failure. The AgentKit guide has the details: [agent-kit/README.md](agent-kit/README.md).

## Documentation

Most in-depth guides are written in Chinese.

| Topic | Document |
| --- | --- |
| Full user guide (chat, commands, home, building, multiplayer, troubleshooting) | [docs/USER-GUIDE.zh-CN.md](docs/USER-GUIDE.zh-CN.md) |
| Autonomy and replanning | [docs/AUTONOMY.zh-CN.md](docs/AUTONOMY.zh-CN.md) |
| Magic mods and Sophisticated Storage | [docs/MAGIC-AND-SOPHISTICATED.zh-CN.md](docs/MAGIC-AND-SOPHISTICATED.zh-CN.md) |
| Modpack compatibility | [docs/MODPACK-COMPAT.zh-CN.md](docs/MODPACK-COMPAT.zh-CN.md) |
| Recipe and acquisition queries | [docs/RECIPE-QUERIES.zh-CN.md](docs/RECIPE-QUERIES.zh-CN.md) |
| Companion character models | [docs/COMPANION-MODELS.zh-CN.md](docs/COMPANION-MODELS.zh-CN.md) |
| Built-in skills and build templates | [docs/BUILTIN-SKILLS-AND-BUILDS.md](docs/BUILTIN-SKILLS-AND-BUILDS.md) |
| External agents (AgentKit) | [agent-kit/README.md](agent-kit/README.md) |
| Ubuntu / Linux | [docs/LINUX.zh-CN.md](docs/LINUX.zh-CN.md) |
| Remote mode (game and control service on two machines) | [docs/REMOTE.zh-CN.md](docs/REMOTE.zh-CN.md) |
| Live acceptance procedure | [docs/LIVE-ACCEPTANCE.md](docs/LIVE-ACCEPTANCE.md) |
| Packaging and releases | [docs/SINGLE-EXE-PACKAGING.md](docs/SINGLE-EXE-PACKAGING.md), [docs/RELEASING.zh-CN.md](docs/RELEASING.zh-CN.md) |

## Building from source

Node.js 24+ is required. The NeoForge mod needs Java 21; the Forge 1.20.1 mod needs Java 17.

```powershell
npm install
npm run build
npm run build:neoforge
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\start-companion.ps1 -SkipBuild -OpenDashboard
```

Default addresses: Dashboard `http://127.0.0.1:8765`, MCP `http://127.0.0.1:8765/mcp`, game bridge `ws://127.0.0.1:8765/bridge`. Local state (bridge token, encrypted AI settings, skills, build plans, task journal) lives in `%LOCALAPPDATA%\WusWayfellow`, or `~/.local/share/WusWayfellow` on Linux.

```powershell
npm test
npm run typecheck
npm run release:single-exe
npm run release:agent-kit
```

Release builds check package integrity and run local privacy scans. Published files must not contain API keys, endpoint profiles, bridge tokens, local state, account files, conversations, worlds, logs, screenshots or build-machine paths.

## Repository layout

| Path | Contents |
| --- | --- |
| `apps/control-plane` | Control service: HTTP API, WebSocket game bridge, MCP server, AI drivers |
| `apps/dashboard` | Web dashboard |
| `apps/portable-launcher` | Windows portable launcher and setup |
| `apps/single-exe-installer` | Single-file installer |
| `apps/mineflayer-worker` | Optional headless protocol bots (up to three) |
| `packages/protocol` | Shared message schemas |
| `mods/neoforge-1.21.1` | NeoForge 1.21.1 mod (main line) |
| `mods/forge-1.20.1` | Forge 1.20.1 mod (maintenance) |
| `agent-kit`, `.agents/skills` | Skill and configuration templates for external agents |

## License

wu's Wayfellow is licensed under the [PolyForm Noncommercial License 1.0.0](LICENSE). You may use, change and share it for any noncommercial purpose, including personal use, study, research, hobby projects and use by noncommercial organizations, as long as you pass on the license and its `Required Notice` lines. Commercial use needs separate permission from the author.

The project began as a fork of an MIT-licensed project by Hakurei. Code from that project is still used under the MIT License, and its copyright notice is kept in [NOTICE.md](NOTICE.md) and [LICENSES/MIT-Hakurei.txt](LICENSES/MIT-Hakurei.txt). The bundled Baritone JAR is LGPL-3.0 and the cat textures are CC0; see [NOTICE.md](NOTICE.md).

Minecraft is a trademark of Mojang, Codex of OpenAI and Claude of Anthropic. This project is not affiliated with any of them.

## Feedback

- Report bugs and request features with the [issue forms](https://github.com/wuhanhao456/wus-wayfellow/issues/new/choose).
- Read [CONTRIBUTING.md](CONTRIBUTING.md) before sending changes.
- Report security problems privately as described in [SECURITY.md](SECURITY.md).
