package io.github.wuhanhao456.wayfellow.forge.mark;

import io.github.wuhanhao456.wayfellow.forge.WayfellowNpcEntity;
import io.github.wuhanhao456.wayfellow.forge.CompanionServerPolicy;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.Container;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Server side of marking: the client says which block or entity the player
 * pointed at, the server answers with what only it knows (container contents,
 * fluid and energy, owner of a tamed animal) after checking range and sight.
 *
 * <p>Everything returned is ids and numbers; the client turns ids into names in
 * the player's own language.
 */
public final class MarkInspector {
    static final int MAX_ITEM_KINDS = 12;
    private static final int MAX_TANKS = 4;

    private MarkInspector() {
    }

    public static JsonObject inspect(ServerPlayer player, JsonObject request, CompanionServerPolicy policy) {
        String kind = request.has("kind") ? request.get("kind").getAsString() : "";
        ServerLevel level = player.serverLevel();
        JsonObject details = new JsonObject();
        if (request.has("dimension") && !level.dimension().location().toString().equals(request.get("dimension").getAsString())) {
            details.addProperty("unavailable", "other-dimension");
            return details;
        }
        if (kind.equals("block")) return inspectBlock(player, level, request, policy);
        if (kind.equals("entity")) return inspectEntity(player, level, request, policy);
        details.addProperty("unavailable", "unknown-kind");
        return details;
    }

