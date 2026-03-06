package com.jclaw.agent.context;

import com.jclaw.config.Config.TrustConfig;

import java.util.Map;
import java.util.Set;

/**
 * Defines the trust and provenance filtering policy applied when assembling context parts.
 * <p>
 * Use {@link #permissive()} for the default (accept everything) or
 * {@link #fromConfig(TrustConfig)} to build from user configuration.
 */
public record TrustPolicy(
        double minimumTrust,
        Map<String, Double> channelTrust,
        Map<String, Double> toolTrust,
        double bootstrapFileTrust,
        double memoryTrust,
        Set<String> excludedProvenances,
        Set<String> requiredCategories
) {
    public TrustPolicy {
        validateTrust("minimumTrust", minimumTrust);
        validateTrust("bootstrapFileTrust", bootstrapFileTrust);
        validateTrust("memoryTrust", memoryTrust);
        if (channelTrust == null) throw new IllegalArgumentException("channelTrust must not be null");
        if (toolTrust == null) throw new IllegalArgumentException("toolTrust must not be null");
        if (excludedProvenances == null) throw new IllegalArgumentException("excludedProvenances must not be null");
        if (requiredCategories == null) throw new IllegalArgumentException("requiredCategories must not be null");
        for (Map.Entry<String, Double> e : channelTrust.entrySet()) {
            validateTrust("channelTrust[" + e.getKey() + "]", e.getValue());
        }
        for (Map.Entry<String, Double> e : toolTrust.entrySet()) {
            validateTrust("toolTrust[" + e.getKey() + "]", e.getValue());
        }
    }

    private static void validateTrust(String name, double value) {
        if (value < 0.0 || value > 1.0) {
            throw new IllegalArgumentException(name + " must be in [0.0, 1.0] but was " + value);
        }
    }

    /**
     * A permissive policy that accepts all context parts regardless of trust score.
     * This is the default — existing behavior is preserved when trust filtering is disabled.
     */
    public static TrustPolicy permissive() {
        return new TrustPolicy(0.0, Map.of(), Map.of(), 0.85, 0.7, Set.of(), Set.of());
    }

    /**
     * Builds a TrustPolicy from configuration.
     * Returns {@link #permissive()} if the config is null or disabled.
     */
    public static TrustPolicy fromConfig(TrustConfig config) {
        if (config == null || !config.enabled()) {
            return permissive();
        }
        return new TrustPolicy(
                config.minimumTrust(),
                Map.copyOf(config.channelTrust()),
                Map.copyOf(config.toolTrust()),
                config.bootstrapFileTrust(),
                config.memoryTrust(),
                Set.copyOf(config.excludedProvenances()),
                Set.copyOf(config.requiredCategories())
        );
    }

    /**
     * Returns the trust score for a given channel, falling back to channel-type defaults.
     * <p>
     * Defaults: cli=0.95, discord=0.75, slack=0.75, telegram=0.75, whatsapp=0.70, unknown=0.50
     */
    public double channelTrustFor(String channel) {
        if (channel == null) return 0.5;
        String key = channel.toLowerCase();
        Double configured = channelTrust.get(key);
        if (configured != null) return configured;
        return switch (key) {
            case "cli"      -> 0.95;
            case "discord"  -> 0.75;
            case "slack"    -> 0.75;
            case "telegram" -> 0.75;
            case "whatsapp" -> 0.70;
            default         -> 0.50;
        };
    }

    /**
     * Returns the trust score for a given tool, falling back to tool-type defaults.
     * <p>
     * Defaults: read_file/write_file/list_dir/append_file=0.90, exec=0.60,
     * web_fetch=0.50, web_search=0.55, transcription=0.60, others=0.75
     */
    public double toolTrustFor(String toolName) {
        if (toolName == null) return 0.75;
        String key = toolName.toLowerCase();
        Double configured = toolTrust.get(key);
        if (configured != null) return configured;
        return switch (key) {
            case "read_file", "write_file", "list_dir", "append_file" -> 0.90;
            case "exec"          -> 0.60;
            case "web_fetch"     -> 0.50;
            case "web_search"    -> 0.55;
            case "transcription" -> 0.60;
            default              -> 0.75;
        };
    }
}
