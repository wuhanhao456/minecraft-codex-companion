package cn.codex.minecraftbridge.forge;

import cn.codex.minecraftbridge.forge.machine.MachineAccess;
import cn.codex.minecraftbridge.forge.machine.MachineAccessRegistry;
import cn.codex.minecraftbridge.forge.storage.SophisticatedStorage;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.items.ItemStackHandler;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * NPC tasks for modded machines, built on {@link MachineAccessRegistry}:
 * {@code inspect-machine}, {@code machine-collect}, {@code machine-feed} and {@code me-request}.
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
    private final CodexNpcEntity npc;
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

    private MachineTaskRunner(
        String kind, JsonObject spec, CodexNpcEntity npc, MachineTaskPolicy.Request request, int alreadyMoved, boolean resumeCraft
    ) {
        this.kind = kind;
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
    static MachineTaskRunner start(String kind, JsonObject spec, CodexNpcEntity npc, int alreadyMoved, boolean resumeCraft) {
        return new MachineTaskRunner(kind, spec, npc, MachineTaskPolicy.request(kind, spec), alreadyMoved, resumeCraft);
    }

    /** True while an ME crafting job this task ordered may still be running; persisted with the work. */
    boolean craftOutstanding() {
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
        if (target == null) {
            target = findMachine(level, owner);
            if (target == null) return new Failed(MachineTaskPolicy.notFoundMessage(kind, request), "MACHINE_NOT_FOUND", moved);
        }
        // A paused task can resume after the NPC walked elsewhere: never touch the machine from afar.
        if (arrived && npc.position().distanceTo(Vec3.atCenterOf(target)) > REACH + REACH_SLACK) arrived = false;
        if (!arrived) return new Approach(target);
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
        for (int slot = 0; slot < CodexNpcEntity.BACKPACK_SIZE; slot++) {
            ItemStack stack = inventory.getStackInSlot(slot);
            if (!stack.isEmpty() && filter != null && filter.test(stack)) available += stack.getCount();
        }
        if (available <= 0 && moved == 0) return new Failed("NPC 背包里没有 " + request.itemSelector(), "ITEM_NOT_IN_INVENTORY", 0);
        int fed = 0;
        for (int slot = 0; slot < CodexNpcEntity.BACKPACK_SIZE && moved + fed < request.count(); slot++) {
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
        for (int slot = 0; slot < CodexNpcEntity.BACKPACK_SIZE && !remainder.isEmpty(); slot++) {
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
        for (int slot = 0; slot < CodexNpcEntity.BACKPACK_SIZE; slot++) {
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
