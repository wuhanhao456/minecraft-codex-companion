package io.github.wuhanhao456.wayfellow.forge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CompanionServerPolicyTest {
    private static CompanionServerPolicy defaults() {
        CompanionServerPolicy policy = new CompanionServerPolicy();
        policy.normalize();
        return policy;
    }

    @Test
    void singlePlayerKeepsLegacyOwnerNameRule() {
        CompanionServerPolicy policy = defaults();
        policy.allowedPlayers = List.of("Alice");
        assertTrue(policy.mayOwnCompanion("Steve", "", false));
        assertTrue(policy.mayOwnCompanion("steve", "Steve", false));
        assertFalse(policy.mayOwnCompanion("Alex", "Steve", false));
    }

    @Test
    void dedicatedServerAllowlistWinsOverLegacyOwner() {
        CompanionServerPolicy policy = defaults();
        policy.allowedPlayers = List.of("Alice", " Bob ");
        assertTrue(policy.mayOwnCompanion("alice", "Steve", true));
        assertTrue(policy.mayOwnCompanion("Bob", "Steve", true));
        assertFalse(policy.mayOwnCompanion("Steve", "Steve", true));
    }

    @Test
    void emptyAllowlistOnServerFallsBackToLegacyOwnerOrEveryone() {
        CompanionServerPolicy policy = defaults();
        assertTrue(policy.mayOwnCompanion("Anyone", "", true));
        assertFalse(policy.mayOwnCompanion("Anyone", "Steve", true));
        assertFalse(policy.mayOwnCompanion("", "", true));
    }

    @Test
    void companionLimitOnlyAppliesOnDedicatedServers() {
        CompanionServerPolicy policy = defaults();
        policy.maxCompanions = 2;
        assertTrue(policy.mayCreateCompanion(1, true));
        assertFalse(policy.mayCreateCompanion(2, true));
        assertTrue(policy.mayCreateCompanion(50, false));
        policy.maxCompanions = 0;
        assertTrue(policy.mayCreateCompanion(50, true));
    }

    @Test
    void creativeMaterialsAreClampedByServerRule() {
        CompanionServerPolicy policy = defaults();
        assertEquals("ops", policy.creativeMaterials);
        assertEquals("creative", policy.effectiveMaterialMode("creative", true, true));
        assertEquals("survival", policy.effectiveMaterialMode("creative", false, true));
        assertEquals("survival", policy.effectiveMaterialMode("owner", false, true));
        assertEquals("creative", policy.effectiveMaterialMode("creative", false, false));

        policy.creativeMaterials = "never";
        assertEquals("survival", policy.effectiveMaterialMode("creative", true, true));
        policy.creativeMaterials = "all";
        assertEquals("owner", policy.effectiveMaterialMode("OWNER", false, true));
        assertEquals("survival", policy.effectiveMaterialMode("flying", true, true));
    }

    @Test
    void namesAreTrimmedStrippedAndBounded() {
        assertEquals("Codex", CompanionServerPolicy.sanitizeName(null, "Codex"));
        assertEquals("Codex", CompanionServerPolicy.sanitizeName("  ", "Codex"));
        assertEquals("Codex", CompanionServerPolicy.sanitizeName("???", "Codex"));
        assertEquals("小猫Neko", CompanionServerPolicy.sanitizeName(" §c小猫\nNeko ", "Codex"));
        String longName = "名".repeat(40);
        assertEquals("名".repeat(CompanionServerPolicy.MAX_NAME_LENGTH), CompanionServerPolicy.sanitizeName(longName, "Codex"));
    }

    @Test
    void taskCooldownIsPerPlayerAndServerOnly() {
        CompanionServerPolicy policy = defaults();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        assertTrue(policy.tryStartTask(alice, 100, true));
        assertFalse(policy.tryStartTask(alice, 110, true));
        assertTrue(policy.tryStartTask(bob, 110, true));
        assertTrue(policy.tryStartTask(alice, 120, true));
        assertTrue(policy.tryStartTask(alice, 121, false));
        policy.forget(alice);
        assertTrue(policy.tryStartTask(alice, 122, true));
    }

    @Test
    void liveFixturesSpeechAndChunksFollowServerSettings() {
        CompanionServerPolicy policy = defaults();
        assertFalse(policy.mayRunLiveFixture(false, true));
        assertTrue(policy.mayRunLiveFixture(true, true));
        assertTrue(policy.mayRunLiveFixture(false, false));
        assertEquals(24, policy.speechRadius(true));
        assertEquals(0, policy.speechRadius(false));
        policy.forceLoadTaskChunks = false;
        assertFalse(policy.mayForceLoadChunks(true));
        assertTrue(policy.mayForceLoadChunks(false));
    }

    @Test
    void brokenOrOutOfRangeFilesFallBackToSafeValues(@TempDir Path directory) throws Exception {
        Path path = directory.resolve(CompanionServerPolicy.FILE_NAME);
        Files.writeString(path, "{ not json", StandardCharsets.UTF_8);
        assertEquals(8, CompanionServerPolicy.load(path).maxCompanions);

        Files.writeString(path, "{\"maxCompanions\":-3,\"creativeMaterials\":\"ALL\",\"speechBroadcastRadius\":999,"
            + "\"taskCooldownTicks\":-1,\"allowedPlayers\":[\"\",\"Alice\"]}", StandardCharsets.UTF_8);
        CompanionServerPolicy loaded = CompanionServerPolicy.load(path);
        assertEquals(0, loaded.maxCompanions);
        assertEquals("all", loaded.creativeMaterials);
        assertEquals(128, loaded.speechBroadcastRadius);
        assertEquals(0, loaded.taskCooldownTicks);
        assertEquals(List.of("Alice"), loaded.allowedPlayers);
    }

    @Test
    void defaultsAreWrittenOnceForServerOwners(@TempDir Path directory) throws Exception {
        Path path = directory.resolve("config").resolve(CompanionServerPolicy.FILE_NAME);
        CompanionServerPolicy.writeDefaultsIfMissing(path);
        String written = Files.readString(path, StandardCharsets.UTF_8);
        assertTrue(written.contains("\"maxCompanions\": 8"));
        assertFalse(written.contains("lastTaskTick"));
        Files.writeString(path, "{\"maxCompanions\":3}", StandardCharsets.UTF_8);
        CompanionServerPolicy.writeDefaultsIfMissing(path);
        assertEquals(3, CompanionServerPolicy.load(path).maxCompanions);
    }

    @Test
    void companionsActAsTheirOwnerWhileOfflineUnlessTheServerSaysOtherwise(@TempDir Path directory) throws Exception {
        CompanionServerPolicy defaults = new CompanionServerPolicy();
        defaults.normalize();
        assertTrue(defaults.actAsOwnerWhileOffline());
        Path path = directory.resolve(CompanionServerPolicy.FILE_NAME);
        Files.writeString(path, "{\"offlineOwnerIdentity\":\" Companion \",\"trustedSpells\":[\"\",\"a:b\"],"
            + "\"blockAlteringSpells\":null}", StandardCharsets.UTF_8);
        CompanionServerPolicy loaded = CompanionServerPolicy.load(path);
        assertFalse(loaded.actAsOwnerWhileOffline());
        assertEquals(List.of("a:b"), loaded.trustedSpells);
        assertEquals(List.of(), loaded.blockAlteringSpells);
        Files.writeString(path, "{\"offlineOwnerIdentity\":\"nobody\"}", StandardCharsets.UTF_8);
        assertTrue(CompanionServerPolicy.load(path).actAsOwnerWhileOffline(), "unknown values fall back to the owner");
    }

    @Test
    void customModelsFollowServerSettingOnlyOnDedicatedServers() {
        CompanionServerPolicy policy = defaults();
        assertTrue(policy.mayUseCustomModel(false, true));
        policy.customModels = "ops";
        policy.normalize();
        assertFalse(policy.mayUseCustomModel(false, true));
        assertTrue(policy.mayUseCustomModel(true, true));
        policy.customModels = "never";
        policy.normalize();
        assertFalse(policy.mayUseCustomModel(true, true));
        assertTrue(policy.mayUseCustomModel(false, false));
        policy.customModels = "bogus";
        policy.maxModelBytes = Integer.MAX_VALUE;
        policy.normalize();
        assertEquals("all", policy.customModels);
        assertEquals(CompanionServerPolicy.HARD_MAX_MODEL_BYTES, policy.effectiveMaxModelBytes(true));
    }

    @Test
    void markRulesAreClampedAndGateContainerContents() {
        CompanionServerPolicy policy = new CompanionServerPolicy();
        policy.markInspectRange = 2;
        policy.markContainerContents = " OPS ";
        policy.normalize();
        assertEquals(8, policy.markInspectRange);
        assertTrue(policy.mayReadMarkedContainer(true));
        assertFalse(policy.mayReadMarkedContainer(false));
        policy.markInspectRange = 9999;
        policy.markContainerContents = "everyone";
        policy.normalize();
        assertEquals(256, policy.markInspectRange);
        assertEquals("all", policy.markContainerContents);
        assertTrue(policy.mayReadMarkedContainer(false));
        policy.markContainerContents = "never";
        assertFalse(policy.mayReadMarkedContainer(true));
    }
}
