# NeoForge 1.21.1 port of the Forge NPC runtime

Since bridge 0.3.0 this module ships the same in-world NPC, task engine,
network protocol, renderer and live fixtures as `mods/forge-1.20.1`.

## Source layout

| Code | Where it lives |
| --- | --- |
| Loader-neutral client bridge (`client/**` except `ClientBridgeEvents`) | Shared: compiled from `../forge-1.20.1/src/main/java` |
| NPC runtime (`forge/**`), `MinecraftCodexBridge`, `client/ClientBridgeEvents` | Ported copy in this module's `src/main/java` (same package and class names) |
| Unit tests | Shared from `../forge-1.20.1/src/test/java`; a test with a copy in `src/test/java` here overrides the Forge one |
| Mod machine adapters | `forge/machine` (NeoForge only for now) |

Package and class names were kept identical to the Forge module so a fix in
one copy can be carried to the other with a plain diff.

## API mapping used by the port

| Forge 1.20.1 | NeoForge 1.21.1 |
| --- | --- |
| `SimpleChannel` (`minecraft_codex_bridge:npc`) | `CustomPacketPayload` `npc_client` / `npc_server`, registrar version `3` (plus `model_up` / `model_down` for model bundles) |
| `ForgeRegistries`, `RegistryObject` | `Registries`/`BuiltInRegistries`, `DeferredHolder` |
| `getCapability(ITEM_HANDLER)` on the NPC | `RegisterCapabilitiesEvent` → `Capabilities.ItemHandler.ENTITY` |
| `NetworkHooks.openScreen` | `ServerPlayer#openMenu(provider, buf -> …)` |
| `TickEvent.PlayerTickEvent` (END) | `PlayerTickEvent.Post` |
| `LivingHurtEvent` | `LivingIncomingDamageEvent` |
| `EntityItemPickupEvent` | `ItemEntityPickupEvent.Pre` |
| `EventPriority.MONITOR` | `EventPriority.LOWEST` |
| `ToolActions` | `ItemAbilities` |
| Item NBT (`getTag`, `getOrCreateTag`, `ItemStack.of`, `save`) | Data components via `ItemStackCompat` |
| `Recipe#getId`, `getRecipes()` of `Recipe` | `RecipeHolder` via `RecipeCompat` |
| `EnchantmentHelper.getEnchantments`, `isCurse` | `stack.getEnchantments()`, `EnchantmentTags.CURSE` |
| `getAttributeModifiers(slot)` | `ItemStackCompat.attributeSum` (item modifiers only, as before) |
| `FoodProperties#getSaturationModifier` | `ItemStackCompat.saturationModifier` (1.21 stores absolute saturation) |
| `minecraft:scute` | `minecraft:turtle_scute` |

## Machine access (AE2 / Mekanism / Create / IE)

`MachineAccessRegistry.open(level, pos, side, actor)` tries providers by priority
and returns the first that applies. All mod adapters use reflection, so the
bridge has no build dependency on these mods and an adapter that no longer
matches an installed mod simply falls through to the next layer.

| Priority | Provider | What it does |
| --- | --- | --- |
| 100 | `ae2` (if AE2 is loaded) | Resolves the grid behind any ME block; reads, extracts and inserts through `IStorageService`; plans and submits crafting jobs through `ICraftingService` with the owner as action source |
| 110 | `mekanism` | `IMekanismInventory#getInventorySlots(null)` with `AutomationType.MANUAL` (GUI-level access, side configuration untouched); roles from slot classes; progress and energy |
| 120 | `create` | Splits basin and millstone into input and output handlers so ingredients are never taken |
| 130 | `immersiveengineering` | Walks the connected blocks of a multiblock and gathers the item handlers of its ports |
| 1000 | `neoforge:item_handler` | Any block with the item-handler capability; unsided handler or every face; slot roles probed; fluid tanks and energy read only |
| 10000 | `gui-menu` | Builds the block entity's own server-side menu for a FakePlayer (owner profile) and works on its non-player slots; closed after each operation |

NPC tasks using the registry live in `forge/MachineTaskRunner`:
`inspect-machine`, `machine-collect` (also picks up matching drops within 3
blocks of the machine), `machine-feed` and `me-request`, plus the Create 6
logistics tasks `logistics-stock` and `logistics-request` (Stock Ticker orders,
see `forge/machine/CreateLogistics` and `docs/MODPACK-COMPAT.zh-CN.md`). The
bridge reports the `machines` capability on NeoForge only.

`forge/CompanionIdentity` decides the profile every companion FakePlayer uses
(interaction proxy and spell caster): the owner's, also while the owner is
offline, so FTB Chunks and Open Parties and Claims apply the owner's team and
party permissions. `CodexNpcEntity` implements `OwnableEntity` for the same
reason.

## Magic mods (Iron's Spells 'n Spellbooks, Ars Nouveau)

`forge/magic` adapts Iron's Spells 3.x and Ars Nouveau 5.x reflectively (both
are All Rights Reserved: only runtime calls, no code, jars or assets copied).
Each NPC owns a `FakePlayer` with the owner's profile (`CompanionMagic.caster()`)
that holds a copy of the spell book while casting, so the mods see a real player:
their mana, cooldowns, cast events, claims and summon ownership apply. Spells
that land on the caster (heals, buffs, Ars `Self`) are cast with the NPC as
caster and charged to the same mana pool. The NPC is not pickable while a spell
resolves, and `MagicEvents` stops the companion's own projectiles from hitting
it and its spells from hurting the owner. `MagicSpellPolicy` holds the pure
rules (roles, ranges, blocked spells, server limits, combat choice) and is unit
tested. Tasks: `inspect-magic`, `cast-spell`; `combat` takes `useSpells` and
`useScrolls`. The bridge reports the `magic` capability when either mod is
installed. See `docs/MAGIC-AND-SOPHISTICATED.zh-CN.md`.

