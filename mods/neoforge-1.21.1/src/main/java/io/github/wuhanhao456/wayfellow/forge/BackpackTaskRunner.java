package io.github.wuhanhao456.wayfellow.forge;

import io.github.wuhanhao456.wayfellow.forge.machine.Reflect;
import io.github.wuhanhao456.wayfellow.forge.storage.SophisticatedStorage;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Sophisticated Backpacks tasks: {@code inspect-backpack}, {@code backpack-store} and
 * {@code backpack-take}. Each finishes in one tick.
 *
 * <p>The companion opens backpacks it carries through the same inventory a player's GUI shows,
 * so the backpack's own filters and stack limits apply. The owner's backpacks (inventory, armor
 * and Curios slots) are only read, never changed.
 */
final class BackpackTaskRunner {
    static final int MAX_LISTED_ITEMS = 16;

    record Result(boolean success, String message, @Nullable String code, int moved) {
        static Result done(String message, int moved) {
            return new Result(true, message, null, moved);
        }

        static Result failed(String message, String code) {
            return new Result(false, message, code, 0);
        }
    }

    private record Carried(int slot, ItemStack stack, IItemHandler inventory, Object wrapper) {
    }

    private BackpackTaskRunner() {
    }

    static boolean handles(String kind) {
        return "inspect-backpack".equals(kind) || "backpack-store".equals(kind) || "backpack-take".equals(kind);
    }

    /**
     * @param filter items the task applies to, or null for every item (store only)
     */
    static Result run(String kind, JsonObject spec, WayfellowNpcEntity npc, @Nullable Predicate<ItemStack> filter) {
        if (!SophisticatedStorage.anyLoaded()) return Result.failed("服务器未安装精妙背包", "BACKPACK_MOD_MISSING");
        return switch (kind) {
            case "inspect-backpack" -> inspect(spec, npc);
            case "backpack-store" -> store(spec, npc, filter);
            case "backpack-take" -> take(spec, npc, filter);
            default -> Result.failed("不支持的背包任务：" + kind, "UNSUPPORTED_TASK");
        };
    }

    private static Result inspect(JsonObject spec, WayfellowNpcEntity npc) {
        List<String> lines = new ArrayList<>();
        List<Carried> carried = carried(npc, -1);
        if (carried.isEmpty()) lines.add("NPC 没有携带精妙背包");
        for (Carried backpack : carried) lines.add(describe("NPC 第 " + backpack.slot() + " 格", backpack.stack(), backpack.wrapper(), backpack.inventory()));
        if (bool(spec, "owner", false)) {
            ServerPlayer owner = npc.owner();
            if (owner == null) {
                lines.add("主人不在线，无法读取主人的背包");
            } else {
                int before = lines.size();
                for (int slot = 0; slot < owner.getInventory().getContainerSize(); slot++) {
                    describeOwned(lines, "主人背包栏第 " + slot + " 格", owner.getInventory().getItem(slot));
                }
                List<ItemStack> curios = curios(owner);
                for (int index = 0; index < curios.size(); index++) describeOwned(lines, "主人饰品栏第 " + index + " 格", curios.get(index));
                if (lines.size() == before) lines.add("主人身上没有精妙背包");
            }
        }
        return Result.done(String.join("\n", lines), 0);
    }

    private static Result store(JsonObject spec, WayfellowNpcEntity npc, @Nullable Predicate<ItemStack> filter) {
        Optional<Carried> chosen = choose(spec, npc);
        if (chosen.isEmpty()) return Result.failed("NPC 没有携带可用的精妙背包", "BACKPACK_NOT_CARRIED");
        Carried backpack = chosen.get();
        int requested = Math.max(1, integer(spec, "count", Integer.MAX_VALUE));
        int moved = 0;
        for (int slot = 0; slot < WayfellowNpcEntity.BACKPACK_SIZE && moved < requested; slot++) {
            if (slot == backpack.slot()) continue;
            ItemStack stack = npc.inventory().getStackInSlot(slot);
            if (stack.isEmpty() || SophisticatedStorage.isBackpack(stack) || filter != null && !filter.test(stack)) continue;
            int count = Math.min(stack.getCount(), requested - moved);
            ItemStack leftover = ItemHandlerHelper.insertItemStacked(backpack.inventory(), stack.copyWithCount(count), false);
            int accepted = count - leftover.getCount();
            if (accepted <= 0) continue;
            ItemStack remaining = stack.copy();
            remaining.shrink(accepted);
            npc.inventory().setStackInSlot(slot, remaining);
            moved += accepted;
        }
        if (moved == 0) return Result.failed("没有可放进背包的物品，或背包已满/过滤器拒绝", "BACKPACK_STORE_EMPTY");
        return Result.done("已把 " + moved + " 个物品放进 " + name(backpack.stack()), moved);
    }

