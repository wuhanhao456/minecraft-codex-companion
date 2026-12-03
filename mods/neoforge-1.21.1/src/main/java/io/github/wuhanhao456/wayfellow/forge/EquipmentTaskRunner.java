package io.github.wuhanhao456.wayfellow.forge;

import io.github.wuhanhao456.wayfellow.forge.equipment.CompanionEquipment;
import io.github.wuhanhao456.wayfellow.forge.equipment.CuriosBridge;
import io.github.wuhanhao456.wayfellow.forge.magic.CompanionMagic;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.Holder;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandlerModifiable;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Equipment tasks: {@code inspect-equipment}, {@code equip-curio} and {@code unequip-curio}.
 * Each finishes in one tick.
 *
 * <p>Armor and the off hand are picked automatically by the companion; Curios accessories are
 * put on only when asked, because some of them change how the companion works (a backpack in
 * the back slot is no longer in its inventory, cursed rings cannot come off).
 */
final class EquipmentTaskRunner {
    record Result(boolean success, String message, @Nullable String code, int moved) {
        static Result done(String message, int moved) {
            return new Result(true, message, null, moved);
        }

        static Result failed(String message, String code) {
            return new Result(false, message, code, 0);
        }
    }

    private EquipmentTaskRunner() {
    }

    static boolean handles(String kind) {
        return "inspect-equipment".equals(kind) || "equip-curio".equals(kind) || "unequip-curio".equals(kind);
    }

    /** @param filter items the task applies to, or null when the task names none */
    static Result run(String kind, JsonObject spec, WayfellowNpcEntity npc, @Nullable Predicate<ItemStack> filter) {
        return switch (kind) {
            case "inspect-equipment" -> Result.done(String.join("；", describe(npc)), 0);
            case "equip-curio" -> equip(spec, npc, filter);
            case "unequip-curio" -> unequip(spec, npc, filter);
            default -> Result.failed("不支持的装备任务：" + kind, "UNSUPPORTED_TASK");
        };
    }

    // ---------------------------------------------------------------- equip / unequip

    private static Result equip(JsonObject spec, WayfellowNpcEntity npc, @Nullable Predicate<ItemStack> filter) {
        if (!CuriosBridge.available()) return Result.failed("服务器未安装饰品栏模组 Curios", "CURIOS_MOD_MISSING");
        if (filter == null) return Result.failed("equip-curio 需要 itemId", "INVALID_EQUIPMENT_TASK");
        Map<String, IItemHandlerModifiable> slots = CuriosBridge.slots(npc);
        if (slots.isEmpty()) return Result.failed("伙伴还没有饰品栏（Curios 数据包未加载）", "CURIOS_SLOTS_MISSING");
        String wantedSlot = string(spec, "slot", "").toLowerCase(Locale.ROOT);
        if (!wantedSlot.isBlank() && !slots.containsKey(wantedSlot)) {
            return Result.failed("伙伴没有 " + wantedSlot + " 饰品栏，可用：" + String.join("、", slots.keySet()), "CURIO_SLOT_MISSING");
        }
        int source = -1;
        for (int slot = 0; slot < WayfellowNpcEntity.INVENTORY_SIZE; slot++) {
            if (isArmorSlot(slot)) continue;
            ItemStack stack = npc.inventory().getStackInSlot(slot);
            if (!stack.isEmpty() && filter.test(stack)) {
                source = slot;
                break;
            }
        }
        if (source < 0) return Result.failed("伙伴身上没有 " + string(spec, "itemId", "这件物品"), "ITEM_NOT_CARRIED");
        ItemStack item = npc.inventory().getStackInSlot(source).copyWithCount(1);
        String name = item.getHoverName().getString();

        // An empty slot first, the way Curios equips an accessory on right-click.
        Target swap = null;
        for (Map.Entry<String, IItemHandlerModifiable> entry : slots.entrySet()) {
            if (!wantedSlot.isBlank() && !entry.getKey().equals(wantedSlot)) continue;
            IItemHandlerModifiable handler = entry.getValue();
            for (int index = 0; index < handler.getSlots(); index++) {
                if (!CuriosBridge.accepts(npc, entry.getKey(), index, item)) continue;
                if (handler.getStackInSlot(index).isEmpty()) {
                    handler.setStackInSlot(index, item);
                    shrink(npc, source);
                    return Result.done("已给伙伴戴上 " + name + "（" + entry.getKey() + " 栏）", 1);
                }
                if (swap == null && CuriosBridge.removable(npc, entry.getKey(), index)) swap = new Target(entry.getKey(), index, handler);
            }
        }
        if (swap != null) {
            ItemStack previous = swap.handler().getStackInSlot(swap.index()).copy();
            boolean sourceFrees = source < WayfellowNpcEntity.BACKPACK_SIZE && npc.inventory().getStackInSlot(source).getCount() == 1;
            if (!sourceFrees && !fits(npc, previous)) {
                return Result.failed("伙伴背包已满，无法换下 " + previous.getHoverName().getString(), "INVENTORY_FULL");
            }
            shrink(npc, source);
            swap.handler().setStackInSlot(swap.index(), item);
            ItemStack left = npc.insert(previous);
            if (!left.isEmpty()) npc.spawnAtLocation(left);
            return Result.done("已给伙伴换上 " + name + "，换下的 " + previous.getHoverName().getString() + " 放回背包（" + swap.slot() + " 栏）", 1);
        }
        if (CompanionEquipment.isSpellbook(item)) {
            return Result.failed(name + " 是铁魔法法术书：放在伙伴背包里就算已装备，施法和属性加成都会生效", "CURIO_NOT_NEEDED");
        }
        return Result.failed("伙伴没有能戴 " + name + " 的饰品栏"
            + (wantedSlot.isBlank() ? "" : "（" + wantedSlot + " 栏不接受它或无法取下原有饰品）"), "CURIO_NOT_ACCEPTED");
    }