## Sophisticated Storage and Backpacks

`forge/storage` reads Sophisticated storages through the inventory their GUI
shows (`IStorageWrapper.getInventoryHandler`). `StorageContainers.of` turns a
Sophisticated chest, barrel, shulker box or placed backpack into a `Container`
(`ItemHandlerContainer`), so home storage, store, retrieve and provisioning use
them; deposits and withdrawals go through the handler's own insert/extract.
`organize-storage` presses their own sort instead of rewriting their slots.
`inspect-machine` lists slot use, stack limit, sort order and upgrades.
`BackpackTaskRunner` adds `inspect-backpack`, `backpack-store` and
`backpack-take` for backpacks the NPC carries; the owner's backpacks
(inventory, armor and Curios) are read only. Capability: `backpacks`.
`EquipmentTaskRunner` adds `inspect-equipment`, `equip-curio` and
`unequip-curio` (capability `equipment`). The NPC gets Curios slots from
`data/minecraft_codex_bridge/curios/entities`, read and written through
`forge/equipment/CuriosBridge` (reflection, no build dependency).
`CompanionMagic.mirrorEquipment` copies armor, hands, Curios, the virtual
Iron's spellbook slot and potion-effect modifiers onto the caster FakePlayer,
which never ticks; `ForgeModEvents.addPlayerAttributes` gives the NPC the
modded attributes players have.

## Dedicated servers

`CompanionServerPolicy` (NeoForge only) reads `config/minecraft-codex-companion-server.json`
on dedicated servers: player allowlist, companion limit, creative-material rule,
task cooldown, speech broadcast radius, chunk force-loading, live-fixture
permission and spellcasting (`allowSpellcasting`, `allowBlockAlteringSpells`,
`spellBlacklist`, `maxSpellLevel`). Each `CodexNpcEntity` keeps its own `BridgeConfig` copy (name,
material mode, food reserve, saved in NBT); the client sends them in the
`ensure` payload under `settings`. Single-player and LAN worlds skip the policy.

## Not verified in this port

The build and the unit tests run in CI-like conditions, but no live
game session was started. The machine adapters were written against the public
AE2 19, Mekanism 10.7, Create 6 and IE 12 APIs from memory and have not been run
against those mods yet. Further, dragon mod adapters (Book of Dragons, Saints
Dragons) target 1.20.1 builds and stay inert unless matching 1.21.1 builds
exist, and the vehicle mixin, renderer and menu need an in-game check. The magic
and Sophisticated adapters were written against the 1.21.1 source of Iron's
Spells, Ars Nouveau and Sophisticated Core/Storage/Backpacks but have not been
run in a live game yet.

## Custom companion models (Bedrock / YSM)

`forge/model` reads Bedrock geometry and animation files and Yes Steve Model
folders or zips (`ysm.json` spec 2, or YSM 1.x `main.json`), packs the parts it
uses into a normalized bundle (`codex-model.json`), and hosts the Molang
interpreter. It has no client imports, so the server validates uploads with the
same parser. `CompanionModelSync` stores bundles under
`codex-companion-models/cache/<sha256>.zip`, puts the hash on the entity
(`CodexNpcEntity#modelHash`) and serves downloads in chunks.

`forge/client/model` bakes the geometry (Blockbench/GeckoLib axis conventions),
plays YSM-named animations (`CompanionAnimator`) and draws through
`CompanionSwitchModel`, which `CodexNpcRenderer` uses for both the catgirl and
custom models. The `/companionmodel` client command picks a model from
`config/minecraft-codex-companion/models`. Encrypted `.ysm` files are refused.
See `docs/COMPANION-MODELS.zh-CN.md`.

## Companion key, settings screen and marks

`forge/client/ui` registers the companion key (default G, rebindable).
`CompanionKeyEvents` reads raw key and mouse events, because a `KeyMapping`
lookup misses the key while Alt is held: Alt + key opens
`forge/client/settings/CompanionSettingsScreen`, and holding the key toggles a
mark through `forge/client/mark/ClientMarks`. Client-only preferences live in
`config/minecraft-codex-companion-client.json` (`ClientUiConfig`), because the
launcher rewrites the bridge config on every start.

The settings screen renders descriptors (`forge/settings/SettingsSchema`, the
same shape as `settingsDescriptorSchema` in the protocol) from four sources:
the local bridge config, the client UI config, the control program
(`settings-request` over the bridge WebSocket, only after the control program
announced the `settings` feature) and the server policy
(`server-settings-get/set` over `CodexNetwork`; `ServerSettingsService` lets
operators, or the host of a single-player or LAN world, edit it).

Marks ask the server for details with `mark-inspect`; `forge/mark/MarkInspector`
checks range, line of sight and `markContainerContents` before it reads
containers, tanks or energy. The client adds the marks to every snapshot as
`markedTargets` and sends `mark-event` messages when the control program
announced the `marks` feature. See `docs/COMPANION-KEY.zh-CN.md`.
