package io.github.wuhanhao456.wayfellow.forge;

import io.github.wuhanhao456.wayfellow.forge.machine.MachineAccess;
import io.github.wuhanhao456.wayfellow.forge.machine.CreateLogistics;
import io.github.wuhanhao456.wayfellow.forge.machine.MachineAccessRegistry;
import io.github.wuhanhao456.wayfellow.forge.machine.Reflect;
import io.github.wuhanhao456.wayfellow.forge.storage.SophisticatedStorage;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemStackHandler;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * NPC tasks for modded machines, built on {@link MachineAccessRegistry}:
 * {@code inspect-machine}, {@code machine-collect}, {@code machine-feed} and {@code me-request};
 * and for Create 6 logistics networks through a Stock Ticker ({@link CreateLogistics}):
 * {@code logistics-stock} and {@code logistics-request}.
 *
 * <p>The runner decides what to do; {@link NpcTaskEngine} owns navigation, progress reports
 * and the item ledger, and calls {@link #tick} once per server tick while the task is active.
 */
final class MachineTaskRunner {
    static final double REACH = 4.0D;
    static final int DROP_PICKUP_RADIUS = 3;
    static final int POLL_INTERVAL_TICKS = 20;
    /** Extra distance past {@link #REACH} before an arrived NPC must walk back, so it does not jitter at the edge. */
    static final double REACH_SLACK = 1.0D;

    sealed interface Step permits Approach, Progress, Done, Failed {
    }

    /** Walk to {@code target}; call {@link #arrived()} once within {@link #REACH}. */
    record Approach(BlockPos target) implements Step {
    }

    record Progress(double value, String message, int moved) implements Step {
    }

    record Done(String message, int moved) implements Step {
    }

    record Failed(String message, String code, int moved) implements Step {
    }

    private final String kind;
    private final JsonObject spec;
    private final WayfellowNpcEntity npc;
    private final MachineTaskPolicy.Request request;
    private final @Nullable Predicate<ItemStack> filter;
    private @Nullable BlockPos target;
    private boolean arrived;
    private int moved;
    private int waitedTicks;
    private @Nullable MachineAccess.CraftRequest craft;
    private @Nullable MachineAccess.CraftState craftState;
    /** An ME job was submitted before a save and reload; re-attach to it before ordering again. */
    private boolean resumeCraft;
    /** A Create logistics order went out (possibly before a reload); packages are on their way. */
    private boolean logisticsOrdered;
    private int logisticsOrderedCount;
    private int logisticsMovedAtOrder;
    private @Nullable String logisticsAddress;

    /** A Create order that went out: how many items, the item count already moved then, and the address. */
    record LogisticsOrder(int orderedCount, int movedAtOrder, String address) {
        JsonObject toJson() {
            JsonObject json = new JsonObject();
            json.addProperty("orderedCount", orderedCount);
            json.addProperty("movedAtOrder", movedAtOrder);
            json.addProperty("address", address);
            return json;
        }

        static @Nullable LogisticsOrder fromJson(@Nullable com.google.gson.JsonElement value) {
            if (value == null || !value.isJsonObject()) return null;
            JsonObject json = value.getAsJsonObject();
            if (!json.has("orderedCount") || !json.has("address")) return null;
            String address = json.get("address").getAsString();
            if (address.isBlank()) return null;
            int movedAt = json.has("movedAtOrder") ? json.get("movedAtOrder").getAsInt() : 0;
            return new LogisticsOrder(Math.max(0, json.get("orderedCount").getAsInt()), Math.max(0, movedAt), address);
        }
    }

    private MachineTaskRunner(
        String kind, JsonObject spec, WayfellowNpcEntity npc, MachineTaskPolicy.Request request, int alreadyMoved, boolean resumeCraft,
        @Nullable LogisticsOrder restoredOrder
    ) {
        this.kind = kind;
        if (restoredOrder != null) {
            // The exact order from before the reload: same amount, same address, never ordered again.
            this.logisticsOrdered = true;
            this.logisticsOrderedCount = restoredOrder.orderedCount();
            this.logisticsMovedAtOrder = restoredOrder.movedAtOrder();
            this.logisticsAddress = restoredOrder.address();
        }
        this.moved = Math.max(0, alreadyMoved);
        this.resumeCraft = resumeCraft;
        this.spec = spec;
        this.npc = npc;
        this.request = request;
        this.filter = request.itemSelector() == null ? null : selector(request.itemSelector());
        this.target = request.position() == null ? null : BlockPos.containing(
            request.position()[0], request.position()[1], request.position()[2]);
    }

    static boolean handles(String kind) {
        return MachineTaskPolicy.KINDS.contains(kind);
    }

    /**
     * @param alreadyMoved items this task already moved before a save and reload (the work's
     *     persisted checkpoint), so a resumed task only moves what is still missing
     * @param resumeCraft the task had an ME crafting job in flight when it was saved
     */
    static MachineTaskRunner start(
        String kind, JsonObject spec, WayfellowNpcEntity npc, int alreadyMoved, boolean resumeCraft, @Nullable LogisticsOrder restoredOrder
    ) {
        return new MachineTaskRunner(kind, spec, npc, MachineTaskPolicy.request(kind, spec), alreadyMoved, resumeCraft, restoredOrder);
    }

    /** The Create order this task placed, persisted with the work so a reload waits for exactly that order. */
    @Nullable LogisticsOrder logisticsOrder() {
        if (!logisticsOrdered || logisticsAddress == null) return null;
        return new LogisticsOrder(logisticsOrderedCount, logisticsMovedAtOrder, logisticsAddress);
    }

    /** True while an ME crafting job this task ordered may still be running; persisted with the work. */
    boolean craftOutstanding() {
        if (isLogistics()) return (logisticsOrdered || resumeCraft) && moved < request.count();
        if (craft == null) return resumeCraft;
        return craftState != MachineAccess.CraftState.DONE && craftState != MachineAccess.CraftState.FAILED;
    }

    void arrived() {
        arrived = true;
    }

    void cancel() {
        if (craft != null) craft.cancel();
    }

    Step tick() {
        if (!(npc.level() instanceof ServerLevel level)) return new Failed("NPC 不在服务端世界", "NPC_UNAVAILABLE", moved);
        Optional<String> invalid = MachineTaskPolicy.validate(kind, request);
        if (invalid.isPresent()) return new Failed(invalid.get(), "INVALID_MACHINE_TASK", moved);
        ServerPlayer owner = npc.owner();
        if (isLogistics() && !CreateLogistics.available()) {
            return new Failed("没有安装 Create 6，或其物流接口与适配版本（6.0.x）不一致", "CREATE_LOGISTICS_UNAVAILABLE", moved);
        }
        if (target == null) {
            target = isLogistics() ? findStockTicker(level) : findMachine(level, owner);
            if (target == null) return new Failed(MachineTaskPolicy.notFoundMessage(kind, request), "MACHINE_NOT_FOUND", moved);
        }
        // A paused task can resume after the NPC walked elsewhere: never touch the machine from afar.
        if (arrived && npc.position().distanceTo(Vec3.atCenterOf(target)) > REACH + REACH_SLACK) arrived = false;
        if (!arrived) return new Approach(target);
        if (isLogistics()) {
            if (!CreateLogistics.isStockTicker(level, target)) {
                return new Failed("目标位置 " + target.toShortString() + " 不是 Create 仓储监视器（Stock Ticker）", "MACHINE_UNSUPPORTED", moved);
            }
            return "logistics-stock".equals(kind) ? logisticsStock(level, target) : logisticsRequest(level, target);
        }
        Optional<MachineAccess> opened = MachineAccessRegistry.open(level, target, null, owner);
        if (opened.isEmpty()) return new Failed("目标位置 " + target.toShortString() + " 不是可读取的机器", "MACHINE_UNSUPPORTED", moved);
        MachineAccess machine = opened.get();
        return switch (kind) {
            case "inspect-machine" -> new Done(describe(machine), 0);
            case "machine-collect" -> collect(level, machine);
            case "machine-feed" -> feed(machine);
            case "me-request" -> meRequest(machine);
            default -> new Failed("不支持的机器任务：" + kind, "UNSUPPORTED_TASK", moved);
        };
    }

    private Step collect(ServerLevel level, MachineAccess machine) {
        int before = moved;
        if (waitedTicks % POLL_INTERVAL_TICKS == 0) {
            moved += pullFrom(machine, request.count() - moved);
            if (request.includeDrops() && moved < request.count()) moved += pickUpDrops(level, request.count() - moved);
        }
        int gained = moved - before;
        if (moved >= request.count()) return new Done("已从 " + label(machine) + " 取出 " + moved + " 个产物", gained);
        // Full only when something matches but no matching product fits; another product may still merge.
        if (machine.extract(fitsBackpack(), 1, true).isEmpty()
            && cannotHold(machine.extract(filter == null ? stack -> true : filter, 1, true))) {
            return moved > 0
                ? new Done("背包已满，已从 " + label(machine) + " 取出 " + moved + " 个产物", gained)
                : new Failed("NPC 背包已满，无法取出机器产物", "INVENTORY_FULL", gained);
        }
        if (waitedTicks < request.waitTicks()) {
            waitedTicks++;
            return new Progress(moved / (double) request.count(),
                "正在等待 " + label(machine) + " 产出，已取 " + moved + "/" + request.count(), gained);
        }
        if (moved > 0) return new Done("已从 " + label(machine) + " 取出 " + moved + " 个产物（机器内没有更多）", gained);
        return new Failed(label(machine) + " 里没有可取出的产物", "MACHINE_OUTPUT_EMPTY", gained);
    }

    private Step feed(MachineAccess machine) {
        ItemStackHandler inventory = npc.inventory();
        int available = 0;
        for (int slot = 0; slot < WayfellowNpcEntity.BACKPACK_SIZE; slot++) {
            ItemStack stack = inventory.getStackInSlot(slot);
            if (!stack.isEmpty() && filter != null && filter.test(stack)) available += stack.getCount();
        }
        if (available <= 0 && moved == 0) return new Failed("NPC 背包里没有 " + request.itemSelector(), "ITEM_NOT_IN_INVENTORY", 0);
        int fed = 0;
        for (int slot = 0; slot < WayfellowNpcEntity.BACKPACK_SIZE && moved + fed < request.count(); slot++) {
            ItemStack stack = inventory.getStackInSlot(slot);
            if (stack.isEmpty() || filter == null || !filter.test(stack)) continue;
            int wanted = Math.min(stack.getCount(), request.count() - moved - fed);
            ItemStack offer = stack.copyWithCount(wanted);
            int accepted = wanted - machine.insert(offer, true).getCount();
            if (accepted <= 0) continue;
            ItemStack taken = inventory.extractItem(slot, accepted, false);
            ItemStack rest = machine.insert(taken, false);
            if (!rest.isEmpty()) returnToBackpack(rest);
            fed += taken.getCount() - rest.getCount();
        }
        moved += fed;
        if (moved <= 0) return new Failed(label(machine) + " 不接受 " + request.itemSelector(), "MACHINE_REJECTED_ITEM", 0);
        return new Done("已向 " + label(machine) + " 放入 " + moved + " 个 " + request.itemSelector(), fed);
    }

    private Step meRequest(MachineAccess machine) {
        int before = moved;
        if (craft == null || waitedTicks % POLL_INTERVAL_TICKS == 0) moved += pullFrom(machine, request.count() - moved);
        int gained = moved - before;
        if (moved >= request.count()) return new Done("已从 ME 网络取出 " + moved + " 个 " + request.itemSelector(), gained);
        ItemStack wanted = prototype();
        if (wanted.isEmpty() && filter != null) wanted = machine.extract(filter, 1, true);
        if (cannotHold(wanted)) {
            return moved > 0
                ? new Done("背包已满，已从 ME 网络取出 " + moved + " 个 " + request.itemSelector(), gained)
                : new Failed("NPC 背包已满，无法从 ME 网络取物", "INVENTORY_FULL", gained);
        }
        Optional<MachineAccess.CraftingSupport> crafting = machine.crafting();
        if (!request.craft() || crafting.isEmpty()) {
            return new Failed(missingMessage(), "ME_ITEM_MISSING", gained);
        }
        if (craft == null && resumeCraft) {
            resumeCraft = false;
            ItemStack prototype = prototype();
            Optional<MachineAccess.CraftRequest> resumed = prototype.isEmpty() ? Optional.empty() : crafting.get().resume(prototype);
            if (resumed.isPresent()) {
                craft = resumed.get();
                craftState = MachineAccess.CraftState.RUNNING;
                return new Progress(moved / (double) request.count(), "已接上读档前的 ME 合成任务", gained);
            }
        }
        if (craft == null) {
            ItemStack prototype = prototype();
            if (prototype.isEmpty()) return new Failed("ME 合成需要具体物品 ID，不能是标签", "ME_CRAFT_NEEDS_ITEM_ID", gained);
            if (!crafting.get().canCraft(prototype)) return new Failed(missingMessage() + "，且网络里没有它的合成样板", "ME_ITEM_MISSING", gained);
            craft = crafting.get().request(prototype, request.count() - moved, npc.owner());
            craftState = MachineAccess.CraftState.CALCULATING;
            return new Progress(moved / (double) request.count(), "已向 ME 网络下单合成 " + (request.count() - moved) + " 个 " + request.itemSelector(), gained);
        }
        if (++waitedTicks > request.waitTicks()) {
            return new Failed("等待 ME 合成超时，已取出 " + moved + "/" + request.count(), "ME_CRAFT_TIMEOUT", gained);
        }
        if (waitedTicks % POLL_INTERVAL_TICKS != 0) return new Progress(moved / (double) request.count(), "等待 ME 合成", gained);
        MachineAccess.CraftState state = craft.poll();
        craftState = state;
        if (state == MachineAccess.CraftState.FAILED) return new Failed(craft.detail(), "ME_CRAFT_FAILED", gained);
        String phase = state == MachineAccess.CraftState.CALCULATING ? "ME 网络正在计算合成" : "ME 网络正在合成";
        return new Progress(moved / (double) request.count(), phase + "，已取出 " + moved + "/" + request.count(), gained);
    }

    private boolean isLogistics() {
        return kind.startsWith("logistics-");
    }

    /** A player stand-in with the companion's identity (its owner's profile), for Create's network lock. */
    private FakePlayer actor(ServerLevel level) {
        FakePlayer player = FakePlayerFactory.get(level, CompanionIdentity.profile(npc));
        player.setPos(npc.getX(), npc.getY(), npc.getZ());
        return player;
    }

    private Step logisticsStock(ServerLevel level, BlockPos ticker) {
        if (!CreateLogistics.mayUse(level, ticker, actor(level))) {
            return new Failed("这个 Create 物流网络已上锁，主人没有使用权限", "LOGISTICS_LOCKED", 0);
        }
        List<CreateLogistics.Stock> stock = CreateLogistics.stock(level, ticker);
        List<String> entries = new ArrayList<>();
        for (CreateLogistics.Stock entry : stock) {
            if (filter != null && !filter.test(entry.prototype())) continue;
            if (entries.size() >= MachineTaskPolicy.MAX_DESCRIBED_ENTRIES) {
                entries.add("…");
                break;
            }
            entries.add(itemId(entry.prototype()) + "×" + (entry.count() == Long.MAX_VALUE ? "无限" : String.valueOf(entry.count())));
        }
        String head = "Create 物流网络（仓储监视器 @ " + ticker.toShortString() + "）";
        String address = CreateLogistics.lastAddress(level, ticker);
        String tail = address.isEmpty() ? "" : "；上次下单地址：" + address;
        if (entries.isEmpty()) {
            return new Done(head + (filter == null ? "：网络里没有物品" : "：没有 " + request.itemSelector()) + tail, 0);
        }
        return new Done(head + "：" + String.join("，", entries) + tail, 0);
    }

    /**
     * Orders through the Stock Ticker like a player at a Stock Keeper, then collects the packages
     * addressed to the order's address that show up near the companion or the ticker.
     */
    private Step logisticsRequest(ServerLevel level, BlockPos ticker) {
        ItemStack wanted = prototype();
        if (wanted.isEmpty()) return new Failed("Create 物流下单需要具体物品 ID", "LOGISTICS_NEEDS_ITEM_ID", 0);
        if (logisticsAddress == null) {
            String address = request.address() != null ? request.address() : CreateLogistics.lastAddress(level, ticker);
            if (address.isBlank()) {
                return new Failed("请指定包裹送达地址（address），或先在这个仓储监视器上手动下一次单", "LOGISTICS_NEEDS_ADDRESS", 0);
            }
            logisticsAddress = address;
        }
        if (resumeCraft && !logisticsOrdered) {
            // Ordered before a save that predates the stored order details: only collect, never order twice.
            resumeCraft = false;
            logisticsOrdered = true;
            logisticsOrderedCount = request.count() - moved;
            logisticsMovedAtOrder = moved;
        }
        if (!logisticsOrdered) {
            if (!CreateLogistics.mayUse(level, ticker, actor(level))) {
                return new Failed("这个 Create 物流网络已上锁，主人没有使用权限", "LOGISTICS_LOCKED", 0);
            }
            if (cannotHold(wanted)) return new Failed("NPC 背包已满，无法接收包裹", "INVENTORY_FULL", 0);
            int needed = request.count() - moved;
            long available = CreateLogistics.count(level, ticker, wanted);
            if (available <= 0) {
                return new Failed("Create 物流网络里没有 " + request.itemSelector(), "LOGISTICS_ITEM_MISSING", 0);
            }
            int amount = (int) Math.min(needed, available);
            if (!CreateLogistics.order(level, ticker, wanted, amount, logisticsAddress)) {
                return new Failed("Create 没有接受订单（网络里没有能打包这些物品的包装机）", "LOGISTICS_ORDER_REJECTED", 0);
            }
            logisticsOrdered = true;
            logisticsOrderedCount = amount;
            logisticsMovedAtOrder = moved;
            String partial = amount < needed ? "（网络里只有 " + amount + " 个）" : "";
            return new Progress(moved / (double) request.count(),
                "已在仓储监视器下单 " + amount + " 个 " + request.itemSelector() + "，送往地址 " + logisticsAddress + partial, 0);
        }
        int before = moved;
        if (waitedTicks % POLL_INTERVAL_TICKS == 0) moved += collectPackages(level, ticker, wanted);
        int gained = moved - before;
        int received = moved - logisticsMovedAtOrder;
        if (moved >= request.count() || received >= logisticsOrderedCount) {
            return new Done("已收到 Create 包裹，取出 " + moved + " 个 " + request.itemSelector(), gained);
        }
        if (++waitedTicks > request.waitTicks()) {
            String message = "等待包裹超时：已收到 " + received + "/" + logisticsOrderedCount + " 个，包裹寄往地址 "
                + logisticsAddress + "，可能送到了 " + request.radius() + " 格范围以外";
            return moved > 0 ? new Done(message, gained) : new Failed(message, "LOGISTICS_DELIVERY_TIMEOUT", gained);
        }
        return new Progress(Math.min(1.0D, received / (double) Math.max(1, logisticsOrderedCount)),
            "等待寄往 " + logisticsAddress + " 的包裹，已收到 " + received + "/" + logisticsOrderedCount, gained);
    }

    /**
     * Opens every package addressed to this order's address that holds the wanted item and lies
     * within reach: dropped package items, package entities and packages waiting in the ports
     * Create delivers to (frogports, postboxes) around the companion and the ticker. Returns wanted
     * items received.
     */
    private int collectPackages(ServerLevel level, BlockPos ticker, ItemStack wanted) {
        String address = logisticsAddress;
        if (address == null) return 0;
        Predicate<ItemStack> ours = box -> CreateLogistics.addressedTo(box, address)
            && CreateLogistics.contents(box).stream().anyMatch(item -> ItemStack.isSameItemSameComponents(item, wanted));
        int received = 0;
        AABB area = new AABB(npc.blockPosition()).inflate(request.radius()).minmax(new AABB(ticker).inflate(request.radius()));
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, area, entity -> entity.isAlive() && ours.test(entity.getItem()))) {
            received += openPackage(drop.getItem(), wanted);
            drop.discard();
        }
        for (Entity entity : level.getEntities((Entity) null, area, candidate -> candidate.isAlive() && ours.test(CreateLogistics.packageOf(candidate)))) {
            received += openPackage(CreateLogistics.packageOf(entity), wanted);
            entity.discard();
        }
        for (BlockPos position : BlockPos.betweenClosed(
            BlockPos.containing(area.minX, area.minY, area.minZ), BlockPos.containing(area.maxX, area.maxY, area.maxZ))) {
            if (!level.isLoaded(position)) continue;
            // Only Create's own delivery points (frogports, postboxes): never the owner's or anyone else's chests.
            BlockEntity port = level.getBlockEntity(position);
            if (port == null || !Reflect.hasClassNamed(port, "PackagePortBlockEntity")) continue;
            // The port's own inventory is what a player sees in its screen; the capability is the
            // automation view, which hides packages that are on their way out.
            IItemHandler handler = Reflect.field(port, "inventory")
                .filter(IItemHandler.class::isInstance).map(IItemHandler.class::cast)
                .orElseGet(() -> level.getCapability(Capabilities.ItemHandler.BLOCK, position, null));
            if (handler == null) continue;
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack box = handler.getStackInSlot(slot);
                if (!ours.test(box)) continue;
                ItemStack taken = handler.extractItem(slot, box.getCount(), false);
                for (int index = 0; index < taken.getCount(); index++) received += openPackage(taken.copyWithCount(1), wanted);
            }
        }
        return received;
    }

    /** Puts a package's contents into the backpack (overflow drops at the companion's feet); returns wanted items in it. */
    private int openPackage(ItemStack box, ItemStack wanted) {
        int count = 0;
        for (int copy = 0; copy < Math.max(1, box.getCount()); copy++) {
            for (ItemStack item : CreateLogistics.contents(box)) {
                if (ItemStack.isSameItemSameComponents(item, wanted)) count += item.getCount();
                returnToBackpack(item);
            }
        }
        return count;
    }

    private @Nullable BlockPos findStockTicker(ServerLevel level) {
        BlockPos center = npc.blockPosition();
        int radius = request.radius();
        BlockPos best = null;
        for (BlockPos position : BlockPos.betweenClosed(center.offset(-radius, -radius, -radius), center.offset(radius, radius, radius))) {
            if (!CreateLogistics.isStockTicker(level, position)) continue;
            if (best == null || position.distSqr(center) < best.distSqr(center)) best = position.immutable();
        }
        return best;
    }

    private String missingMessage() {
        return "ME 网络里的 " + request.itemSelector() + " 不足，只取到 " + moved + "/" + request.count();
    }

    /** Moves up to {@code wanted} items from the machine into the NPC backpack, never more than it can hold. */
    private int pullFrom(MachineAccess machine, int wanted) {
        Predicate<ItemStack> accepts = fitsBackpack();
        int total = 0;
        for (int guard = 0; guard < 64 && total < wanted; guard++) {
            ItemStack preview = machine.extract(accepts, wanted - total, true);
            if (preview.isEmpty()) break;
            int room = preview.getCount() - insertIntoBackpack(preview, true).getCount();
            if (room <= 0) break;
            ItemStack taken = machine.extract(stack -> ItemStack.isSameItemSameComponents(stack, preview), room, false);
            if (taken.isEmpty()) break;
            ItemStack rest = insertIntoBackpack(taken, false);
            if (!rest.isEmpty()) {
                ItemStack back = machine.insert(rest, false);
                if (!back.isEmpty()) npc.spawnAtLocation(back);
            }
            total += taken.getCount() - rest.getCount();
        }
        return total;
    }

    private int pickUpDrops(ServerLevel level, int wanted) {
        if (target == null || wanted <= 0) return 0;
        Predicate<ItemStack> accepts = filter == null ? stack -> true : filter;
        AABB area = new AABB(target).inflate(DROP_PICKUP_RADIUS);
        int total = 0;
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, area, entity -> entity.isAlive() && accepts.test(entity.getItem()))) {
            if (total >= wanted) break;
            ItemStack stack = drop.getItem();
            int take = Math.min(stack.getCount(), wanted - total);
            ItemStack rest = insertIntoBackpack(stack.copyWithCount(take), false);
            int accepted = take - rest.getCount();
            if (accepted <= 0) continue;
            ItemStack left = stack.copy();
            left.shrink(accepted);
            if (left.isEmpty()) drop.discard();
            else drop.setItem(left);
            total += accepted;
        }
        return total;
    }

    private ItemStack insertIntoBackpack(ItemStack stack, boolean simulate) {
        ItemStack remainder = stack.copy();
        for (int slot = 0; slot < WayfellowNpcEntity.BACKPACK_SIZE && !remainder.isEmpty(); slot++) {
            remainder = npc.inventory().insertItem(slot, remainder, simulate);
        }
        return remainder;
    }

    private void returnToBackpack(ItemStack stack) {
        ItemStack rest = insertIntoBackpack(stack, false);
        if (!rest.isEmpty()) npc.spawnAtLocation(rest);
    }

    /**
     * True when the backpack cannot take even one more of {@code sample}: no free slot and no
     * partial stack of the same item. An empty sample (nothing to take right now) is never "full".
     */
    /** Matches the task's selector and can enter the backpack, so a blocked product never hides the rest. */
    private Predicate<ItemStack> fitsBackpack() {
        Predicate<ItemStack> base = filter == null ? stack -> true : filter;
        return stack -> base.test(stack) && insertIntoBackpack(stack.copyWithCount(1), true).isEmpty();
    }

    private boolean cannotHold(ItemStack sample) {
        return !sample.isEmpty() && !insertIntoBackpack(sample.copyWithCount(1), true).isEmpty();
    }

    private @Nullable BlockPos findMachine(ServerLevel level, @Nullable ServerPlayer owner) {
        BlockPos center = npc.blockPosition();
        int radius = request.radius();
        List<BlockPos> candidates = new ArrayList<>();
        for (BlockPos position : BlockPos.betweenClosed(center.offset(-radius, -radius, -radius), center.offset(radius, radius, radius))) {
            BlockEntity blockEntity = level.isLoaded(position) ? level.getBlockEntity(position) : null;
            if (blockEntity == null || blockEntity instanceof RandomizableContainerBlockEntity) continue;
            candidates.add(position.immutable());
        }
        candidates.sort(Comparator.comparingDouble(position -> position.distSqr(center)));
        BlockPos withDrops = null;
        BlockPos idle = null;
        for (BlockPos position : candidates) {
            Optional<MachineAccess> machine = MachineAccessRegistry.open(level, position, null, owner);
            if (machine.isEmpty()) continue;
            if (matchesTask(machine.get())) return position;
            if (!"machine-collect".equals(kind) || "ae2".equals(machine.get().providerId())) continue;
            // A machine still processing has nothing to extract yet; its products may already be on
            // the ground (Create, IE output ports) or will appear while the task waits.
            if (withDrops == null && request.includeDrops() && hasMatchingDrops(level, position)) withDrops = position;
            if (idle == null && request.waitTicks() > 0) idle = position;
        }
        return withDrops != null ? withDrops : idle;
    }

    private boolean hasMatchingDrops(ServerLevel level, BlockPos position) {
        Predicate<ItemStack> accepts = filter == null ? stack -> true : filter;
        return !level.getEntitiesOfClass(ItemEntity.class, new AABB(position).inflate(DROP_PICKUP_RADIUS),
            entity -> entity.isAlive() && accepts.test(entity.getItem())).isEmpty();
    }

    private boolean matchesTask(MachineAccess machine) {
        Predicate<ItemStack> accepts = filter == null ? stack -> true : filter;
        // Without an explicit position, an ME network is not a "machine": taking from or filling it is me-request/store.
        boolean meNetwork = "ae2".equals(machine.providerId());
        return switch (kind) {
            case "inspect-machine" -> !machine.slots().isEmpty() || !machine.tanks().isEmpty();
            case "machine-collect" -> !meNetwork && !machine.extract(accepts, 1, true).isEmpty();
            case "machine-feed" -> {
                if (meNetwork) yield false;
                ItemStack sample = firstBackpackMatch();
                yield !sample.isEmpty() && machine.insert(sample.copyWithCount(1), true).isEmpty();
            }
            case "me-request" -> "ae2".equals(machine.providerId());
            default -> false;
        };
    }

    private ItemStack firstBackpackMatch() {
        if (filter == null) return ItemStack.EMPTY;
        for (int slot = 0; slot < WayfellowNpcEntity.BACKPACK_SIZE; slot++) {
            ItemStack stack = npc.inventory().getStackInSlot(slot);
            if (!stack.isEmpty() && filter.test(stack)) return stack;
        }
        return ItemStack.EMPTY;
    }

    private ItemStack prototype() {
        String selector = request.itemSelector();
        if (selector == null || selector.startsWith("#")) return ItemStack.EMPTY;
        ResourceLocation id = ResourceLocation.tryParse(ResourceSelectorPolicy.parse(selector).resourceId());
        if (id == null) return ItemStack.EMPTY;
        Item item = BuiltInRegistries.ITEM.get(id);
        return item == Items.AIR ? ItemStack.EMPTY : new ItemStack(item);
    }

    private String describe(MachineAccess machine) {
        List<String> lines = new ArrayList<>();
        lines.add(label(machine) + "（" + machine.providerId() + "）");
        List<String> items = new ArrayList<>();
        for (MachineAccess.SlotView slot : machine.slots()) {
            if (slot.stack().isEmpty()) continue;
            if (items.size() >= MachineTaskPolicy.MAX_DESCRIBED_ENTRIES) {
                items.add("…");
                break;
            }
            items.add(itemId(slot.stack()) + "×" + slot.stack().getCount() + MachineTaskPolicy.roleLabel(slot.role().name()));
        }
        lines.add(items.isEmpty() ? "物品：空" : "物品：" + String.join("，", items));
        List<String> tanks = new ArrayList<>();
        for (MachineAccess.TankView tank : machine.tanks()) {
            if (tank.amount() <= 0) continue;
            tanks.add(tank.contentId() + " " + tank.amount() + "/" + tank.capacity() + "mB");
        }
        if (!tanks.isEmpty()) lines.add("液体：" + String.join("，", tanks));
        machine.status().ifPresent(status -> lines.add(MachineTaskPolicy.statusLine(
            status.working(), status.progress(), status.energyStored(), status.energyCapacity())));
        SophisticatedStorage.wrapper(machine.level().getBlockEntity(machine.position()))
            .ifPresent(wrapper -> lines.add("精妙存储：" + SophisticatedStorage.describe(wrapper)));
        return String.join("；", lines);
    }

    private static String label(MachineAccess machine) {
        BlockPos position = machine.position();
        return BuiltInRegistries.BLOCK.getKey(machine.level().getBlockState(position).getBlock()) + " @ " + position.toShortString();
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    private static Predicate<ItemStack> selector(String value) {
        ResourceSelectorPolicy.Parsed parsed = ResourceSelectorPolicy.parse(value);
        ResourceLocation location = ResourceLocation.parse(parsed.resourceId());
        TagKey<Item> tag = TagKey.create(Registries.ITEM, location);
        return stack -> !stack.isEmpty() && ResourceSelectorPolicy.matches(
            parsed,
            BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
            ignored -> stack.is(tag)
        );
    }
}
