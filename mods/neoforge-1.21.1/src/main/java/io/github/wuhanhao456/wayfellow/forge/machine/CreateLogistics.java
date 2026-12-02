package io.github.wuhanhao456.wayfellow.forge.machine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Create 6 logistics network (stock tickers, packagers, frogports), reflection only.
 *
 * <p>The companion uses the network the way a player at a Stock Keeper does: it reads the
 * stock a Stock Ticker sees, and orders items with {@code broadcastPackageRequest} as a
 * {@code PLAYER} request to a package address. Create then pulls the items out of the linked
 * vaults, boxes them and routes the packages; the companion picks up packages addressed to it
 * (dropped, thrown or waiting in a frogport or other container nearby) and opens them into its
 * backpack. Locked networks are only used when Create's own {@code mayInteract} check lets the
 * companion's player identity in.
 *
 * <p>Checked against Create 6.0.10 for NeoForge 1.21.1. A mismatch with a later Create version
 * makes {@link #available()} false or a call return empty; it never throws into the task.
 */
public final class CreateLogistics {
    private static final String PKG = "com.simibubi.create.content.logistics.";
    private static final @Nullable Api API = load();

    private CreateLogistics() {
    }

    /** One item type in the network, as the Stock Ticker counts it. */
    public record Stock(ItemStack prototype, long count) {
    }

    private record Api(
        Class<?> tickerType,
        Method accurateSummary,
        Method summaryStacks,
        Field bigStack,
        Field bigCount,
        Field behaviour,
        Method mayInteract,
        Method broadcast,
        Object playerRequest,
        Method simpleOrder,
        Constructor<?> bigStackConstructor,
        @Nullable Field previousAddress,
        Method isPackage,
        Method matchAddress,
        Method getAddress,
        Method contents,
        @Nullable Class<?> packageEntity,
        @Nullable Method getBox
    ) {
    }

    private static @Nullable Api load() {
        try {
            ModList mods = ModList.get();
            if (mods != null && !mods.isLoaded("create")) return null;
            Class<?> checking = Class.forName(PKG + "stockTicker.StockCheckingBlockEntity");
            Class<?> ticker = Class.forName(PKG + "stockTicker.StockTickerBlockEntity");
            Class<?> summary = Class.forName(PKG + "packager.InventorySummary");
            Class<?> big = Class.forName(PKG + "BigItemStack");
            Class<?> behaviour = Class.forName(PKG + "packagerLink.LogisticallyLinkedBehaviour");
            Class<?> requestType = Class.forName(PKG + "packagerLink.LogisticallyLinkedBehaviour$RequestType");
            Class<?> order = Class.forName(PKG + "stockTicker.PackageOrderWithCrafts");
            Class<?> identified = Class.forName(PKG + "packager.IdentifiedInventory");
            Class<?> packageItem = Class.forName(PKG + "box.PackageItem");
            Class<?> entity = optionalClass(PKG + "box.PackageEntity");
            Object player = null;
            for (Object constant : requestType.getEnumConstants()) {
                if ("PLAYER".equals(((Enum<?>) constant).name())) player = constant;
            }
            if (player == null) return null;
            Field previous;
            try {
                previous = ticker.getDeclaredField("previouslyUsedAddress");
                previous.setAccessible(true);
            } catch (ReflectiveOperationException | RuntimeException missing) {
                previous = null;
            }
            return new Api(
                ticker,
                checking.getMethod("getAccurateSummary"),
                summary.getMethod("getStacks"),
                big.getField("stack"),
                big.getField("count"),
                checking.getField("behaviour"),
                behaviour.getMethod("mayInteract", Player.class),
                checking.getMethod("broadcastPackageRequest", requestType, order, identified, String.class),
                player,
                order.getMethod("simple", List.class),
                big.getConstructor(ItemStack.class, int.class),
                previous,
                packageItem.getMethod("isPackage", ItemStack.class),
                packageItem.getMethod("matchAddress", ItemStack.class, String.class),
                packageItem.getMethod("getAddress", ItemStack.class),
                packageItem.getMethod("getContents", ItemStack.class),
                entity,
                entity == null ? null : entity.getMethod("getBox")
            );
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            return null;
        }
    }

    private static @Nullable Class<?> optionalClass(String name) {
        try {
            return Class.forName(name);
        } catch (ReflectiveOperationException | LinkageError missing) {
            return null;
        }
    }

    /** True when Create 6 with a matching logistics API is installed. */
    public static boolean available() {
        return API != null;
    }

    /** True when the block at {@code position} is a Stock Ticker. */
    public static boolean isStockTicker(ServerLevel level, BlockPos position) {
        if (API == null || !level.isLoaded(position)) return false;
        BlockEntity blockEntity = level.getBlockEntity(position);
        return blockEntity != null && API.tickerType().isInstance(blockEntity);
    }

    /** Whether Create lets {@code player} use the ticker's network (networks can be locked to their owner). */
    public static boolean mayUse(ServerLevel level, BlockPos ticker, Player player) {
        Api api = API;
        if (api == null || !isStockTicker(level, ticker)) return false;
        try {
            Object behaviour = api.behaviour().get(level.getBlockEntity(ticker));
            return behaviour != null && Boolean.TRUE.equals(api.mayInteract().invoke(behaviour, player));
        } catch (ReflectiveOperationException | RuntimeException failed) {
            return false;
        }
    }

    /** Everything the ticker's network holds, largest stacks first; empty when unreadable. */
    public static List<Stock> stock(ServerLevel level, BlockPos ticker) {
        Api api = API;
        if (api == null || !isStockTicker(level, ticker)) return List.of();
        try {
            Object summary = api.accurateSummary().invoke(level.getBlockEntity(ticker));
            if (summary == null) return List.of();
            Object stacks = api.summaryStacks().invoke(summary);
            if (!(stacks instanceof List<?> list)) return List.of();
            List<Stock> result = new ArrayList<>();
            for (Object entry : list) {
                Object stack = api.bigStack().get(entry);
                Object count = api.bigCount().get(entry);
                if (!(stack instanceof ItemStack item) || item.isEmpty() || !(count instanceof Integer amount)) continue;
                // BigItemStack.INF marks endless sources such as creative crates.
                result.add(new Stock(item.copyWithCount(1), amount >= 1_000_000_000 ? Long.MAX_VALUE : amount));
            }
            result.sort(Comparator.comparingLong(Stock::count).reversed());
            return result;
        } catch (ReflectiveOperationException | RuntimeException failed) {
            return List.of();
        }
    }

    /** How many items like {@code prototype} (same item and components) the network holds. */
    public static long count(ServerLevel level, BlockPos ticker, ItemStack prototype) {
        long total = 0;
        for (Stock stock : stock(level, ticker)) {
            if (!ItemStack.isSameItemSameComponents(stock.prototype(), prototype)) continue;
            if (stock.count() == Long.MAX_VALUE) return Long.MAX_VALUE;
            total += stock.count();
        }
        return total;
    }

    /** The address last typed at this ticker's Stock Keeper, or empty. */
    public static String lastAddress(ServerLevel level, BlockPos ticker) {
        Api api = API;
        if (api == null || api.previousAddress() == null || !isStockTicker(level, ticker)) return "";
        try {
            Object value = api.previousAddress().get(level.getBlockEntity(ticker));
            return value instanceof String address ? address.trim() : "";
        } catch (ReflectiveOperationException | RuntimeException failed) {
            return "";
        }
    }

    /**
     * Orders {@code count} of {@code prototype} to {@code address}, like confirming a Stock Keeper
     * request. Returns false when Create refused the order (nothing linked can provide it).
     */
    public static boolean order(ServerLevel level, BlockPos ticker, ItemStack prototype, int count, String address) {
        Api api = API;
        if (api == null || count <= 0 || prototype.isEmpty() || !isStockTicker(level, ticker)) return false;
        try {
            Object big = api.bigStackConstructor().newInstance(prototype.copyWithCount(1), count);
            List<Object> stacks = new ArrayList<>();
            stacks.add(big);
            Object order = api.simpleOrder().invoke(null, stacks);
            Object accepted = api.broadcast().invoke(level.getBlockEntity(ticker), api.playerRequest(), order, null, address);
            return Boolean.TRUE.equals(accepted);
        } catch (ReflectiveOperationException | RuntimeException failed) {
            return false;
        }
    }

    public static boolean isPackage(ItemStack stack) {
        Api api = API;
        if (api == null || stack.isEmpty()) return false;
        try {
            return Boolean.TRUE.equals(api.isPackage().invoke(null, stack));
        } catch (ReflectiveOperationException | RuntimeException failed) {
            return false;
        }
    }

    /** True for a package addressed to {@code address} (Create's own matching, including wildcards). */
    public static boolean addressedTo(ItemStack stack, String address) {
        Api api = API;
        if (api == null || !isPackage(stack)) return false;
        try {
            return Boolean.TRUE.equals(api.matchAddress().invoke(null, stack, address));
        } catch (ReflectiveOperationException | RuntimeException failed) {
            return false;
        }
    }

    public static String address(ItemStack stack) {
        Api api = API;
        if (api == null || !isPackage(stack)) return "";
        try {
            Object value = api.getAddress().invoke(null, stack);
            return value instanceof String text ? text : "";
        } catch (ReflectiveOperationException | RuntimeException failed) {
            return "";
        }
    }

    /** The items inside a package, as copies; empty for anything else. */
    public static List<ItemStack> contents(ItemStack stack) {
        Api api = API;
        if (api == null || !isPackage(stack)) return List.of();
        try {
            Object handler = api.contents().invoke(null, stack);
            if (!(handler instanceof IItemHandler items)) return List.of();
            List<ItemStack> result = new ArrayList<>();
            for (int slot = 0; slot < items.getSlots(); slot++) {
                ItemStack item = items.getStackInSlot(slot);
                if (!item.isEmpty()) result.add(item.copy());
            }
            return result;
        } catch (ReflectiveOperationException | RuntimeException failed) {
            return List.of();
        }
    }

    /** The package carried by a Create package entity (a box lying in the world or riding a chain). */
    public static ItemStack packageOf(Entity entity) {
        Api api = API;
        if (api == null || api.packageEntity() == null || api.getBox() == null || !api.packageEntity().isInstance(entity)) {
            return ItemStack.EMPTY;
        }
        try {
            Object box = api.getBox().invoke(entity);
            return box instanceof ItemStack stack ? stack : ItemStack.EMPTY;
        } catch (ReflectiveOperationException | RuntimeException failed) {
            return ItemStack.EMPTY;
        }
    }

    public static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    /** Package contents counted by item id, for reports. */
    public static Optional<String> describeContents(ItemStack box) {
        List<ItemStack> items = contents(box);
        if (items.isEmpty()) return Optional.empty();
        List<String> parts = new ArrayList<>();
        for (ItemStack item : items) parts.add(itemId(item) + "×" + item.getCount());
        return Optional.of(String.join("，", parts));
    }
}
