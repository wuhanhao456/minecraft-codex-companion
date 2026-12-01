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
| `SimpleChannel` (`minecraft_codex_bridge:npc`) | `CustomPacketPayload` `npc_client` / `npc_server`, registrar version `2` |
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
blocks of the machine), `machine-feed` and `me-request`. The bridge reports the
`machines` capability on NeoForge only.

## Dedicated servers

`CompanionServerPolicy` (NeoForge only) reads `config/minecraft-codex-companion-server.json`
on dedicated servers: player allowlist, companion limit, creative-material rule,
task cooldown, speech broadcast radius, chunk force-loading and live-fixture
permission. Each `CodexNpcEntity` keeps its own `BridgeConfig` copy (name,
material mode, food reserve, saved in NBT); the client sends them in the
`ensure` payload under `settings`. Single-player and LAN worlds skip the policy.

## Not verified in this port

The build and the unit tests run in CI-like conditions, but no live
game session was started. The machine adapters were written against the public
AE2 19, Mekanism 10.7, Create 6 and IE 12 APIs from memory and have not been run
against those mods yet. Further, dragon mod adapters (Book of Dragons, Saints
Dragons) target 1.20.1 builds and stay inert unless matching 1.21.1 builds
exist, and the vehicle mixin, renderer and menu need an in-game check.