    private record Target(String slot, int index, IItemHandlerModifiable handler) {
    }

    private static Result unequip(JsonObject spec, WayfellowNpcEntity npc, @Nullable Predicate<ItemStack> filter) {
        if (!CuriosBridge.available()) return Result.failed("服务器未安装饰品栏模组 Curios", "CURIOS_MOD_MISSING");
        String wantedSlot = string(spec, "slot", "").toLowerCase(Locale.ROOT);
        int wantedIndex = integer(spec, "index", -1);
        if (filter == null && wantedSlot.isBlank()) return Result.failed("unequip-curio 需要 itemId 或 slot", "INVALID_EQUIPMENT_TASK");
        Map<String, IItemHandlerModifiable> slots = CuriosBridge.slots(npc);
        boolean locked = false;
        for (CuriosBridge.Worn worn : CuriosBridge.worn(npc)) {
            if (!wantedSlot.isBlank() && !worn.slot().equals(wantedSlot)) continue;
            if (wantedIndex >= 0 && worn.index() != wantedIndex) continue;
            if (filter != null && !filter.test(worn.stack())) continue;
            if (!CuriosBridge.removable(npc, worn.slot(), worn.index())) {
                locked = true;
                continue;
            }
            IItemHandlerModifiable handler = slots.get(worn.slot());
            if (handler == null) continue;
            ItemStack item = worn.stack().copy();
            if (!fits(npc, item)) {
                return Result.failed("伙伴背包已满，无法摘下 " + item.getHoverName().getString(), "INVENTORY_FULL");
            }
            handler.setStackInSlot(worn.index(), ItemStack.EMPTY);
            ItemStack left = npc.insert(item.copy());
            if (!left.isEmpty()) npc.spawnAtLocation(left);
            return Result.done("已摘下 " + item.getHoverName().getString() + " 放回伙伴背包（" + worn.slot() + " 栏）", item.getCount());
        }
        if (locked) return Result.failed("这件饰品现在不能取下（被诅咒或被其他模组锁定）", "CURIO_LOCKED");
        return Result.failed("伙伴没有戴着符合条件的饰品", "CURIO_NOT_WORN");
    }

