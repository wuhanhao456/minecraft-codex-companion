package io.github.wuhanhao456.wayfellow.forge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ServerSettingsServiceTest {
    private static CompanionServerPolicy defaults() {
        CompanionServerPolicy policy = new CompanionServerPolicy();
        policy.normalize();
        return policy;
    }

    private static JsonObject field(JsonObject descriptor, String key) {
        for (JsonElement section : descriptor.getAsJsonArray("sections")) {
            for (JsonElement field : section.getAsJsonObject().getAsJsonArray("fields")) {
                if (field.getAsJsonObject().get("key").getAsString().equals(key)) return field.getAsJsonObject();
            }
        }
        throw new AssertionError("missing field " + key);
    }

    @Test
    void onlyOperatorsOrTheSinglePlayerHostMayEdit() {
        assertTrue(ServerSettingsService.mayEdit(true, false, true));
        assertFalse(ServerSettingsService.mayEdit(false, true, true));
        assertTrue(ServerSettingsService.mayEdit(false, true, false));
        assertFalse(ServerSettingsService.mayEdit(false, false, false));
    }

    @Test
    void describeMarksReadOnlyFieldsAndDedicatedOnlyRules() {
        JsonObject readOnly = ServerSettingsService.describe(defaults(), false, true);
        assertFalse(readOnly.get("editable").getAsBoolean());
        JsonObject range = field(readOnly, "markInspectRange");
        assertTrue(range.get("readOnly").getAsBoolean());
        assertEquals(64, range.get("value").getAsInt());
        JsonObject allowlist = field(readOnly, "allowedPlayers");
        assertEquals(ServerSettingsService.DEDICATED_ONLY, allowlist.getAsJsonArray("badges").get(0).getAsString());

        JsonObject editable = ServerSettingsService.describe(defaults(), true, false);
        assertFalse(field(editable, "markInspectRange").has("readOnly"));
        assertEquals(defaults().maxModelBytes / (1024 * 1024), field(editable, "maxModelMiB").get("value").getAsInt());
    }

    @Test
    void applyEditsACopyAndReportsBadKeys() {
        CompanionServerPolicy current = defaults();
        JsonObject patch = new JsonObject();
        patch.addProperty("markInspectRange", 32);
        patch.addProperty("markContainerContents", "ops");
        patch.addProperty("markRequireLineOfSight", false);
        patch.addProperty("allowedPlayers", "Alice, Bob");
        patch.addProperty("maxModelMiB", 4);
        patch.addProperty("maxCompanions", 9999);
        patch.addProperty("token", "secret");
        JsonArray spells = new JsonArray();
        spells.add("irons_spellbooks:teleport");
        patch.add("spellBlacklist", spells);

        ServerSettingsService.ApplyResult result = ServerSettingsService.apply(current, patch);
        CompanionServerPolicy next = result.policy();
        assertEquals(32, next.markInspectRange);
        assertEquals("ops", next.markContainerContents);
        assertFalse(next.markRequireLineOfSight);
        assertEquals(List.of("Alice", "Bob"), next.allowedPlayers);
        assertEquals(4 * 1024 * 1024, next.maxModelBytes);
        assertEquals(List.of("irons_spellbooks:teleport"), next.spellBlacklist);
        assertEquals(defaults().maxCompanions, next.maxCompanions);
        assertEquals(List.of("maxCompanions", "token"), List.copyOf(result.errors().keySet()));
        assertEquals(64, current.markInspectRange);
        assertEquals("all", current.markContainerContents);
    }

    @Test
    void applyWithOnlyErrorsChangesNothing() {
        JsonObject patch = new JsonObject();
        patch.addProperty("markContainerContents", "everyone");
        ServerSettingsService.ApplyResult result = ServerSettingsService.apply(defaults(), patch);
        assertNull(result.policy());
        assertEquals(1, result.errors().size());
    }
}
