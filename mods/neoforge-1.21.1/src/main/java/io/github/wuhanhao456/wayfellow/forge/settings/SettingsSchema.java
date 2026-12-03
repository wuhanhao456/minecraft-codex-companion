package io.github.wuhanhao456.wayfellow.forge.settings;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Settings descriptors shared by the in-game settings screen, the server
 * policy and the control program. A descriptor lists sections of typed fields
 * (bool, int, enum, string, text, list, secret) with labels, help text,
 * defaults and limits; the screen renders any descriptor the same way, and a
 * patch sends back only changed values keyed by field key.
 *
 * <p>The JSON shape matches {@code settingsDescriptorSchema} in
 * packages/protocol, so control-program descriptors need no translation.
 */
public final class SettingsSchema {
    public static final String BOOL = "bool";
    public static final String INT = "int";
    public static final String ENUM = "enum";
    public static final String STRING = "string";
    public static final String TEXT = "text";
    public static final String LIST = "list";
    public static final String SECRET = "secret";

    private SettingsSchema() {
    }

    public static Descriptor descriptor(String source, boolean editable) {
        return new Descriptor(source, editable);
    }

    public static final class Descriptor {
        private final JsonObject json = new JsonObject();
        private final JsonArray sections = new JsonArray();

        private Descriptor(String source, boolean editable) {
            json.addProperty("source", source);
            json.addProperty("editable", editable);
            json.add("sections", sections);
        }

        public Descriptor note(String note) {
            if (note != null && !note.isBlank()) json.addProperty("note", note);
            return this;
        }

        public Section section(String id, String title, String description) {
            Section section = new Section(id, title, description);
            sections.add(section.json);
            return section;
        }

        public JsonObject toJson() {
            return json;
        }
    }

    public static final class Section {
        private final JsonObject json = new JsonObject();
        private final JsonArray fields = new JsonArray();

        private Section(String id, String title, String description) {
            json.addProperty("id", id);
            json.addProperty("title", title);
            json.addProperty("description", description == null ? "" : description);
            json.add("fields", fields);
        }

        public Field bool(String key, String label, boolean value, boolean defaultValue) {
            return add(new Field(key, label, BOOL, new JsonPrimitive(value)).defaultValue(new JsonPrimitive(defaultValue)));
        }

        public Field integer(String key, String label, int value, int defaultValue, int min, int max) {
            Field field = new Field(key, label, INT, new JsonPrimitive(value)).defaultValue(new JsonPrimitive(defaultValue));
            field.json.addProperty("min", min);
            field.json.addProperty("max", max);
            return add(field);
        }

        /** Options as value → label, in display order. */
        public Field choice(String key, String label, String value, String defaultValue, Map<String, String> options) {
            Field field = new Field(key, label, ENUM, new JsonPrimitive(value == null ? "" : value));
            if (defaultValue != null) field.defaultValue(new JsonPrimitive(defaultValue));
            JsonArray array = new JsonArray();
            options.forEach((optionValue, optionLabel) -> {
                JsonObject option = new JsonObject();
                option.addProperty("value", optionValue);
                option.addProperty("label", optionLabel);
                array.add(option);
            });
            field.json.add("options", array);
            return add(field);
        }

        public Field string(String key, String label, String value, String defaultValue, int maxLength) {
            Field field = new Field(key, label, STRING, new JsonPrimitive(value == null ? "" : value));
            if (defaultValue != null) field.defaultValue(new JsonPrimitive(defaultValue));
            field.json.addProperty("maxLength", maxLength);
            return add(field);
        }

        public Field text(String key, String label, String value, String defaultValue, int maxLength) {
            Field field = string(key, label, value, defaultValue, maxLength);
            field.json.addProperty("type", TEXT);
            return field;
        }

        public Field list(String key, String label, List<String> value) {
            JsonArray array = new JsonArray();
            if (value != null) value.forEach(array::add);
            Field field = new Field(key, label, LIST, array).defaultValue(new JsonArray());
            field.json.addProperty("maxLength", 4000);
            return add(field);
        }

        /** The value itself is never sent; the screen shows whether one is set. */
        public Field secret(String key, String label, boolean isSet) {
            Field field = new Field(key, label, SECRET, new JsonPrimitive(""));
            field.json.addProperty("maxLength", 512);
            if (isSet) field.badge("已设置");
            return add(field);
        }

        private Field add(Field field) {
            fields.add(field.json);
            return field;
        }
    }

