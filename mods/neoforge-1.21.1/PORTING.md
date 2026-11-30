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

`MachineAccessRegistry.open(level, pos, side)` tries providers by priority:
mod adapters (`MOD_ADAPTER_PRIORITY`), then the built-in NeoForge item-handler
capability (`CAPABILITY_PRIORITY`), then an optional GUI fallback
(`GUI_FALLBACK_PRIORITY`). The task engine does not call it yet; new
machine tasks should go through this registry.

## Dedicated servers

`CompanionServerPolicy` (NeoForge only) reads `config/minecraft-codex-companion-server.json`
on dedicated servers: player allowlist, companion limit, creative-material rule,
task cooldown, speech broadcast radius, chunk force-loading and live-fixture
permission. Each `CodexNpcEntity` keeps its own `BridgeConfig` copy (name,
material mode, food reserve, saved in NBT); the client sends them in the
`ensure` payload under `settings`. Single-player and LAN worlds skip the policy.

## Not verified in this port

The build and the 520 unit tests run in CI-like conditions, but no live
game session was started: dragon mod adapters (Book of Dragons, Saints
Dragons) target 1.20.1 builds and stay inert unless matching 1.21.1 builds
exist, and the vehicle mixin, renderer and menu need an in-game check.
