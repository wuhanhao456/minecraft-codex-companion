package io.github.wuhanhao456.wayfellow.forge.settings;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SettingsSchemaTest {
    @Test
    void descriptorJsonMatchesTheSharedFormat() {
        SettingsSchema.Descriptor descriptor = SettingsSchema.descriptor("server", false).note("说明");
        SettingsSchema.Section section = descriptor.section("marks", "标记", "");
        section.integer("range", "距离", 64, 64, 8, 256).describe("格").readOnly("只有管理员可以修改").badge("仅专用服务器");
        section.choice("who", "谁", "all", "all", SettingsSchema.options("all", "所有人", "ops", "管理员"));
        section.list("players", "玩家", List.of("Alice", "Bob"));
        JsonObject json = descriptor.toJson();

        assertEquals("server", json.get("source").getAsString());
        assertFalse(json.get("editable").getAsBoolean());
        JsonArray fields = json.getAsJsonArray("sections").get(0).getAsJsonObject().getAsJsonArray("fields");
        JsonObject range = fields.get(0).getAsJsonObject();
        assertEquals("int", range.get("type").getAsString());
        assertEquals(8, range.get("min").getAsInt());
        assertEquals(256, range.get("max").getAsInt());
        assertTrue(range.get("readOnly").getAsBoolean());
        assertEquals("仅专用服务器", range.getAsJsonArray("badges").get(0).getAsString());
        JsonArray options = fields.get(1).getAsJsonObject().getAsJsonArray("options");
        assertEquals("ops", options.get(1).getAsJsonObject().get("value").getAsString());
        assertEquals("管理员", options.get(1).getAsJsonObject().get("label").getAsString());
        assertEquals(2, fields.get(2).getAsJsonObject().getAsJsonArray("value").size());
    }

    @Test
    void readersAcceptTypedAndTextValues() {
        assertTrue(SettingsSchema.readBool(new JsonPrimitive(true)));
        assertFalse(SettingsSchema.readBool(new JsonPrimitive(" False ")));
        assertEquals(42, SettingsSchema.readInt(new JsonPrimitive(42), 0, 100));
        assertEquals(42, SettingsSchema.readInt(new JsonPrimitive(" 42 "), 0, 100));
        assertEquals("ops", SettingsSchema.readChoice(new JsonPrimitive("ops"), List.of("all", "ops")));
        assertEquals(List.of("Alice", "Bob", "Carol"), SettingsSchema.readList(new JsonPrimitive("Alice, Bob，\nCarol,,"), 8, 16));
        JsonArray array = new JsonArray();
        array.add(" a ");
        array.add("");
        assertEquals(List.of("a"), SettingsSchema.readList(array, 8, 16));
    }

    @Test
    void readersRejectWrongTypesRangesAndControlCharacters() {
        assertThrows(SettingsSchema.InvalidValue.class, () -> SettingsSchema.readBool(new JsonPrimitive(1)));
        assertThrows(SettingsSchema.InvalidValue.class, () -> SettingsSchema.readInt(new JsonPrimitive(1.5), 0, 10));
        assertThrows(SettingsSchema.InvalidValue.class, () -> SettingsSchema.readInt(new JsonPrimitive(11), 0, 10));
        assertThrows(SettingsSchema.InvalidValue.class, () -> SettingsSchema.readInt(new JsonPrimitive("x"), 0, 10));
        assertThrows(SettingsSchema.InvalidValue.class, () -> SettingsSchema.readChoice(new JsonPrimitive("root"), List.of("all")));
        assertThrows(SettingsSchema.InvalidValue.class, () -> SettingsSchema.readString(new JsonPrimitive("a\u0007b"), 10));
        assertThrows(SettingsSchema.InvalidValue.class, () -> SettingsSchema.readString(new JsonPrimitive("abcdef"), 5));
        assertThrows(SettingsSchema.InvalidValue.class, () -> SettingsSchema.readList(new JsonPrimitive("a,b,c"), 2, 8));
        assertThrows(SettingsSchema.InvalidValue.class, () -> SettingsSchema.readList(new JsonObject(), 2, 8));
    }
}
