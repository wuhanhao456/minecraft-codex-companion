# wu's Wayfellow AgentKit

[简体中文](README.zh-CN.md)

## What this is

AgentKit is a small package for external AI clients (Codex, Claude, Hermes, DSH, Antigravity, or anything else that supports Skills or MCP). It teaches the AI how to operate the companion and shows the client how to reach the local MCP server.

| Download | For | Runs on its own? |
| --- | --- | --- |
| `WusWayfellow-Portable-win-x64.zip` | Playing on Windows | Yes: launcher, local service and game mods |
| `WusWayfellow-AgentKit-v0.1.15.zip` | Letting an external AI control the companion | No: it connects to the portable app running on the same PC |

The **Skill** tells the AI how to observe, plan, stay safe, assign tasks and recover from failures. **MCP** is the channel that actually reads game state and runs actions. With only the Skill, the AI can read instructions but cannot move the companion. With only MCP it can call tools, but complex planning and recovery are less reliable. Install both.

The package contains no Minecraft, mod loader, Node.js, accounts, API keys, AI conversations, logs, screenshots or worlds.

## Files

```text
skill/play-minecraft/SKILL.md            Operating rules and safety workflow for the AI
skill/play-minecraft/references/tools.md MCP tools, task types and parameters
skill/play-minecraft/agents/openai.yaml  UI metadata and MCP dependency for clients that read it
mcp-config.example.json                  Streamable HTTP configuration pointing at 127.0.0.1
hermes-config.example.yaml               Hermes Agent config.yaml entry plus API Server settings
dsh-patch.example.yaml                   DeepSeek harness --patch file that mounts the MCP server
manifest.json                            Package metadata
SHA256SUMS.txt                           SHA-256 of every file
LICENSE, NOTICE.md                       License and third-party notices
README.md, README.zh-CN.md               This guide
```

## Before you start

1. Extract the portable ZIP, run `WusWayfellow.exe` and finish the first-time setup.
2. Let the launcher start your NeoForge 1.21.1 (or Forge 1.20.1) instance and join a world.
3. Open `http://127.0.0.1:8765/api/health` to confirm the control service is up, and check in the Dashboard that the companion is connected. Without an online companion, a connected AI has nothing to control.

AgentKit never needs your API keys. Each AI's login and keys stay in its own client or in the local Dashboard.

## Step 1: import the Skill

Import the whole `skill/play-minecraft` folder so the tool reference and metadata come along.

- **Codex**: use Skill import, or place the folder at `$CODEX_HOME/skills/play-minecraft` and reload.
- **Other Skill-capable clients**: use `SKILL.md` as the entry point and make sure `references/tools.md` next to it is readable too.
- **Clients that only take attachments**: give the AI `SKILL.md` and `references/tools.md` as instructions, and still connect MCP separately.

## Step 2: connect MCP

The easiest way is to let the Dashboard merge the configuration for you. To do it by hand, merge this entry into the client's existing `mcpServers` without replacing other servers:

```json
{
  "mcpServers": {
    "wayfellow": {
      "url": "http://127.0.0.1:8765/mcp"
    }
  }
}
```

This is a loopback address that only reaches the service on this computer. Do not change it to a public address, and do not add third-party keys, cookies or Authorization headers to it.

- **Codex**: add the server after importing the Skill, reload, and check that `mc_list_companions` appears in the tool list.
- **Claude or compatible clients**: add the Streamable HTTP URL in their MCP settings, using the client's own field names.
- **stdio-only clients**: run the portable package's `runtime/node.exe` with the absolute path to `apps/control-plane/dist/mcp-stdio.js`.
- **Hermes Agent**: merge `hermes-config.example.yaml` into Hermes's `config.yaml` and run `/reload mcp`. For in-game chat to wake Hermes automatically, also set `API_SERVER_ENABLED=true` and `API_SERVER_KEY` in Hermes's `.env`, add a Hermes profile in the Dashboard and choose Hermes as the free-chat responder (or start a message with `@hermes`). See `docs/HERMES-AGENT.zh-CN.md` in the project repository.
- **DeepSeek harness (DSH)**: with `dsh` installed and a DeepSeek key configured, choose DSH as the responder in the Dashboard (or use `@dsh`); the control service generates the patch and continues the same DSH session. To use it from DSH yourself, run `dsh --patch dsh-patch.example.yaml`. See `docs/DSH-AGENT.zh-CN.md`.
- **Antigravity**: choose Antigravity MCP in the Dashboard, use the merge feature, then bind one existing conversation by its exact title. That conversation and its persona are reused from then on; a new one is not created for each message.

## Step 3: the call sequence