    /** True when the whole stack fits into the companion's backpack slots. */
    private static boolean fits(WayfellowNpcEntity npc, ItemStack stack) {
        ItemStack remainder = stack.copy();
        for (int slot = 0; slot < WayfellowNpcEntity.BACKPACK_SIZE && !remainder.isEmpty(); slot++) {
            remainder = npc.inventory().insertItem(slot, remainder, true);
        }
        return remainder.isEmpty();
    }

    private static void shrink(WayfellowNpcEntity npc, int slot) {
        ItemStack rest = npc.inventory().getStackInSlot(slot).copy();
        rest.shrink(1);
        npc.inventory().setStackInSlot(slot, rest);
    }

    private static boolean isArmorSlot(int slot) {
        return slot >= WayfellowNpcEntity.HEAD_SLOT && slot <= WayfellowNpcEntity.FEET_SLOT;
    }

    // ---------------------------------------------------------------- inspect

    /** Lines describing what the companion wears and the bonuses that come from it. */
    static List<String> describe(WayfellowNpcEntity npc) {
        List<String> lines = new ArrayList<>();
        List<String> gear = new ArrayList<>();
        addGear(gear, "主手", npc.inventory().getStackInSlot(WayfellowNpcEntity.MAIN_HAND_SLOT));
        addGear(gear, "副手", npc.inventory().getStackInSlot(WayfellowNpcEntity.OFF_HAND_SLOT));
        addGear(gear, "头盔", npc.inventory().getStackInSlot(WayfellowNpcEntity.HEAD_SLOT));
        addGear(gear, "胸甲", npc.inventory().getStackInSlot(WayfellowNpcEntity.CHEST_SLOT));
        addGear(gear, "护腿", npc.inventory().getStackInSlot(WayfellowNpcEntity.LEGS_SLOT));
        addGear(gear, "靴子", npc.inventory().getStackInSlot(WayfellowNpcEntity.FEET_SLOT));
        lines.add(gear.isEmpty() ? "没有手持物品和盔甲" : "装备：" + String.join("，", gear));

        if (CuriosBridge.available()) {
            Map<String, IItemHandlerModifiable> slots = CuriosBridge.slots(npc);
            List<String> worn = new ArrayList<>();
            for (CuriosBridge.Worn item : CuriosBridge.worn(npc)) {
                worn.add(item.slot() + "：" + item.stack().getHoverName().getString());
            }
            if (slots.isEmpty()) lines.add("没有饰品栏（Curios 数据包未加载）");
            else lines.add(worn.isEmpty()
                ? "饰品栏（" + String.join("、", slots.keySet()) + "）都空着"
                : "饰品：" + String.join("，", worn));
        }
        ItemStack book = CompanionEquipment.wornSpellbook(npc, null);
        if (!book.isEmpty()) lines.add("视为装备的法术书：" + book.getHoverName().getString());

        lines.add(String.format(Locale.ROOT, "生命 %.0f/%.0f，护甲 %.1f，盔甲韧性 %.1f，攻击伤害 %.1f",
            npc.getHealth(), npc.getMaxHealth(), value(npc, Attributes.ARMOR), value(npc, Attributes.ARMOR_TOUGHNESS),
            value(npc, Attributes.ATTACK_DAMAGE)));
        if (CompanionMagic.anyModLoaded()) {
            List<String> bonuses = npc.magic().bonusSummary(12);
            if (!bonuses.isEmpty()) lines.add("施法属性：" + String.join("，", bonuses));
        }
        return lines;
    }

    private static void addGear(List<String> gear, String label, ItemStack stack) {
        if (!stack.isEmpty()) gear.add(label + " " + stack.getHoverName().getString());
    }

    private static double value(WayfellowNpcEntity npc, Holder<Attribute> attribute) {
        AttributeInstance instance = npc.getAttribute(attribute);
        return instance == null ? 0.0D : instance.getValue();
    }

    private static String string(JsonObject spec, String key, String fallback) {
        JsonElement value = spec.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : fallback;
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
