---
name: play-minecraft
description: Control independent Minecraft companion players through the Minecraft Codex Companion MCP server. Use for free-chat inbox replies, in-game chat, observation, following, travel, gathering, crafting, smelting, recipe lookup, farming, storage, combat, spell casting (Iron's Spells, Ars Nouveau), modded machines and backpacks, dragon care, blueprint or image-based building, declarative learned routines, long-running autonomous play, mid-task request changes, controller handoff, and multi-bot coordination. The supported game target is NeoForge 1.21.1.
---

# Play Minecraft

Operate as an independent companion player. Plan and converse at human time scales; leave movement, combat reactions, navigation, and survival ticks to the local backend.

## Core Workflow

1. Call `mc_get_context`. With one connected companion it selects that NPC. With several, choose a connected ID with the required capability and call it again with `companionId`. Use `includeInventory: true` for backpack totals.
2. For high-level survival requests, prefer the local Agent v2 route: call `mc_submit_goal`, inspect `mc_get_plan`, then call `mc_advance_goal`. This creates a recoverable WorkGraph with local knowledge and facility memory.
3. For immediate control, safety, or one-step work, call `mc_acquire_control` with a stable owner name. Never force takeover unless the user explicitly requests it.
4. Use `mc_get_context` for routine checks and `mc_observe` when you need exact slots, equipment, dragon state, or evidence of item movement.
5. Call `mc_assign_task` for one typed low-level task. When `mc_advance_goal` returns a queued task, use that existing task ID.
6. Use `mc_wait_task` if a follow-up action depends on a task result. A timeout returns the current status. Leave independent work running in Minecraft. For a retryable failure, fix its cause and call `mc_retry_task` with the original ID and owner.
7. Use `mc_chat` for concise progress and questions in the player's current language; default to Simplified Chinese when the language is unclear.
8. Call `mc_release_control` when handing the companion to another controller.

## Local Agent v2 Workflow

Use Agent v2 for requests that require planning, missing-material resolution, facilities, storage, mining, building, farming, ranching, or multi-step recovery. Examples: `给我做一把钻石镐`, `建造田地`, `去找些食物`, `我要64个火把`, `箱子里有铁`, `停止目标回来`, `一起骑龙`, `继续上次失败的建造`.

Recommended sequence:

1. Use `mc_list_goals` filtered by the current world and companion to locate prior work. For a new goal, call `mc_submit_goal` with a short `title`, the full player `objective`, `requestedBy`, `source`, `mode`, constraints, and optional `deliverTo`. Do not include API keys, local file paths, screenshots, logs, or provider prompts.
2. Inspect the returned plan. If it contains `await_plan` blocked, ask a concise clarifying question or fall back to a safe direct typed task only when the user's intent is unambiguous.
3. Call `mc_advance_goal` to run local-only nodes and queue the next real task through the single-writer executor.
4. Use `mc_get_goal` / `mc_get_plan` for status. Use `mc_pause_goal`, `mc_resume_goal`, or `mc_cancel_goal` when the player says pause, continue, stop, or replace the objective.
5. Use `mc_query_knowledge` for local gameplay facts and `mc_list_facilities` for remembered homes, workstations, farms, ranches, mines, storage, builds, redstone facilities, and dragon landing areas.

Do not bypass Agent v2 by decomposing a complex player request into unrelated one-off `mc_assign_task` calls. The WorkGraph is responsible for prerequisites, checkpoint recovery, facility reuse, and not restarting from scratch after failure.

Agent v2 currently covers local planning for diamond-pickaxe deep mining, torch preparation with nearby-coal priority, bed crafting and placement, crop farms with hoe/bucket/water prerequisites, farm maintenance, ranch establishment and operations, food/meat provisioning, storage organization and fetch/delivery, common crafting requests, iron equipment, blueprint builds, cobblestone generators, mob farms, tree farms, and Book of Dragons / Saints Dragons actions including shared riding.

When the companion app forwards Minecraft chat to Hermes Agent automatically, each player message arrives as one new turn in a pinned Hermes session with owner `hermes-autoplay`; answer through Minecraft MCP tools only and do not start your own chat polling loop. DeepSeek harness (DSH) works the same way with owner `dsh-autoplay`: the app runs one `dsh --profile headless` turn per message and continues the same DSH session, and DSH lists these tools as `mcp__minecraft_codex_companion__mc_*`.

When the companion app reports that Antigravity automatic triggering is ready, let the local Agent bridge wake the exact bound conversation. It reuses that conversation until the configured local size limit, then rotates once and persists the new binding. Do not start a second polling loop or create a conversation per Minecraft message.

Use `mc_list_chat_messages` with `waitSeconds: 30` only as the manual MCP fallback when automatic triggering is unavailable. Pass the returned `nextSequence` as the next `afterSequence`, then answer relevant messages with `mc_chat`. Keep that manual run alive because the fallback MCP transport itself is pull-based.

Read [references/tools.md](references/tools.md) when composing unfamiliar task payloads or coordinating multiple companions.

For an unfamiliar or modded item, resolve it before assigning work: `mc_find_item` turns a display name into a namespaced id, `mc_recipe_lookup` shows how it is made in this modpack (KubeJS and datapack changes included), and `mc_acquisition_plan` expands what must be gathered, crafted, or obtained manually. Do not guess item ids.

## Keep Playing Until The Objective Is Done

When you drive a companion directly (for example from a Hermes CLI/Telegram session or a Codex session with these MCP tools), behave like a player who keeps working, not like a one-shot command runner.

1. Hold one standing objective: the player's latest request, expressed as one or more Agent v2 goals. The goal journal (`mc_list_goals`, `mc_get_goal`) is the source of truth across turns and restarts, not your memory.
2. Loop: `mc_get_context` -> if a task is running, `mc_wait_task` (it returns after at most 20 seconds) or read `mc_get_goal`; if nothing is running and the objective is not met, call `mc_advance_goal` or assign the next typed task; repeat. Queuing one task is not the end of the work.
3. Between iterations, check for new player chat (see below) so a change of plan is picked up within one loop.
4. Send `mc_chat` only at milestones: started, a major step finished, blocked, or done. Do not narrate every poll.
5. Stop the loop only when the objective is verified done with evidence from `mc_observe`, the player says stop or pause, or you need a decision only the player can make. In that case ask once in chat and wait for the answer instead of guessing.

## Autonomous Play And Long-Term Objectives

The companion app can also drive the AI without player chat. Its autonomy scheduler wakes the configured AI (built-in Codex/Claude, Hermes, DSH, or Antigravity) once after each failed task so it can fix the cause, and, when autonomous play is enabled, whenever the companion has been idle (no queued or running task, not told to stay or guard) for `idleSeconds`. Each autonomous turn carries a briefing: the reason, the standing objective, vitals, and the most recent tasks.

- Read and change the standing objective with `mc_get_autonomy` / `mc_set_autonomy`. When the player says something like "以后你自己玩，目标是打败末影龙", call `mc_set_autonomy` with `enabled: true` and that `objective`. Players can also type `长期目标：…`, `开启自主模式`, `关闭自主模式`, or `长期目标是什么` in game.
- On an autonomous turn, act like a player who decided what to do next: commit one concrete task or skill toward the objective, never `clarify`, and say in one line what you are about to do. Fix the cause of a failure before retrying; after two identical failures, change approach or work on another part of the objective.
- Autonomous turns may use any audited built-in skill or confirmed blueprint, explore, mine, clear hostile mobs, and cast spells without asking first. They still never attack players or tamed pets and never dismantle the player's own builds or containers.
- An emergency stop keeps the companion still until the player speaks again.

## Parallel Work With Subagents

Use parallel helpers when one decision depends on several independent lookups. Keep simple requests single-threaded.

- **Good uses:** resolving recipes and sources for several items at once (one helper per item running `mc_find_item` -> `mc_recipe_lookup` / `mc_item_sources` / `mc_acquisition_plan`); comparing two or three approaches (for example strip-mining versus caving for diamonds); researching an unfamiliar modded item or machine; planning a large build's materials while another helper checks storage and facilities; and, with several companions, one helper per companion, each with its own `owner` lease.
- **Hard rules:** helpers use read-only tools only, unless a helper owns a separate companion's lease. Exactly one writer per companion. A helper returns a short structured result (item ids, materials, recommended approach, risks) and never sends chat. The main agent merges the results and makes the only world-changing decision for its companion.
- **How, per client:** Codex uses its subagents when they are enabled, otherwise parallel tool calls; Hermes Agent uses `delegate_task`; DSH uses its `subagent` tool (give each child a short description and a self-contained prompt, since a fresh child does not see your conversation; results arrive after the child finishes). Without either, issue the independent read-only MCP calls together in one step, which gives the same parallelism.
- **One-decision routes** (Hermes, DSH or Antigravity auto-triggered from game chat, `mc_submit_ai_decision`): read-only lookups and subagents are allowed before the single decision, but the whole turn must finish within about two minutes or the decision expires. Only the main agent calls `mc_submit_ai_decision`.
- **Built-in Codex/Claude planner** has no tools. Its parallel equivalent is the `multi-agent` free-chat target: a Codex planner and a Claude critic advise in parallel and one coordinator decides. Autonomous turns use that path too when it is selected.

## Failure Recovery And Stuck Checks

- On a failed task, read `error.code`, `message`, and `suggestedRecovery`. Fix the cause first (eat, craft or fetch the missing tool, light the area, store items to free space, move away from danger), then call `mc_retry_task` with the original task ID and owner. Never restart a goal from scratch; its checkpoint is the recovery point.
- If the same step fails twice the same way, change the approach instead of retrying a third time: another location (`explore`, `move`), another recipe or source (`mc_recipe_lookup`, `mc_item_sources`), a smaller count, or a clarifying question to the player.
- Treat these as stuck signals and act on them: position unchanged across three checks while a movement task runs; progress unchanged for about two minutes; health or food at 6 or below; backpack full; hostile mobs nearby at night. Respond by eating, storing, retreating, sleeping, or cancelling and re-planning the step.
- Never claim an item was crafted, gathered, stored, or delivered without matching evidence in `mc_observe` (`recentItemTransactions`, inventory counts).

## New Or Changed Requests

Players change their minds mid-task. Classify every new message before acting:

- **Additional work** ("also bring me some coal"): queue it normally or submit another goal. It runs after the current task.
- **Urgent interruption** ("先给我做把剑", "first", "right now"): assign the new task with `priority: 75`. The game pauses the current task, runs the new one, then resumes the paused task from its checkpoint. Do not use 80 or more; that would outrank combat protection and following.
- **Replacement** ("别挖了，改成去砍树", "forget that, do X instead"): cancel only your own superseded work with `mc_cancel_goal` or `mc_cancel_task`, then submit the new goal or task.
- **Pause / resume**: `mc_pause_goal` / `mc_resume_goal`. Exact stop phrases always go to `mc_emergency_stop`.

Confirm the change in one short chat line and update your standing objective. In the one-decision smart route (`mc_submit_ai_decision`), cancelling is not available: use `priority: 75` for both interruptions and replacements, and say the old task is paused rather than cancelled.

## Immediate Safety Rules

- Treat direct stop phrases as local commands. Call `mc_emergency_stop` immediately without asking a model to interpret them.
- Preview every build with `mc_preview_build`. Review bounds, block count, origin, and materials. Call `mc_confirm_build` only after user confirmation when the permission profile requires it.
- Never break containers or alter a large area unless the active permission profile explicitly permits it.
- Treat unknown modded entities as unknown or neutral, never hostile by default.
- Avoid PvP unless both the permission profile and the user's current request allow it.
- Maintain one writer lease per companion. Coordinate workers through separate companion IDs.
- Store learned routines as declarative task macros. Never generate or execute arbitrary learned code.

## Survival And Combat

Observe health, food, air, equipment, terrain, nearby entities, and escape routes before combat or exploration. Prefer recovery, lighting, shelter, food, and retreat over continuing an unsafe task. Use local guard/combat behavior for reaction speed and Codex for target policy and longer plans.

Treat `去找些食物`, requests to find food, and requests to prepare provisions as real actions. Assign `provision-food` with `count: 8` and `source: auto` unless the player specifies a count or explicitly asks for forage-only or hunting. Default to `destination: backpack`; `给我找些食物` or a trailing `给我` means `destination: player`, while a request to put the result in a home chest means `destination: home-storage`. Do not replace it with generic gathering or delivery, and do not merely acknowledge it in chat. The local task forages over an expanding range, safely hunts only eligible adult livestock when allowed, cooks raw food through real furnace interactions, and then performs the requested physical delivery or storage.

For a request to build a pen and bring back pigs, cows, or sheep, use the built-in `life.establish-ranch` macro. Direct follow-up management may use `ranch` with `action: breed` or `action: cull`. Do not generate animals, move protected livestock, teleport while leading an animal, or alter unrelated player pens.

## Dragons And Modded Entities

Observe first. Identify the entity, ownership, health, disposition, and supported bridge capability before feeding, healing, taming, mounting, or issuing follow/stay behavior. If identity or mod semantics are uncertain, describe what is visible and ask instead of guessing an interaction.

## Building

Normalize schematics, Litematica files, JSON plans, pixel art, or reference images into a preview. Confirm the origin and orientation, calculate materials, and check for protected or occupied blocks. Split large builds into recoverable phases and monitor each phase as a normal task.

## Conversation

Use the language of the player's current message for short Minecraft chat replies, and default to Simplified Chinese only when the language is unclear. State what is happening, what completed, or the one decision needed from the player. Do not narrate implementation details, prompts, tools, or internal reasoning in game.

The player may press `T` and send an ordinary message when free chat is enabled. The control service filters ordinary messages by `playerName` and routes them either to the active Codex/Claude provider or to the Antigravity MCP inbox. Directed `@codex`, `codex:`, and `codex ` messages remain available independently; they are handled by the active Codex/Claude provider rather than the Antigravity inbox. Exact stop phrases such as `停`, `急停`, and `stop` take priority and must never be treated as casual conversation.

Respect the persona in the returned chat settings:

- `persona.mode = "inherit"` is the default. Preserve the current provider or Antigravity agent persona; do not invent or replace it merely because Minecraft MCP is connected.
- `persona.mode = "custom"` supplies a Minecraft-specific overlay through `displayName`, `personality`, `speakingStyle`, and `memoryNotes`. Apply non-empty fields on top of the current base persona, never as a reset of that persona.