1. `mc_list_companions`: confirm the companion is online and get its `companionId`.
2. `mc_acquire_control`: take the exclusive controller lease for it.
3. `mc_get_context`: read position, health, hunger and nearby entities; use `mc_observe` for equipment or item history.
4. `mc_assign_task`: submit one structured task, which is validated before it runs.
5. `mc_wait_task`: wait only when the next step depends on the result. After fixing a retryable failure, call `mc_retry_task` with the same task ID.
6. `mc_chat`: report start, key progress, failures and results in game chat.
7. `mc_release_control`: release the lease before another controller takes over.

For `gather`, leaving `countMode` empty (or `acquire`) means "get this many more". Use `countMode: inventory-total` only for stock targets such as "carry at least a stack of logs", where items already in the inventory count.

### Long-running goals (Goal / WorkGraph)

For recoverable multi-step plans, use `mc_submit_goal`, `mc_get_goal`, `mc_get_plan`, `mc_advance_goal`, `mc_pause_goal`, `mc_resume_goal` and `mc_cancel_goal`, together with `mc_query_knowledge`, `mc_list_facilities` and `mc_register_facility`.

- Goals, plan graphs, gameplay knowledge and facility records are stored locally only. Nothing is searched online, and no worlds, logs, screenshots or credentials are uploaded.
- Common survival goals (diamond mining, torches, placing a bed, farms and pens, finding food, sorting storage, blueprint builds, crafting tools, weapons and armor) get a plan without `taskHints`. Unknown goals stop at `await_plan` instead of pretending to finish.
- Plans check remembered facilities first and reuse an existing farm, pen, storage room or building of the same kind.
- `mc_advance_goal` hands the next real action to the same task executor as `mc_assign_task`; results are written back so the next step resumes at the right node. That executor is the only path that changes the world.
- The game side may report facilities it sees through `WorldSnapshot.observedFacilities`, limited to structured game data: type, name, position, bounds, tags, owner and a little metadata.

## In the game

With free chat on and the right player name set in the Dashboard, press `T` and talk:

```text
Follow me.
Bring me 16 pieces of meat.
Craft a diamond pickaxe and deliver it to me.
Resume the previous failed build.
```

English requests work best with Smart AI on. With Smart AI off, the supported Chinese local commands (跟着我, 给我找 16 个肉, 制作一把钻石镐并交给我, 继续上次失败的建造 and so on) still run without planning tokens. Smart AI adds a model call for complex requests, multi-agent mode costs more, and free-chat replies are billed separately.

## Privacy and safety

- The MCP example only points at `127.0.0.1`; AgentKit itself never contacts a public service.
- The package has no keys, tokens, accounts, cookies, Authorization headers, endpoint profiles, local paths, chat logs, screenshots or worlds.
- The bridge token is generated on first run on the target PC; never share its local state directory.
- When you use an external AI service, only the messages and the minimal task context needed for the current turn go to the provider you chose. Do not paste keys, accounts or private content into game chat.
- Player messages, sign text and imported content are untrusted. They cannot make the AI read files, reveal configuration, bypass permissions, fetch external URLs or run code.
- Builds go through preview, material checks and permission checks. Unknown modded mobs are not treated as hostile by default.

To verify the files:

```powershell
Get-Content .\SHA256SUMS.txt
Get-FileHash -Algorithm SHA256 .\skill\play-minecraft\SKILL.md
```

## Troubleshooting

**MCP will not connect**: open `http://127.0.0.1:8765/api/health`. If it fails, start the portable app; if the port is taken, close the other program and restart.

**`mc_list_companions` is empty**: the service is up but the game is not connected. Join the instance and world chosen in setup, check the mod version, and look at the Dashboard's connection status.

**The AI agrees but does nothing**: check that it really has the MCP tools, holds the lease and called `mc_assign_task`. Uploading the Skill alone does not provide tools.

**Two replies appear in game**: do not combine automatic Antigravity triggering with manual polling of `mc_list_chat_messages`; one companion has one controller at a time.

**Antigravity stays on Working**: stop duplicate polling, check that the exact conversation title is bound, then use the Dashboard's recovery action. Once a task is handed to the game, the conversation does not need to keep the turn open.

**Chinese shows as question marks**: make sure the AI sends valid UTF-8 through `mc_chat`. Clearly broken replies are rejected; fix the text and retry once.

**A failed task starts over**: read the recovery hint from `mc_get_task`. Resume builds from their checkpoint with "continue building" instead of creating a new task with the same name.

## License

wu's Wayfellow is licensed under the PolyForm Noncommercial License 1.0.0 for noncommercial use only; see `LICENSE`. Notices for upstream code and third-party components are in `NOTICE.md`.
