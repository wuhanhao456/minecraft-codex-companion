package io.github.wuhanhao456.wayfellow.recipe;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Canonical text form of a recipe's inputs and outputs, used to decide whether
 * the loaded recipe differs from the JSON shipped by its mod (for example after
 * a KubeJS {@code replaceInput}). Input slot order is ignored for shapeless
 * comparisons; option order inside a slot is ignored because tags may resolve
 * in a different order after a reload.
 */
public final class RecipeSignature {
    private RecipeSignature() {
    }

    public record Output(String id, double count) {
    }

    public static String of(String type, List<List<String>> inputOptions, List<Output> outputs) {
        List<String> slots = new ArrayList<>();
        for (List<String> options : inputOptions) {
            if (options == null || options.isEmpty()) continue;
            slots.add(String.join("|", new TreeSet<>(options)));
        }
        slots.sort(String::compareTo);
        List<String> results = new ArrayList<>();
        for (Output output : outputs) {
            if (output == null || output.id() == null) continue;
            results.add(output.id() + "*" + trim(output.count()));
        }
        results.sort(String::compareTo);
        return (type == null ? "" : type) + "{" + String.join(",", slots) + "}->{" + String.join(",", results) + "}";
    }

    private static String trim(double value) {
        return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value);
    }
}
