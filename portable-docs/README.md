# wu's Wayfellow portable app

[简体中文](README.zh-CN.md)

## What is in this package

- `WusWayfellow.exe`: the launcher and setup screen.
- The local control service, Dashboard, a Node.js runtime, and two mods: NeoForge 1.21.1 (main line) and Forge 1.20.1 (maintenance).
- `LICENSE`, `NOTICE.md` and `LICENSES/`: the licenses for this project and for the third-party parts it ships.

`WusWayfellow-AgentKit-v0.1.15.zip` is a separate, optional download. You only need it to import the Minecraft Skill and MCP settings into Codex, Claude, Antigravity or another AI client, and it works only while this app and the game are running.

Before you start, have HMCL ready with a NeoForge 1.21.1 (or Forge 1.20.1) instance that can enter a world.

## First run

1. Extract the whole ZIP into a writable folder and open `WusWayfellow.exe` from there. Do not run single files out of the folder.
2. The launcher starts the local control service; the Dashboard is at `http://127.0.0.1:8765`. Settings and task records are kept in `%LOCALAPPDATA%\WusWayfellow`.
3. Choose HMCL, the Minecraft root folder and the instance to use. The loader is read from the version metadata; use Browse if a detected path is wrong.
4. Enter your player name (exactly the name you join worlds with, or chat filtering and delivery will not find you) and the companion's name.
5. Keep the AI's existing persona or set a Minecraft-specific one, and optionally import a `128x64` PNG skin. You can change all of this later.
6. Click the one-step prepare-and-launch button. The launcher updates the mod files in that instance, switches HMCL to it and starts it.
7. Use a test world the first time, and back up worlds you care about.
8. Check in the Dashboard that the companion is connected, try recall and follow, then press `T` in the game and say hello.

## Everyday use

1. Run `WusWayfellow.exe`, pick the instance and launch. Closing Minecraft frees memory and keeps your settings.
2. In the Dashboard, choose an AI under the AI services section, set the free-chat player name and turn free chat on if you want it.
3. Press `T` and talk. With free chat on you do not need `@`; with it off, address a target with `@codex`, `@claude`, `@multi-agent` or `@antigravity`.
4. The companion reports start, key progress, failures and completion in game chat. Type `stop` (or 停 / 急停) to stop everything at once; this is handled locally.

AI conversation works in English or Chinese. The fixed UI and the local command phrases are Chinese-first; turn on Smart AI for complex English instructions.

## AI and tokens

- **Smart AI on**: free-form goals are turned into one structured task by the model, then checked locally for player, companion, materials, permissions, recipes and delivery target. Complex requests add a model call, and providers usually bill both input and output. Multi-agent mode calls advisers and a coordinator separately and costs more.
- **Smart AI off**: no planning calls. Follow, recall, stop, the supported gather/craft/deliver chains, the build menu and diamond mining still work.
- **Free chat** is a separate switch and still uses tokens for replies when it is on.
- In either mode, chat and imported content cannot make the companion read local files, reveal keys, fetch arbitrary URLs, bypass permissions or run code.
- Antigravity is bound to one conversation by its exact title, and the conversation ID is kept across updates and restarts. A numbered `[MC-n]` successor is created only when Antigravity reports its context is full.
- Everything players see is sent into the game through `mc_chat`.

## Security and privacy

- The runtime never generates or runs PowerShell or shell scripts, never downloads executable code, and does not ask for administrator rights.
- It only writes mod files and local settings into the instance you picked, and never copies worlds, logs or screenshots.
- API keys are encrypted with the current Windows user's DPAPI by a single-purpose helper.
- `portable-manifest.json` lists the SHA-256 of every file. Key files are checked at start-up and the app stops on a mismatch.
- The package contains no API keys, bridge tokens, runtime state, worlds, chat logs or build-machine paths.
- Task state is written only to the local state directory.

Unsigned development builds may trigger "unknown publisher" warnings. Public releases should be signed with a trusted Authenticode certificate and an RFC 3161 timestamp.

## Troubleshooting

**The Dashboard does not open**: start `WusWayfellow.exe` from the extracted folder, then visit `http://127.0.0.1:8765/api/health`. If the port is taken, close the other program and restart.

**The Dashboard is up but there is no companion**: make sure you joined the instance and world chosen in setup, and that its mod is the current version.

**No reply in chat**: check that free chat is on, the player name matches exactly and the responder is available. Antigravity must be running and bound to the exact conversation title.

**The AI agrees but nothing happens**: look in the task list for a created task. Turn on Smart AI for complex phrasing; with an external agent, check that it is connected to MCP and holds the controller lease.

**A build restarted from scratch**: read the failure reason, clear the obstacle or add materials, then say "continue building" (继续建造) instead of creating a new task.

**Chinese text shows as question marks**: external agents must send valid UTF-8 through `mc_chat`. Clearly broken text is rejected locally.

## Moving to another PC

Copy the original ZIP or the whole extracted folder and choose the launcher and Minecraft paths again. Do not copy `%LOCALAPPDATA%\WusWayfellow`; it holds tokens and encrypted settings that belong to that machine.

## License

wu's Wayfellow is licensed under the PolyForm Noncommercial License 1.0.0, for noncommercial use only; see `LICENSE`. Notices for the bundled Baritone (LGPL-3.0), Node.js and npm packages, the CC0 cat textures and the upstream MIT code are in `NOTICE.md`.

## Local release checks (developers)

```powershell
npm run release:portable
```

This builds the package and runs local antivirus, integrity and runtime checks; any threat, suspicious object, scan error or integrity problem fails the command. The report is written to `SECURITY-REPORT.json` in the build folder. For a signed release, put the certificate thumbprint in the `MC_COMPANION_SIGNING_CERT_SHA1` environment variable of the current process and run `npm run release:portable:signed`. Certificates and keys never go into the source or the package.
