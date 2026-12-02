package io.github.wuhanhao456.wayfellow.network;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Reuses the nearest-first block scan order between snapshots and players. */
public final class FacilityScanOrder {
    private static final Map<Integer, List<Offset>> CACHE = new ConcurrentHashMap<>();

    private FacilityScanOrder() {
    }

    public record Offset(int x, int y, int z) {
        int distanceSquared() {
            return x * x + y * y + z * z;
        }
    }

    public static List<Offset> within(int observationRadius) {
        int radius = Math.max(4, Math.min(16, observationRadius));
        return CACHE.computeIfAbsent(radius, FacilityScanOrder::calculate);
    }

    private static List<Offset> calculate(int radius) {
        List<Offset> offsets = new ArrayList<>();
        // Match BlockPos.betweenClosed's stable order when distances tie.
        for (int z = -radius; z <= radius; z++) {
            for (int y = -4; y <= 4; y++) {
                for (int x = -radius; x <= radius; x++) {
                    offsets.add(new Offset(x, y, z));
                }
            }
        }
        offsets.sort(Comparator.comparingInt(Offset::distanceSquared));
        return List.copyOf(offsets);
    }
}
