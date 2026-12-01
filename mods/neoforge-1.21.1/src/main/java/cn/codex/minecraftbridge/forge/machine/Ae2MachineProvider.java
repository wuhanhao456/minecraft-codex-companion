package cn.codex.minecraftbridge.forge.machine;

import cn.codex.minecraftbridge.forge.machine.MachineAccess.CraftRequest;
import cn.codex.minecraftbridge.forge.machine.MachineAccess.CraftState;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Future;
import java.util.function.Predicate;

/**
 * Applied Energistics 2 adapter (AE2 19.x on NeoForge 1.21.1), reflection only.
 *
 * <p>AE2 terminals talk to the client through custom packets, so neither item handlers nor
 * menu slots reach the network contents. This provider resolves the grid behind any ME block
 * the companion stands next to (cable, terminal, interface, drive, ...) and uses the public
 * storage and crafting services. Every operation carries an action source for the player the
 * companion works for, so AE2's own access rules apply.
 */
final class Ae2MachineProvider implements MachineAccess.Provider {
    static final String ID = "ae2";
    static final int MAX_LISTED_KEYS = 64;
    private static final String NODE_HOST = "appeng.api.networking.IInWorldGridNodeHost";

    @Override
    public Optional<MachineAccess> open(ServerLevel level, BlockPos position, @Nullable Direction side) {
        return open(level, position, side, null);
    }

    @Override
    public Optional<MachineAccess> open(ServerLevel level, BlockPos position, @Nullable Direction side, @Nullable ServerPlayer actor) {
        if (!level.isLoaded(position)) return Optional.empty();
        BlockEntity blockEntity = level.getBlockEntity(position);
        if (!Reflect.isInstance(NODE_HOST, blockEntity)) return Optional.empty();
        try {
            Api api = Api.load();
            Object node = gridNode(api, blockEntity, side);
            if (node == null) return Optional.empty();
            Object grid = Reflect.call(api.node, node, "getGrid");
            if (grid == null) return Optional.empty();
            Object source = actor == null
                ? Reflect.callStatic(api.actionSource, "empty")
                : Reflect.callStatic(api.actionSource, "ofPlayer", actor);
            return Optional.of(new Access(api, level, position, node, grid, source));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            return Optional.empty();
        }
    }

    private static @Nullable Object gridNode(Api api, Object host, @Nullable Direction side) throws ReflectiveOperationException {
        List<Direction> order = new ArrayList<>();
        order.add(side);
        for (Direction direction : Direction.values()) if (direction != side) order.add(direction);
        if (side != null) order.add(null);
        for (Direction direction : order) {
            Object node;
            try {
                node = Reflect.call(api.nodeHost, host, "getGridNode", direction);
            } catch (ReflectiveOperationException | RuntimeException unsupportedSide) {
                continue;
            }
            if (node != null && Reflect.call(api.node, node, "getGrid") != null) return node;
        }
        return null;
    }

    /** Resolved AE2 API types; loading fails as a whole when AE2 changed incompatibly. */
    private record Api(
        Class<?> nodeHost,
        Class<?> node,
        Class<?> grid,
        Class<?> storageService,
        Class<?> storage,
        Class<?> craftingService,
        Class<?> itemKey,
        Class<?> key,
        Class<?> actionSource,
        Class<?> simulationRequester,
        Class<?> plan,
        Class<?> submitResult,
        Class<?> link,
        Object modulate,
        Object simulate,
        Object reportMissing
    ) {
        static Api load() throws ClassNotFoundException {
            return new Api(
                require("appeng.api.networking.IInWorldGridNodeHost"),
                require("appeng.api.networking.IGridNode"),
                require("appeng.api.networking.IGrid"),
                require("appeng.api.networking.storage.IStorageService"),
                require("appeng.api.storage.MEStorage"),
                require("appeng.api.networking.crafting.ICraftingService"),
                require("appeng.api.stacks.AEItemKey"),
                require("appeng.api.stacks.AEKey"),
                require("appeng.api.networking.security.IActionSource"),
                require("appeng.api.networking.crafting.ICraftingSimulationRequester"),
                require("appeng.api.networking.crafting.ICraftingPlan"),
                require("appeng.api.networking.crafting.ICraftingSubmitResult"),
                require("appeng.api.networking.crafting.ICraftingLink"),
                requireEnum("appeng.api.config.Actionable", "MODULATE"),
                requireEnum("appeng.api.config.Actionable", "SIMULATE"),
                requireEnum("appeng.api.networking.crafting.CalculationStrategy", "REPORT_MISSING_ITEMS")
            );
        }

        private static Class<?> require(String name) throws ClassNotFoundException {
            return Reflect.type(name).orElseThrow(() -> new ClassNotFoundException(name));
        }

        private static Object requireEnum(String type, String constant) throws ClassNotFoundException {
            Object value = Reflect.enumConstant(type, constant);
            if (value == null) throw new ClassNotFoundException(type + "." + constant);
            return value;
        }
    }

