package io.github.wuhanhao456.wayfellow.forge;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.Unbreakable;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.Level;

/**
 * Minecraft 1.21.1 replacements for the 1.20.1 item NBT, enchantment and
 * attribute calls used by the Forge NPC runtime. Keeping them in one place
 * lets the ported task engine stay line-for-line close to the Forge source.
 */
public final class ItemStackCompat {
    private ItemStackCompat() {
    }

    /** Sum of an item's own attribute modifiers for one slot, like 1.20.1 {@code getAttributeModifiers(slot).get(attr)}. */
    public static double attributeSum(ItemStack stack, EquipmentSlot slot, Holder<Attribute> attribute) {
        double[] total = {0.0D};
        stack.getAttributeModifiers().forEach(slot, (holder, modifier) -> {
            if (holder.is(attribute)) total[0] += modifier.amount();
        });
        return total[0];
    }

    public static int enchantmentScore(ItemStack stack, int curseWeight, int normalWeight) {
        int score = 0;
        for (var entry : stack.getEnchantments().entrySet()) {
            score += (isCurse(entry.getKey()) ? curseWeight : normalWeight) * entry.getIntValue();
        }
        return score;
    }

    public static void forEachEnchantment(ItemStack stack, EnchantmentVisitor visitor) {
        for (var entry : stack.getEnchantments().entrySet()) {
            Holder<Enchantment> holder = entry.getKey();
            String id = holder.unwrapKey().map(key -> key.location().toString()).orElse(holder.getRegisteredName());
            visitor.accept(id, entry.getIntValue(), isCurse(holder));
        }
    }

    public static boolean isCurse(Holder<Enchantment> enchantment) {
        return enchantment.is(EnchantmentTags.CURSE);
    }

    public static Holder<Enchantment> enchantment(Level level, ResourceKey<Enchantment> key) {
        return level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(key);
    }

    public static boolean hasCustomName(ItemStack stack) {
        return stack.has(DataComponents.CUSTOM_NAME);
    }

    /** 1.20.1 {@code FoodProperties.getSaturationModifier()}; 1.21 stores nutrition * modifier * 2 instead. */
    public static float saturationModifier(FoodProperties food) {
        return food.nutrition() <= 0 ? 0.0F : food.saturation() / (food.nutrition() * 2.0F);
    }

    public static void putBoolean(ItemStack stack, String key, boolean value) {
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putBoolean(key, value));
    }

    public static boolean getBoolean(ItemStack stack, String key) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data != null && data.copyTag().getBoolean(key);
    }

    public static String getString(ItemStack stack, String key) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data == null ? "" : data.copyTag().getString(key);
    }

    /** Copy of the custom-data tag, or {@code null} when the stack has none (1.20.1 {@code getTag()}). */
    public static CompoundTag customTag(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data == null ? null : data.copyTag();
    }

    public static void makeUnbreakable(ItemStack stack) {
        stack.set(DataComponents.UNBREAKABLE, new Unbreakable(true));
    }

    public static CompoundTag save(ItemStack stack, HolderLookup.Provider registries) {
        if (stack.isEmpty()) return new CompoundTag();
        Tag saved = stack.save(registries);
        return saved instanceof CompoundTag compound ? compound : new CompoundTag();
    }

    public static ItemStack load(HolderLookup.Provider registries, CompoundTag tag) {
        return ItemStack.parseOptional(registries, tag);
    }

    /** Stable identity for item data, standing in for 1.20.1 {@code String.valueOf(stack.getTag())}. */
    public static String componentKey(ItemStack stack) {
        return stack.getComponentsPatch().isEmpty() ? "null" : stack.getComponentsPatch().toString();
    }

    @FunctionalInterface
    public interface EnchantmentVisitor {
        void accept(String id, int level, boolean curse);
    }
}
