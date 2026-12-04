package io.github.wuhanhao456.wayfellow.recipe;

import java.util.Locale;

/**
 * Scores how well an item matches a player's search text. Loader-neutral so
 * the ranking can be unit tested and shared by every bridge.
 *
 * <p>Lower scores are better; {@link #NO_MATCH} means the item is not a match.
 * Chinese display names are matched as-is (no word splitting), so "铁锭" finds
 * "铁锭" and "锭" finds every ingot.</p>
 */
public final class ItemSearchPolicy {
    public static final int NO_MATCH = Integer.MAX_VALUE;

    private ItemSearchPolicy() {
    }

    public static int score(String rawQuery, String itemId, String displayName) {
        String query = normalize(rawQuery);
        if (query.isEmpty() || itemId == null) return NO_MATCH;
        String id = itemId.toLowerCase(Locale.ROOT);
        String path = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        String name = normalize(displayName == null ? "" : displayName);
        String compactQuery = compact(query);
        int base;
        if (id.equals(query) || path.equals(query) || path.equals(compactQuery.replace(' ', '_'))) base = 0;
        else if (!name.isEmpty() && name.equals(query)) base = 1;
        else if (!name.isEmpty() && compact(name).equals(compactQuery)) base = 1;
        else if (!name.isEmpty() && name.startsWith(query)) base = 2;
        else if (!name.isEmpty() && name.contains(query)) base = 3;
        else if (!name.isEmpty() && compact(name).contains(compactQuery)) base = 3;
        else if (path.startsWith(compactQuery.replace(' ', '_'))) base = 4;
        else if (id.contains(query) || path.contains(compactQuery.replace(' ', '_'))) base = 5;
        else return NO_MATCH;
        // Prefer vanilla items, then shorter names, inside the same match class.
        int vanillaPenalty = id.startsWith("minecraft:") ? 0 : 1;
        int lengthPenalty = Math.min(99, name.isEmpty() ? path.length() : name.length());
        return base * 1000 + vanillaPenalty * 100 + lengthPenalty;
    }

    static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    static String compact(String value) {
        return value.replace("_", " ").replace("-", " ").replaceAll("\\s+", " ").trim();
    }
}