    public static final class Field {
        private final JsonObject json = new JsonObject();

        private Field(String key, String label, String type, JsonElement value) {
            json.addProperty("key", key);
            json.addProperty("label", label);
            json.addProperty("description", "");
            json.addProperty("type", type);
            json.add("value", value == null ? JsonNull.INSTANCE : value);
        }

        public Field describe(String description) {
            json.addProperty("description", description == null ? "" : description);
            return this;
        }

        public Field defaultValue(JsonElement value) {
            json.add("defaultValue", value);
            return this;
        }

        public Field readOnly(String reason) {
            json.addProperty("readOnly", true);
            if (reason != null && !reason.isBlank()) json.addProperty("readOnlyReason", reason);
            return this;
        }

        public Field readOnlyIf(boolean condition, String reason) {
            return condition ? readOnly(reason) : this;
        }

        public Field badge(String badge) {
            JsonArray badges = json.has("badges") ? json.getAsJsonArray("badges") : new JsonArray();
            if (badges.size() < 4) badges.add(badge);
            json.add("badges", badges);
            return this;
        }
    }

    /** Options helper preserving order: {@code options("a", "甲", "b", "乙")}. */
    public static Map<String, String> options(String... valueLabelPairs) {
        Map<String, String> options = new LinkedHashMap<>();
        for (int index = 0; index + 1 < valueLabelPairs.length; index += 2) {
            options.put(valueLabelPairs[index], valueLabelPairs[index + 1]);
        }
        return options;
    }

    // ------------------------------------------------------------------
    // Reading patch values. Each reader throws InvalidValue with a message the
    // screen shows next to the field; callers collect them per key.
    // ------------------------------------------------------------------

    public static final class InvalidValue extends RuntimeException {
        public InvalidValue(String message) {
            super(message);
        }
    }

    public static boolean readBool(JsonElement value) {
        if (value != null && value.isJsonPrimitive()) {
            JsonPrimitive primitive = value.getAsJsonPrimitive();
            if (primitive.isBoolean()) return primitive.getAsBoolean();
            if (primitive.isString()) {
                String text = primitive.getAsString().trim().toLowerCase(Locale.ROOT);
                if (text.equals("true")) return true;
                if (text.equals("false")) return false;
            }
        }
        throw new InvalidValue("需要开或关");
    }

    public static int readInt(JsonElement value, int min, int max) {
        double number;
        try {
            if (value == null || !value.isJsonPrimitive()) throw new NumberFormatException();
            JsonPrimitive primitive = value.getAsJsonPrimitive();
            number = primitive.isNumber() ? primitive.getAsDouble() : Double.parseDouble(primitive.getAsString().trim());
        } catch (RuntimeException error) {
            throw new InvalidValue("需要一个整数");
        }
        if (!Double.isFinite(number) || number != Math.rint(number)) throw new InvalidValue("需要一个整数");
        if (number < min || number > max) throw new InvalidValue("范围 " + min + "～" + max);
        return (int) number;
    }

    public static String readChoice(JsonElement value, Iterable<String> allowed) {
        String text = readString(value, 128).trim();
        for (String option : allowed) if (option.equals(text)) return option;
        throw new InvalidValue("不是可选值");
    }

    public static String readString(JsonElement value, int maxLength) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new InvalidValue("需要文字");
        }
        String text = value.getAsString();
        if (text.codePointCount(0, text.length()) > maxLength) throw new InvalidValue("最多 " + maxLength + " 个字符");
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            if (character < 0x20 && character != '\n' && character != '\t') throw new InvalidValue("包含控制字符");
        }
        return text;
    }

    /** Accepts a JSON string array or one comma / newline separated string. */
    public static List<String> readList(JsonElement value, int maxItems, int maxItemLength) {
        List<String> items = new ArrayList<>();
        if (value != null && value.isJsonArray()) {
            for (JsonElement element : value.getAsJsonArray()) items.add(readString(element, maxItemLength).trim());
        } else if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            for (String part : value.getAsString().split("[,，\\n]")) items.add(part.trim());
        } else {
            throw new InvalidValue("需要用逗号分隔的列表");
        }
        items.removeIf(String::isEmpty);
        if (items.size() > maxItems) throw new InvalidValue("最多 " + maxItems + " 项");
        for (String item : items) {
            if (item.length() > maxItemLength) throw new InvalidValue("单项最多 " + maxItemLength + " 个字符");
        }
        return items;
    }
}
