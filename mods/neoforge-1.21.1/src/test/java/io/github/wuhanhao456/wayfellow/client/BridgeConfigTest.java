package io.github.wuhanhao456.wayfellow.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BridgeConfigTest {
    @Test
    void newCompanionUsesTheConfiguredDefaultName() {
        BridgeConfig config = new BridgeConfig();
        assertEquals("Wayfellow", config.name);
        assertEquals("", config.ownerName);
        assertEquals("survival", config.npcMaterialMode);
    }

    @Test
    void migratesLegacyEncodingReplacementNamesWithoutChangingCustomNames() {
        assertEquals("Wayfellow", BridgeConfig.normalizeName("?"));
        assertEquals("Wayfellow", BridgeConfig.normalizeName("？？"));
        assertEquals("Wayfellow", BridgeConfig.normalizeName("\uFFFD"));
        assertEquals("红瞳猫娘", BridgeConfig.normalizeName("红瞳猫娘"));
    }

    @Test
    void bridgeEndpointIsRestrictedToTheLocalBridgeRoute() {
        assertTrue(BridgeConfig.isLoopbackBridgeUrl("ws://127.0.0.1:8765/bridge"));
        assertTrue(BridgeConfig.isLoopbackBridgeUrl("ws://localhost:9000/bridge"));
        assertTrue(BridgeConfig.isLoopbackBridgeUrl("ws://[::1]:8765/bridge"));
        assertFalse(BridgeConfig.isLoopbackBridgeUrl("wss://127.0.0.1:8765/bridge"));
        assertFalse(BridgeConfig.isLoopbackBridgeUrl("ws://example.invalid:8765/bridge"));
        assertFalse(BridgeConfig.isLoopbackBridgeUrl("ws://127.0.0.1:8765/bridge?target=remote"));
        assertFalse(BridgeConfig.isLoopbackBridgeUrl("ws://user@127.0.0.1:8765/bridge"));
    }

    @Test
    void bridgeEndpointMayBeARemoteControlProgram() {
        assertTrue(BridgeConfig.isSupportedBridgeUrl("ws://127.0.0.1:8765/bridge"));
        assertTrue(BridgeConfig.isSupportedBridgeUrl("ws://192.168.1.20:8766/bridge"));
        assertTrue(BridgeConfig.isSupportedBridgeUrl("wss://companion.example/bridge"));
        assertFalse(BridgeConfig.isSupportedBridgeUrl("http://192.168.1.20:8766/bridge"));
        assertFalse(BridgeConfig.isSupportedBridgeUrl("ws://192.168.1.20:8766/other"));
        assertFalse(BridgeConfig.isSupportedBridgeUrl("ws://192.168.1.20:8766/bridge?token=x"));
        assertFalse(BridgeConfig.isSupportedBridgeUrl("ws://user@192.168.1.20:8766/bridge"));
        assertFalse(BridgeConfig.isSupportedBridgeUrl("ws:///bridge"));
        assertFalse(BridgeConfig.isSupportedBridgeUrl(""));

        BridgeConfig remote = new BridgeConfig();
        remote.serverUrl = "ws://192.168.1.20:8766/bridge";
        remote.token = "0123456789abcdef";
        assertTrue(remote.isReady());
    }
}
