package io.github.wuhanhao456.wayfellow.recipe;

import java.util.Locale;

/**
 * Decides how a loaded recipe relates to the recipe JSON files shipped in the
 * data packs. KubeJS changes recipes in memory while the server loads data, so
 * the loaded recipe is compared against the files instead of parsing scripts.
 */
public final class RecipeModificationPolicy {
    public record Verdict(String modification, String origin) {
    }

    private RecipeModificationPolicy() {
    }

    /**
     * @param recipeNamespace namespace of the recipe id
     * @param hasJson whether any data pack ships a JSON file for this id
     * @param originalSignature signature of the lowest-priority JSON (normally the mod or vanilla file), or null if unparsable
     * @param originalPackOrigin {@link #packOrigin} of that lowest-priority file
     * @param topSignature signature of the highest-priority JSON, or null
     * @param topPackOrigin {@link #packOrigin} of the highest-priority file
     * @param loadedSignature signature of the recipe the server actually loaded
     * @param kubejsLoaded whether KubeJS is installed
     */
    public static Verdict classify(
        String recipeNamespace,
        boolean hasJson,
        String originalSignature,
        String originalPackOrigin,
        String topSignature,
        String topPackOrigin,
        String loadedSignature,
        boolean kubejsLoaded
    ) {
        if (!hasJson) {
            boolean kubejs = "kubejs".equals(recipeNamespace) || kubejsLoaded;
            return new Verdict("added", kubejs ? "kubejs" : "mod");
        }
        if (loadedSignature == null || originalSignature == null) return new Verdict("unknown", "unknown");
        if (loadedSignature.equals(originalSignature)) {
            // A file that only exists in a user data pack or the KubeJS data folder is an addition.
            if (!"mod".equals(originalPackOrigin)) return new Verdict("added", originalPackOrigin);
            return new Verdict("unchanged", "mod");
        }
        if (topSignature != null && !"mod".equals(topPackOrigin) && loadedSignature.equals(topSignature)) {
            return new Verdict("modified", topPackOrigin);
        }
        return new Verdict("modified", kubejsLoaded ? "kubejs" : "unknown");
    }

    /** Classifies a data pack id as "kubejs", "datapack" (world/user pack) or "mod" (vanilla or a mod jar). */
    public static String packOrigin(String packId) {
        if (packId == null) return "mod";
        String id = packId.toLowerCase(Locale.ROOT);
        if (id.contains("kubejs")) return "kubejs";
        if (id.startsWith("file/") || id.startsWith("world/") || id.contains("datapack")) return "datapack";
        return "mod";
    }
}
