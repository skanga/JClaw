package com.jclaw.agent.context;

import com.jclaw.config.Config.TrustConfig;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TrustPolicyTest {

    // --- permissive() ---

    @Test
    void permissive_hasZeroMinimumTrust() {
        assertEquals(0.0, TrustPolicy.permissive().minimumTrust());
    }

    @Test
    void permissive_hasEmptyExclusionsAndRequirements() {
        var p = TrustPolicy.permissive();
        assertTrue(p.excludedProvenances().isEmpty());
        assertTrue(p.requiredCategories().isEmpty());
        assertTrue(p.channelTrust().isEmpty());
        assertTrue(p.toolTrust().isEmpty());
    }

    // --- channelTrustFor() ---

    @Test
    void channelTrustFor_cli_isHighest() {
        assertEquals(0.95, TrustPolicy.permissive().channelTrustFor("cli"), 0.001);
    }

    @Test
    void channelTrustFor_knownChannels() {
        var p = TrustPolicy.permissive();
        assertEquals(0.75, p.channelTrustFor("discord"), 0.001);
        assertEquals(0.75, p.channelTrustFor("slack"), 0.001);
        assertEquals(0.75, p.channelTrustFor("telegram"), 0.001);
        assertEquals(0.70, p.channelTrustFor("whatsapp"), 0.001);
    }

    @Test
    void channelTrustFor_unknownChannel_returnsLow() {
        assertEquals(0.50, TrustPolicy.permissive().channelTrustFor("unknown_channel"), 0.001);
    }

    @Test
    void channelTrustFor_null_returnsLow() {
        assertEquals(0.50, TrustPolicy.permissive().channelTrustFor(null), 0.001);
    }

    @Test
    void channelTrustFor_customOverrideWinsOverDefault() {
        var policy = new TrustPolicy(0.0, Map.of("discord", 0.99), Map.of(), 0.85, 0.7, java.util.Set.of(), java.util.Set.of());
        assertEquals(0.99, policy.channelTrustFor("discord"), 0.001);
    }

    // --- toolTrustFor() ---

    @Test
    void toolTrustFor_filesystemTools_areHighTrust() {
        var p = TrustPolicy.permissive();
        assertEquals(0.90, p.toolTrustFor("read_file"), 0.001);
        assertEquals(0.90, p.toolTrustFor("write_file"), 0.001);
        assertEquals(0.90, p.toolTrustFor("list_dir"), 0.001);
        assertEquals(0.90, p.toolTrustFor("append_file"), 0.001);
    }

    @Test
    void toolTrustFor_webTools_areLowerTrust() {
        var p = TrustPolicy.permissive();
        assertEquals(0.50, p.toolTrustFor("web_fetch"), 0.001);
        assertEquals(0.55, p.toolTrustFor("web_search"), 0.001);
    }

    @Test
    void toolTrustFor_execAndTranscription() {
        var p = TrustPolicy.permissive();
        assertEquals(0.60, p.toolTrustFor("exec"), 0.001);
        assertEquals(0.60, p.toolTrustFor("transcription"), 0.001);
    }

    @Test
    void toolTrustFor_unknownTool_returnsMidTrust() {
        assertEquals(0.75, TrustPolicy.permissive().toolTrustFor("custom_tool"), 0.001);
    }

    @Test
    void toolTrustFor_null_returnsMidTrust() {
        assertEquals(0.75, TrustPolicy.permissive().toolTrustFor(null), 0.001);
    }

    @Test
    void toolTrustFor_customOverrideWins() {
        var policy = new TrustPolicy(0.0, Map.of(), Map.of("web_fetch", 0.8), 0.85, 0.7, java.util.Set.of(), java.util.Set.of());
        assertEquals(0.8, policy.toolTrustFor("web_fetch"), 0.001);
    }

    // --- fromConfig() ---

    @Test
    void fromConfig_null_returnsPermissive() {
        var p = TrustPolicy.fromConfig(null);
        assertEquals(0.0, p.minimumTrust());
        assertTrue(p.excludedProvenances().isEmpty());
    }

    @Test
    void fromConfig_disabled_returnsPermissive() {
        var config = TrustConfig.disabled();
        var p = TrustPolicy.fromConfig(config);
        assertEquals(0.0, p.minimumTrust());
    }

    @Test
    void fromConfig_enabled_appliesValues() {
        var config = new TrustConfig(
                true, 0.75,
                Map.of("cli", 0.99),
                Map.of("exec", 0.3),
                0.80, 0.65,
                List.of("tool_result:web_fetch"),
                List.of("system")
        );
        var p = TrustPolicy.fromConfig(config);

        assertEquals(0.75, p.minimumTrust(), 0.001);
        assertEquals(0.99, p.channelTrustFor("cli"), 0.001);
        assertEquals(0.3,  p.toolTrustFor("exec"), 0.001);
        assertEquals(0.80, p.bootstrapFileTrust(), 0.001);
        assertEquals(0.65, p.memoryTrust(), 0.001);
        assertTrue(p.excludedProvenances().contains("tool_result:web_fetch"));
        assertTrue(p.requiredCategories().contains("system"));
    }

    @Test
    void channelTrustFor_isCaseInsensitive() {
        // Config stores lowercase keys; runtime may provide mixed-case channel names
        var policy = new TrustPolicy(0.0, Map.of("discord", 0.6), Map.of(), 0.85, 0.7,
                java.util.Set.of(), java.util.Set.of());
        assertEquals(0.6, policy.channelTrustFor("Discord"), 0.001,
                "uppercase 'Discord' must match config key 'discord'");
        assertEquals(0.6, policy.channelTrustFor("DISCORD"), 0.001,
                "all-caps 'DISCORD' must match config key 'discord'");
    }

    @Test
    void toolTrustFor_isCaseInsensitive() {
        var policy = new TrustPolicy(0.0, Map.of(), Map.of("web_fetch", 0.3), 0.85, 0.7,
                java.util.Set.of(), java.util.Set.of());
        assertEquals(0.3, policy.toolTrustFor("Web_Fetch"), 0.001,
                "mixed-case 'Web_Fetch' must match config key 'web_fetch'");
    }

    @Test
    void trustPolicy_rejectsOutOfRangeMinimumTrust() {
        assertThrows(IllegalArgumentException.class,
                () -> new TrustPolicy(1.5, Map.of(), Map.of(), 0.85, 0.7, java.util.Set.of(), java.util.Set.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new TrustPolicy(-0.1, Map.of(), Map.of(), 0.85, 0.7, java.util.Set.of(), java.util.Set.of()));
    }

    @Test
    void trustPolicy_rejectsOutOfRangeMapValues() {
        assertThrows(IllegalArgumentException.class,
                () -> new TrustPolicy(0.0, Map.of("cli", 1.5), Map.of(), 0.85, 0.7,
                        java.util.Set.of(), java.util.Set.of()));
    }
}