    private static Result take(JsonObject spec, WayfellowNpcEntity npc, @Nullable Predicate<ItemStack> filter) {
        if (filter == null) return Result.failed("backpack-take 需要 itemId", "INVALID_BACKPACK_TASK");
        int requested = Math.max(1, integer(spec, "count", 64));
        int backpackSlot = integer(spec, "backpackSlot", -1);
        int moved = 0;
        for (Carried backpack : carried(npc, backpackSlot)) {
            IItemHandler inventory = backpack.inventory();
            for (int slot = 0; slot < inventory.getSlots() && moved < requested; slot++) {
                ItemStack stored = inventory.getStackInSlot(slot);
                if (stored.isEmpty() || !filter.test(stored)) continue;
                while (moved < requested) {
                    ItemStack taken = inventory.extractItem(slot, requested - moved, false);
                    if (taken.isEmpty()) break;
                    int count = taken.getCount();
                    ItemStack rest = taken;
                    for (int target = 0; target < WayfellowNpcEntity.BACKPACK_SIZE && !rest.isEmpty(); target++) {
                        if (target == backpack.slot()) continue;
                        rest = npc.inventory().insertItem(target, rest, false);
                    }
                    if (!rest.isEmpty()) {
                        ItemStack back = ItemHandlerHelper.insertItemStacked(inventory, rest, false);
                        if (!back.isEmpty()) npc.spawnAtLocation(back);
                    }
                    moved += count - rest.getCount();
                    if (!rest.isEmpty()) break;
                }
            }
            if (moved >= requested) break;
        }
        if (moved == 0) return Result.failed("背包里没有所需物品，或 NPC 背包已满", "BACKPACK_ITEM_MISSING");
        return Result.done("已从背包取出 " + moved + " 个物品", moved);
    }

    private static Optional<Carried> choose(JsonObject spec, WayfellowNpcEntity npc) {
        List<Carried> carried = carried(npc, integer(spec, "backpackSlot", -1));
        return carried.isEmpty() ? Optional.empty() : Optional.of(carried.get(0));
    }

    private static List<Carried> carried(WayfellowNpcEntity npc, int onlySlot) {
        List<Carried> result = new ArrayList<>();
        for (int slot = 0; slot < WayfellowNpcEntity.INVENTORY_SIZE; slot++) {
            if (onlySlot >= 0 && slot != onlySlot) continue;
            ItemStack stack = npc.inventory().getStackInSlot(slot);
            if (!SophisticatedStorage.isBackpack(stack)) continue;
            final int index = slot;
            SophisticatedStorage.wrapper(stack).ifPresent(wrapper -> SophisticatedStorage.inventory(wrapper)
                .ifPresent(inventory -> result.add(new Carried(index, stack, inventory, wrapper))));
        }
        return result;
    }

    private static void describeOwned(List<String> lines, String where, ItemStack stack) {
        if (!SophisticatedStorage.isBackpack(stack)) return;
        SophisticatedStorage.wrapper(stack).ifPresent(wrapper -> SophisticatedStorage.inventory(wrapper)
            .ifPresent(inventory -> lines.add(describe(where, stack, wrapper, inventory) + "（只读）")));
    }

    private static String describe(String where, ItemStack stack, Object wrapper, IItemHandler inventory) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            ItemStack item = inventory.getStackInSlot(slot);
            if (!item.isEmpty()) counts.merge(BuiltInRegistries.ITEM.getKey(item.getItem()).toString(), item.getCount(), Integer::sum);
        }
        List<String> items = new ArrayList<>();
        counts.entrySet().stream()
            .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
            .limit(MAX_LISTED_ITEMS)
            .forEach(entry -> items.add(entry.getKey() + "×" + entry.getValue()));
        if (counts.size() > MAX_LISTED_ITEMS) items.add("…");
        return where + " " + name(stack) + "：" + SophisticatedStorage.describe(wrapper)
            + "；内容：" + (items.isEmpty() ? "空" : String.join("，", items));
    }

    private static String name(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    /** Items in the owner's Curios slots, read through the Curios API when it is installed. */
    private static List<ItemStack> curios(LivingEntity entity) {
        List<ItemStack> stacks = new ArrayList<>();
        Reflect.type("top.theillusivec4.curios.api.CuriosApi").ifPresent(api -> {
            try {
                Object inventory = Reflect.callStatic(api, "getCuriosInventory", entity);
                if (inventory instanceof Optional<?> optional && optional.isPresent()) {
                    Class<?> handlerType = Reflect.type("top.theillusivec4.curios.api.type.capability.ICuriosItemHandler").orElse(null);
                    if (handlerType == null) return;
                    Object equipped = Reflect.call(handlerType, optional.get(), "getEquippedCurios");
                    if (equipped instanceof IItemHandler handler) {
                        for (int slot = 0; slot < handler.getSlots(); slot++) stacks.add(handler.getStackInSlot(slot));
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                // Curios changed its API: the owner's curios backpacks are simply not listed.
            }
        });
        return stacks;
    }

    private static boolean bool(JsonObject spec, String key, boolean fallback) {
        JsonElement value = spec.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsBoolean() : fallback;
    }

    private static int integer(JsonObject spec, String key, int fallback) {
        JsonElement value = spec.get(key);
        try {
            return value != null && value.isJsonPrimitive() ? value.getAsInt() : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