    private static final class Access implements MachineAccess, MachineAccess.CraftingSupport {
        private final Api api;
        private final ServerLevel level;
        private final BlockPos position;
        private final Object node;
        private final Object grid;
        private final Object source;

        private Access(Api api, ServerLevel level, BlockPos position, Object node, Object grid, Object source) {
            this.api = api;
            this.level = level;
            this.position = position.immutable();
            this.node = node;
            this.grid = grid;
            this.source = source;
        }

        @Override
        public String providerId() {
            return ID;
        }

        @Override
        public ServerLevel level() {
            return level;
        }

        @Override
        public BlockPos position() {
            return position;
        }

        @Override
        public List<SlotView> slots() {
            List<ItemCount> items = itemCounts();
            items.sort(Comparator.comparingLong(ItemCount::count).reversed());
            List<SlotView> views = new ArrayList<>();
            for (int index = 0; index < Math.min(MAX_LISTED_KEYS, items.size()); index++) {
                ItemCount entry = items.get(index);
                ItemStack stack = toStack(entry.key(), (int) Math.min(Integer.MAX_VALUE, entry.count()));
                views.add(new SlotView(index, stack, SlotRole.INPUT_OUTPUT));
            }
            return views;
        }

        @Override
        public ItemStack extract(Predicate<ItemStack> filter, int maxCount, boolean simulateOnly) {
            if (maxCount <= 0) return ItemStack.EMPTY;
            for (ItemCount entry : itemCounts()) {
                ItemStack prototype = toStack(entry.key(), 1);
                if (prototype.isEmpty() || !filter.test(prototype)) continue;
                long wanted = Math.min(maxCount, prototype.getMaxStackSize() * 36L);
                long taken = extractKey(entry.key(), wanted, simulateOnly);
                if (taken > 0) return prototype.copyWithCount((int) taken);
            }
            return ItemStack.EMPTY;
        }

        @Override
        public ItemStack insert(ItemStack stack, boolean simulateOnly) {
            if (stack.isEmpty()) return ItemStack.EMPTY;
            try {
                Object key = Reflect.callStatic(api.itemKey, "of", stack);
                if (key == null) return stack.copy();
                Object inserted = Reflect.call(api.storage, storage(), "insert", key, (long) stack.getCount(),
                    simulateOnly ? api.simulate : api.modulate, source);
                long count = inserted instanceof Number number ? number.longValue() : 0L;
                return stack.copyWithCount((int) Math.max(0, stack.getCount() - count));
            } catch (ReflectiveOperationException | RuntimeException failed) {
                return stack.copy();
            }
        }

        @Override
        public Optional<MachineStatus> status() {
            boolean active = Reflect.callOptional(node, "isActive").map(Boolean.TRUE::equals).orElse(false);
            return Optional.of(new MachineStatus(active, -1.0D, -1, -1));
        }

        @Override
        public Optional<CraftingSupport> crafting() {
            return Optional.of(this);
        }

        @Override
        public boolean canCraft(ItemStack prototype) {
            try {
                Object key = Reflect.callStatic(api.itemKey, "of", prototype);
                if (key == null) return false;
                Object craftingService = Reflect.call(api.grid, grid, "getCraftingService");
                return Boolean.TRUE.equals(Reflect.call(api.craftingService, craftingService, "isCraftable", key));
            } catch (ReflectiveOperationException | RuntimeException failed) {
                return false;
            }
        }

        @Override
        public CraftRequest request(ItemStack prototype, int count, @Nullable ServerPlayer actor) {
            try {
                Object key = Reflect.callStatic(api.itemKey, "of", prototype);
                if (key == null) return failed("物品无法转换为 ME 物品键");
                Object craftingService = Reflect.call(api.grid, grid, "getCraftingService");
                Object requester = Proxy.newProxyInstance(
                    api.simulationRequester.getClassLoader(),
                    new Class<?>[]{api.simulationRequester},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getActionSource" -> source;
                        case "getGridNode" -> node;
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> args != null && args.length == 1 && proxy == args[0];
                        case "toString" -> "CodexCompanionCraftRequester";
                        default -> null;
                    }
                );
                Object future = Reflect.call(api.craftingService, craftingService, "beginCraftingCalculation",
                    (Level) level, requester, key, (long) count, api.reportMissing);
                if (!(future instanceof Future<?> calculation)) return failed("AE2 没有返回合成计算");
                return new Ae2CraftRequest(api, craftingService, calculation, source);
            } catch (ReflectiveOperationException | RuntimeException failed) {
                return failed("AE2 合成请求失败：" + failed.getClass().getSimpleName());
            }
        }

        private long extractKey(Object key, long amount, boolean simulateOnly) {
            try {
                Object taken = Reflect.call(api.storage, storage(), "extract", key, amount,
                    simulateOnly ? api.simulate : api.modulate, source);
                return taken instanceof Number number ? number.longValue() : 0L;
            } catch (ReflectiveOperationException | RuntimeException failed) {
                return 0L;
            }
        }