    private static JsonObject inspectBlock(ServerPlayer player, ServerLevel level, JsonObject request, CompanionServerPolicy policy) {
        JsonObject details = new JsonObject();
        JsonObject position = request.getAsJsonObject("pos");
        BlockPos pos = new BlockPos(position.get("x").getAsInt(), position.get("y").getAsInt(), position.get("z").getAsInt());
        Vec3 eye = player.getEyePosition();
        double distance = Math.sqrt(pos.getCenter().distanceToSqr(eye));
        details.addProperty("distance", round(distance));
        if (distance > policy.markInspectRange + 1.0D) {
            details.addProperty("unavailable", "too-far");
            return details;
        }
        if (!level.isLoaded(pos)) {
            details.addProperty("unavailable", "not-loaded");
            return details;
        }
        BlockState state = level.getBlockState(pos);
        details.addProperty("block", BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
        JsonObject properties = new JsonObject();
        int propertyCount = 0;
        for (Map.Entry<Property<?>, Comparable<?>> entry : state.getValues().entrySet()) {
            if (propertyCount++ >= 16) break;
            properties.addProperty(entry.getKey().getName(), String.valueOf(entry.getValue()).toLowerCase(java.util.Locale.ROOT));
        }
        if (!properties.isEmpty()) details.add("state", properties);
        float hardness = state.getDestroySpeed(level, pos);
        details.addProperty("hardness", hardness < 0 ? -1 : round(hardness));
        details.addProperty("needsTool", state.requiresCorrectToolForDrops());
        String tool = state.is(BlockTags.MINEABLE_WITH_PICKAXE) ? "pickaxe"
            : state.is(BlockTags.MINEABLE_WITH_AXE) ? "axe"
            : state.is(BlockTags.MINEABLE_WITH_SHOVEL) ? "shovel"
            : state.is(BlockTags.MINEABLE_WITH_HOE) ? "hoe" : null;
        if (tool != null) details.addProperty("tool", tool);
        String tier = state.is(BlockTags.NEEDS_DIAMOND_TOOL) ? "diamond"
            : state.is(BlockTags.NEEDS_IRON_TOOL) ? "iron"
            : state.is(BlockTags.NEEDS_STONE_TOOL) ? "stone" : null;
        if (tier != null) details.addProperty("toolTier", tier);
        level.getBiome(pos).unwrapKey().ifPresent(key -> details.addProperty("biome", key.location().toString()));
        int light = level.getMaxLocalRawBrightness(pos.above());
        details.addProperty("lightAbove", light);
        int redstone = level.getBestNeighborSignal(pos);
        if (redstone > 0) details.addProperty("redstonePower", redstone);

        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity != null) {
            details.addProperty("blockEntity", String.valueOf(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(blockEntity.getType())));
        }
        Direction side = request.has("face") ? Direction.byName(request.get("face").getAsString()) : null;
        IItemHandler items = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null);
        if (items == null && side != null) items = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, side);
        Container container = blockEntity instanceof Container value ? value : null;
        IFluidHandler fluids = level.getCapability(Capabilities.FluidHandler.BLOCK, pos, side);
        if (fluids != null && fluids.getTanks() <= 0) fluids = null;
        IEnergyStorage energy = level.getCapability(Capabilities.EnergyStorage.BLOCK, pos, side);
        if (energy != null && energy.getMaxEnergyStored() <= 0) energy = null;
        if (items == null && container == null && fluids == null && energy == null) return details;

        // Items, tanks and energy are all "what is inside": the same policy and sight check covers them.
        String hidden = contentsHiddenReason(player, level, pos, request, policy);
        if (hidden != null) {
            details.addProperty("contentsHidden", hidden);
            return details;
        }
        if (items != null || container != null) details.add("container", items != null ? summarize(items) : summarize(container));
        if (fluids != null) {
            JsonArray tanks = new JsonArray();
            for (int tank = 0; tank < Math.min(MAX_TANKS, fluids.getTanks()); tank++) {
                FluidStack fluid = fluids.getFluidInTank(tank);
                JsonObject entry = new JsonObject();
                entry.addProperty("fluid", fluid.isEmpty() ? "empty" : BuiltInRegistries.FLUID.getKey(fluid.getFluid()).toString());
                entry.addProperty("amount", fluid.getAmount());
                entry.addProperty("capacity", fluids.getTankCapacity(tank));
                tanks.add(entry);
            }
            details.add("tanks", tanks);
        }
        if (energy != null) {
            JsonObject entry = new JsonObject();
            entry.addProperty("stored", energy.getEnergyStored());
            entry.addProperty("capacity", energy.getMaxEnergyStored());
            details.add("energy", entry);
        }
        return details;
    }

    /** Why the contents of a marked block stay hidden, or null when the player may see them. */
    static String contentsHiddenReason(ServerPlayer player, ServerLevel level, BlockPos pos, JsonObject request, CompanionServerPolicy policy) {
        if (!policy.mayReadMarkedContainer(player.hasPermissions(2))) return "server-policy";
        if (policy.markRequireLineOfSight && !canSee(player, level, pos, request)) return "not-visible";
        return null;
    }

    /** The marked block counts as visible when a ray from the eyes to the client's hit point reaches it. */
    private static boolean canSee(ServerPlayer player, ServerLevel level, BlockPos pos, JsonObject request) {
        Vec3 eye = player.getEyePosition();
        Vec3 target = pos.getCenter();
        if (request.has("hit") && request.get("hit").isJsonObject()) {
            JsonObject hit = request.getAsJsonObject("hit");
            Vec3 point = new Vec3(hit.get("x").getAsDouble(), hit.get("y").getAsDouble(), hit.get("z").getAsDouble());
            // Only trust a hit point that lies on (or just next to) the marked block.
            if (point.distanceToSqr(target) <= 1.0D) target = point.add(point.subtract(eye).normalize().scale(0.05D));
        }
        BlockHitResult result = level.clip(new ClipContext(eye, target, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        return result.getType() == HitResult.Type.MISS || result.getBlockPos().equals(pos);
    }

    static JsonObject summarize(IItemHandler handler) {
        Map<String, Long> counts = new LinkedHashMap<>();
        int used = 0;
        int slots = handler.getSlots();
        for (int slot = 0; slot < slots; slot++) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (stack.isEmpty()) continue;
            used++;
            counts.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), (long) stack.getCount(), Long::sum);
        }
        return summary(slots, used, counts);
    }

    static JsonObject summarize(Container container) {
        Map<String, Long> counts = new LinkedHashMap<>();
        int used = 0;
        int slots = container.getContainerSize();
        for (int slot = 0; slot < slots; slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.isEmpty()) continue;
            used++;
            counts.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), (long) stack.getCount(), Long::sum);
        }
        return summary(slots, used, counts);
    }

    static JsonObject summary(int slots, int used, Map<String, Long> counts) {
        JsonObject summary = new JsonObject();
        summary.addProperty("slots", slots);
        summary.addProperty("usedSlots", used);
        summary.addProperty("kinds", counts.size());
        summary.addProperty("total", counts.values().stream().mapToLong(Long::longValue).sum());
        JsonArray items = new JsonArray();
        counts.entrySet().stream()
            .sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder()).thenComparing(Map.Entry.comparingByKey()))
            .limit(MAX_ITEM_KINDS)
            .forEach(entry -> {
                JsonObject item = new JsonObject();
                item.addProperty("id", entry.getKey());
                item.addProperty("count", entry.getValue());
                items.add(item);
            });
        summary.add("items", items);
        return summary;
    }

    private static JsonObject inspectEntity(ServerPlayer player, ServerLevel level, JsonObject request, CompanionServerPolicy policy) {
        JsonObject details = new JsonObject();
        Entity entity = request.has("entityId") ? level.getEntity(request.get("entityId").getAsInt()) : null;
        if (entity == null && request.has("uuid")) {
            try {
                entity = level.getEntity(UUID.fromString(request.get("uuid").getAsString()));
            } catch (IllegalArgumentException ignored) {
                entity = null;
            }
        }
        if (entity == null || !entity.isAlive()) {
            details.addProperty("unavailable", "gone");
            return details;
        }
        double distance = player.getEyePosition().distanceTo(entity.position());
        details.addProperty("distance", round(distance));
        if (distance > policy.markInspectRange + 2.0D) {
            details.addProperty("unavailable", "too-far");
            return details;
        }
        details.addProperty("entity", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
        details.addProperty("uuid", entity.getUUID().toString());
        if (entity.hasCustomName() && entity.getCustomName() != null) {
            details.addProperty("customName", truncate(entity.getCustomName().getString(), 64));
        }
        if (entity instanceof LivingEntity living) {
            details.addProperty("health", round(living.getHealth()));
            details.addProperty("maxHealth", round(living.getMaxHealth()));
            if (living.getArmorValue() > 0) details.addProperty("armor", living.getArmorValue());
            ItemStack main = living.getItemBySlot(EquipmentSlot.MAINHAND);
            if (!main.isEmpty()) details.addProperty("mainHand", BuiltInRegistries.ITEM.getKey(main.getItem()).toString());
            ItemStack off = living.getItemBySlot(EquipmentSlot.OFFHAND);
            if (!off.isEmpty()) details.addProperty("offHand", BuiltInRegistries.ITEM.getKey(off.getItem()).toString());
            JsonArray armor = new JsonArray();
            for (EquipmentSlot slot : new EquipmentSlot[] {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
                ItemStack stack = living.getItemBySlot(slot);
                if (!stack.isEmpty()) armor.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            }
            if (!armor.isEmpty()) details.add("armorItems", armor);
            if (living.isBaby()) details.addProperty("baby", true);
        }
        if (entity instanceof Enemy) details.addProperty("hostile", true);
        if (entity instanceof AgeableMob ageable && ageable.getAge() > 0) details.addProperty("breedCooldown", true);
        if (entity instanceof OwnableEntity ownable && ownable.getOwnerUUID() != null) {
            UUID owner = ownable.getOwnerUUID();
            details.addProperty("ownedByYou", owner.equals(player.getUUID()));
            Player ownerPlayer = level.getServer().getPlayerList().getPlayer(owner);
            if (ownerPlayer != null) details.addProperty("owner", ownerPlayer.getGameProfile().getName());
        }
        if (entity instanceof WayfellowNpcEntity npc) {
            details.addProperty("companion", npc.companionName());
            ServerPlayer owner = npc.owner();
            if (owner != null) details.addProperty("owner", owner.getGameProfile().getName());
            details.addProperty("ownedByYou", owner != null && owner.getUUID().equals(player.getUUID()));
        }
        if (entity instanceof ItemEntity item) {
            ItemStack stack = item.getItem();
            details.addProperty("item", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            details.addProperty("count", stack.getCount());
        }
        if (entity instanceof Villager villager) {
            details.addProperty("profession", String.valueOf(BuiltInRegistries.VILLAGER_PROFESSION.getKey(villager.getVillagerData().getProfession())));
            details.addProperty("villagerLevel", villager.getVillagerData().getLevel());
        }
        if (entity instanceof Player other) details.addProperty("player", other.getGameProfile().getName());
        if (entity.getVehicle() != null) {
            details.addProperty("riding", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getVehicle().getType()).toString());
        }
        if (!entity.getPassengers().isEmpty()) details.addProperty("passengers", entity.getPassengers().size());
        return details;
    }

    private static double round(double value) {
        return Math.round(value * 10.0D) / 10.0D;
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
