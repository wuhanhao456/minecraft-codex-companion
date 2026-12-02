package io.github.wuhanhao456.wayfellow.forge.client.settings;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * One editable value on the settings screen, parsed from a descriptor field.
 * The screen edits {@link #pending}; applying sends only dirty fields.
 */
public final class SettingsField {
    public record Option(String value, String label) {
    }

    public final String sourceId;
    public final String sectionId;
    public final String sectionTitle;
    public final String key;
    public final String label;
    public final String description;
    public final String type;
    public final List<Option> options;
    public final Integer min;
    public final Integer max;
    public final int maxLength;
    public final boolean readOnly;
    public final String readOnlyReason;
    public final List<String> badges;
    public final JsonElement value;
    public final JsonElement defaultValue;
    public JsonElement pending;
    public String error;
    /** The error came back from the last save, not from checking what the player typed; it does not block a retry. */
    public boolean errorFromSave;

    private SettingsField(String sourceId, String sectionId, String sectionTitle, JsonObject json, boolean editable, String sourceReason) {
        this.sourceId = sourceId;
        this.sectionId = sectionId;
        this.sectionTitle = sectionTitle;
        this.key = string(json, "key", "");
        this.label = string(json, "label", key);
        this.description = string(json, "description", "");
        this.type = string(json, "type", "string");
        List<Option> parsedOptions = new ArrayList<>();
        if (json.has("options") && json.get("options").isJsonArray()) {
            for (JsonElement element : json.getAsJsonArray("options")) {
                JsonObject option = element.getAsJsonObject();
                parsedOptions.add(new Option(string(option, "value", ""), string(option, "label", string(option, "value", ""))));
            }
        }
        this.options = List.copyOf(parsedOptions);
        this.min = json.has("min") ? json.get("min").getAsInt() : null;
        this.max = json.has("max") ? json.get("max").getAsInt() : null;
        this.maxLength = json.has("maxLength") ? json.get("maxLength").getAsInt() : 256;
        boolean fieldReadOnly = json.has("readOnly") && json.get("readOnly").getAsBoolean();
        this.readOnly = fieldReadOnly || !editable;
        this.readOnlyReason = json.has("readOnlyReason") ? json.get("readOnlyReason").getAsString() : (!editable ? sourceReason : null);
        List<String> parsedBadges = new ArrayList<>();
        if (json.has("badges") && json.get("badges").isJsonArray()) json.getAsJsonArray("badges").forEach(badge -> parsedBadges.add(badge.getAsString()));
        this.badges = List.copyOf(parsedBadges);
        this.value = json.has("value") ? json.get("value") : JsonNull.INSTANCE;
        this.defaultValue = json.has("defaultValue") ? json.get("defaultValue") : null;
    }

    /** Parses every field of a descriptor ({@code {source, editable, sections:[{id,title,fields}]}}). */
    public static List<SettingsField> parse(String sourceId, JsonObject descriptor) {
        List<SettingsField> fields = new ArrayList<>();
        if (descriptor == null || !descriptor.has("sections")) return fields;
        boolean editable = !descriptor.has("editable") || descriptor.get("editable").getAsBoolean();
        String reason = descriptor.has("readOnlyReason") ? descriptor.get("readOnlyReason").getAsString() : "当前没有修改权限";
        for (JsonElement sectionElement : descriptor.getAsJsonArray("sections")) {
            JsonObject section = sectionElement.getAsJsonObject();
            String sectionId = string(section, "id", "");
            String sectionTitle = string(section, "title", sectionId);
            if (!section.has("fields")) continue;
            for (JsonElement fieldElement : section.getAsJsonArray("fields")) {
                try {
                    fields.add(new SettingsField(sourceId, sectionId, sectionTitle, fieldElement.getAsJsonObject(), editable, reason));
                } catch (RuntimeException ignored) {
                    // A field this mod version cannot read is skipped instead of hiding the whole page.
                }
            }
        }
        return fields;
    }

    public JsonElement current() {
        return pending != null ? pending : value;
    }

    public boolean isDirty() {
        return pending != null && !Objects.equals(normalize(pending), normalize(value));
    }

    public boolean differsFromDefault() {
        return defaultValue != null && !Objects.equals(normalize(current()), normalize(defaultValue));
    }

    public void set(JsonElement newValue) {
        pending = newValue;
        error = null;
        errorFromSave = false;
    }

    public void revert() {
        pending = null;
        error = null;
        errorFromSave = false;
    }

    public String currentText() {
        JsonElement current = current();
        if (current == null || current.isJsonNull()) return "";
        if (current.isJsonArray()) {
            List<String> items = new ArrayList<>();
            current.getAsJsonArray().forEach(item -> items.add(item.getAsString()));
            return String.join(", ", items);
        }
        return current.getAsString();
    }

    public boolean currentBool() {
        JsonElement current = current();
        return current != null && current.isJsonPrimitive() && current.getAsJsonPrimitive().isBoolean() && current.getAsBoolean();
    }

    public Option currentOption() {
        String text = currentText();
        for (Option option : options) if (option.value().equals(text)) return option;
        return options.isEmpty() ? new Option(text, text) : options.get(0);
    }

    /** Readable value for search and the help panel. */
    public String displayValue(JsonElement element) {
        if (element == null || element.isJsonNull()) return "";
        if ("bool".equals(type)) return element.getAsBoolean() ? "开" : "关";
        if ("enum".equals(type)) {
            String text = element.getAsString();
            for (Option option : options) if (option.value().equals(text)) return option.label();
            return text;
        }
        if (element.isJsonArray()) {
            List<String> items = new ArrayList<>();
            element.getAsJsonArray().forEach(item -> items.add(item.getAsString()));
            return items.isEmpty() ? "（空）" : String.join(", ", items);
        }
        String text = element.getAsString();
        return text.isEmpty() ? "（空）" : text;
    }

    public boolean matches(String query) {
        if (query == null || query.isBlank()) return true;
        String needle = query.toLowerCase(Locale.ROOT).trim();
        return label.toLowerCase(Locale.ROOT).contains(needle)
            || description.toLowerCase(Locale.ROOT).contains(needle)
            || key.toLowerCase(Locale.ROOT).contains(needle)
            || sectionTitle.toLowerCase(Locale.ROOT).contains(needle);
    }

    /** Turns typed text into the JSON value for this field; sets {@link #error} when it does not fit. */
    public void setFromText(String text) {
        errorFromSave = false;
        switch (type) {
            case "int" -> {
                try {
                    int number = Integer.parseInt(text.trim());
                    if ((min != null && number < min) || (max != null && number > max)) {
                        pending = new JsonPrimitive(text);
                        error = "范围 " + min + "～" + max;
                        return;
                    }
                    set(new JsonPrimitive(number));
                } catch (NumberFormatException ignored) {
                    pending = new JsonPrimitive(text);
                    error = "需要一个整数";
                }
            }
            case "list" -> {
                JsonArray array = new JsonArray();
                for (String part : text.split("[,，\\n]")) {
                    String item = part.trim();
                    if (!item.isEmpty()) array.add(item);
                }
                set(array);
            }
            default -> {
                if (text.codePointCount(0, text.length()) > maxLength) {
                    pending = new JsonPrimitive(text);
                    error = "最多 " + maxLength + " 个字符";
                    return;
                }
                set(new JsonPrimitive(text));
            }
        }
    }

    private static Object normalize(JsonElement element) {
        if (element == null || element.isJsonNull()) return null;
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) return element.getAsDouble();
        return element.toString();
    }

    private static String string(JsonObject json, String key, String fallback) {
        return json.has(key) && json.get(key).isJsonPrimitive() ? json.get(key).getAsString() : fallback;
    }
}