        private Object storage() throws ReflectiveOperationException {
            Object storageService = Reflect.call(api.grid, grid, "getStorageService");
            return Reflect.call(api.storageService, storageService, "getInventory");
        }

        private record ItemCount(Object key, long count) {
        }

        private List<ItemCount> itemCounts() {
            List<ItemCount> items = new ArrayList<>();
            try {
                Object storageService = Reflect.call(api.grid, grid, "getStorageService");
                Object counter = Reflect.call(api.storageService, storageService, "getCachedInventory");
                if (!(counter instanceof Iterable<?> entries)) return items;
                for (Object value : entries) {
                    if (!(value instanceof Object2LongMap.Entry<?> entry)) continue;
                    if (!api.itemKey.isInstance(entry.getKey()) || entry.getLongValue() <= 0) continue;
                    items.add(new ItemCount(entry.getKey(), entry.getLongValue()));
                }
            } catch (ReflectiveOperationException | RuntimeException failed) {
                return items;
            }
            return items;
        }

        private ItemStack toStack(Object key, int count) {
            try {
                Object stack = Reflect.call(api.itemKey, key, "toStack", Math.max(1, count));
                return stack instanceof ItemStack itemStack ? itemStack : ItemStack.EMPTY;
            } catch (ReflectiveOperationException | RuntimeException failed) {
                return ItemStack.EMPTY;
            }
        }
    }

    private static CraftRequest failed(String detail) {
        return new CraftRequest() {
            @Override
            public CraftState poll() {
                return CraftState.FAILED;
            }

            @Override
            public String detail() {
                return detail;
            }

            @Override
            public void cancel() {
            }
        };
    }

    private static final class Ae2CraftRequest implements CraftRequest {
        private final Api api;
        private final Object craftingService;
        private final Future<?> calculation;
        private final Object source;
        private CraftState state = CraftState.CALCULATING;
        private String detail = "";
        private @Nullable Object link;

        private Ae2CraftRequest(Api api, Object craftingService, Future<?> calculation, Object source) {
            this.api = api;
            this.craftingService = craftingService;
            this.calculation = calculation;
            this.source = source;
        }

        @Override
        public CraftState poll() {
            try {
                if (state == CraftState.CALCULATING && calculation.isDone()) submit(calculation.get());
                if (state == CraftState.RUNNING && link != null) {
                    if (Boolean.TRUE.equals(Reflect.call(api.link, link, "isCanceled"))) {
                        state = CraftState.FAILED;
                        detail = "AE2 合成任务被取消";
                    } else if (Boolean.TRUE.equals(Reflect.call(api.link, link, "isDone"))) {
                        state = CraftState.DONE;
                    }
                }
            } catch (Exception failed) {
                state = CraftState.FAILED;
                detail = "AE2 合成失败：" + failed.getClass().getSimpleName();
            }
            return state;
        }

        private void submit(Object plan) throws ReflectiveOperationException {
            if (plan == null) {
                state = CraftState.FAILED;
                detail = "AE2 没有可用的合成方案";
                return;
            }
            if (Boolean.TRUE.equals(Reflect.call(api.plan, plan, "simulation"))) {
                state = CraftState.FAILED;
                detail = "AE2 合成缺少材料：" + describeMissing(Reflect.call(api.plan, plan, "missingItems"));
                return;
            }
            Object result = Reflect.call(api.craftingService, craftingService, "submitJob", plan, null, null, false, source);
            if (result == null || !Boolean.TRUE.equals(Reflect.call(api.submitResult, result, "successful"))) {
                Object error = result == null ? null : Reflect.call(api.submitResult, result, "errorCode");
                state = CraftState.FAILED;
                detail = "AE2 拒绝提交合成任务" + (error == null ? "" : "：" + error);
                return;
            }
            link = Reflect.call(api.submitResult, result, "link");
            state = CraftState.RUNNING;
        }

        private String describeMissing(@Nullable Object missing) {
            if (!(missing instanceof Iterable<?> entries)) return "未知";
            List<String> parts = new ArrayList<>();
            for (Object value : entries) {
                if (parts.size() >= 5) break;
                if (!(value instanceof Object2LongMap.Entry<?> entry)) continue;
                String name = String.valueOf(entry.getKey());
                if (api.itemKey.isInstance(entry.getKey())) {
                    try {
                        Object stack = Reflect.call(api.itemKey, entry.getKey(), "toStack", 1);
                        if (stack instanceof ItemStack itemStack) name = BuiltInRegistries.ITEM.getKey(itemStack.getItem()).toString();
                    } catch (ReflectiveOperationException | RuntimeException ignored) {
                        // Keep the key's own description.
                    }
                }
                parts.add(name + "×" + entry.getLongValue());
            }
            return parts.isEmpty() ? "未知" : String.join("，", parts);
        }

        @Override
        public String detail() {
            return detail;
        }

        @Override
        public void cancel() {
            calculation.cancel(false);
            if (link != null) {
                try {
                    Reflect.call(api.link, link, "cancel");
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // Already finished or AE2 does not allow cancelling it.
                }
            }
        }
    }
}
