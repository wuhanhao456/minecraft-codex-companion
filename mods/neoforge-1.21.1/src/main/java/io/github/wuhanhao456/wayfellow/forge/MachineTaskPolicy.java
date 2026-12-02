package io.github.wuhanhao456.wayfellow.forge;

import com.google.gson.JsonObject;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** Loader-free parsing and validation for machine tasks, covered by unit tests. */
final class MachineTaskPolicy {
    static final Set<String> KINDS = Set.of(
        "inspect-machine", "machine-collect", "machine-feed", "me-request", "logistics-stock", "logistics-request");
    /** Create 6 package addresses are short names typed on signs, frogports and stock keepers. */
    static final int MAX_ADDRESS_LENGTH = 64;
    static final int DEFAULT_RADIUS = 8;
    static final int MAX_RADIUS = 16;
    static final int DEFAULT_COUNT = 64;
    static final int MAX_COUNT = 4096;
    /** Five minutes at 20 ticks per second. */
    static final int MAX_WAIT_TICKS = 6_000;
    static final int DEFAULT_ME_WAIT_TICKS = 6_000;
    static final int MAX_DESCRIBED_ENTRIES = 12;

    private MachineTaskPolicy() {
    }

    record Request(
        double @Nullable [] position,
        int radius,
        @Nullable String itemSelector,
        int count,
        int waitTicks,
        boolean includeDrops,
        boolean craft,
        @Nullable String address
    ) {
        Request(double @Nullable [] position, int radius, @Nullable String itemSelector, int count, int waitTicks,
                boolean includeDrops, boolean craft) {
            this(position, radius, itemSelector, count, waitTicks, includeDrops, craft, null);
        }
    }

    static Request request(String kind, JsonObject spec) {
        double[] position = null;
        if (spec.has("position") && spec.get("position").isJsonObject()) {
            JsonObject value = spec.getAsJsonObject("position");
            if (value.has("x") && value.has("y") && value.has("z")) {
                position = new double[]{value.get("x").getAsDouble(), value.get("y").getAsDouble(), value.get("z").getAsDouble()};
            }
        }
        String selector = spec.has("itemId") && !spec.get("itemId").isJsonNull() ? spec.get("itemId").getAsString().trim() : null;
        if (selector != null && selector.isEmpty()) selector = null;
        int radius = clamp(integer(spec, "radius", DEFAULT_RADIUS), 1, MAX_RADIUS);
        int count = clamp(integer(spec, "count", "inspect-machine".equals(kind) || "logistics-stock".equals(kind) ? 1 : DEFAULT_COUNT), 1, MAX_COUNT);
        int defaultWait = "me-request".equals(kind) || "logistics-request".equals(kind) ? DEFAULT_ME_WAIT_TICKS : 0;
        int waitTicks = clamp(integer(spec, "waitSeconds", defaultWait / 20) * 20, 0, MAX_WAIT_TICKS);
        boolean includeDrops = bool(spec, "includeDrops", true);
        boolean craft = bool(spec, "craft", true);
        String address = spec.has("address") && !spec.get("address").isJsonNull() ? spec.get("address").getAsString().trim() : null;
        if (address != null && address.isEmpty()) address = null;
        if (address != null && address.length() > MAX_ADDRESS_LENGTH) address = address.substring(0, MAX_ADDRESS_LENGTH);
        return new Request(position, radius, selector, count, waitTicks, includeDrops, craft, address);
    }

    static Optional<String> validate(String kind, Request request) {
        if (!KINDS.contains(kind)) return Optional.of("不支持的机器任务：" + kind);
        if (("machine-feed".equals(kind) || "me-request".equals(kind) || "logistics-request".equals(kind))
            && request.itemSelector() == null) {
            return Optional.of(kind + " 需要 itemId");
        }
        if ("logistics-request".equals(kind) && request.itemSelector().startsWith("#")) {
            return Optional.of("Create 物流下单需要具体物品 ID，不能是标签");
        }
        return Optional.empty();
    }

    static String notFoundMessage(String kind, Request request) {
        String within = request.radius() + " 格内";
        return switch (kind) {
            case "machine-collect" -> within + "没有找到有" + (request.itemSelector() == null ? "产物" : " " + request.itemSelector()) + " 可取的机器";
            case "machine-feed" -> within + "没有找到能接受 " + request.itemSelector() + " 的机器";
            case "me-request" -> within + "没有找到 AE2 ME 网络方块";
            case "logistics-stock", "logistics-request" -> within + "没有找到 Create 仓储监视器（Stock Ticker）";
            default -> within + "没有找到可读取的机器";
        };
    }

    static String roleLabel(String role) {
        return switch (role.toUpperCase(Locale.ROOT)) {
            case "OUTPUT" -> "（产物）";
            case "INPUT" -> "（原料）";
            default -> "";
        };
    }

    static String statusLine(boolean working, double progress, long energyStored, long energyCapacity) {
        StringBuilder line = new StringBuilder(working ? "运行中" : "空闲或未知");
        if (progress >= 0.0D) line.append("，进度 ").append(Math.round(Math.min(1.0D, progress) * 100.0D)).append('%');
        if (energyStored >= 0 && energyCapacity > 0) line.append("，能量 ").append(energyStored).append('/').append(energyCapacity);
        return line.toString();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static int integer(JsonObject object, String key, int fallback) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsInt() : fallback;
    }

    private static boolean bool(JsonObject object, String key, boolean fallback) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsBoolean() : fallback;
    }
}
