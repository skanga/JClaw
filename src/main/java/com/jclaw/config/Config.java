package com.jclaw.config;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.util.List;
import java.util.Map;

public record Config(
    AgentsConfig agents,
    ChannelsConfig channels,
    ProvidersConfig providers,
    GatewayConfig gateway,
    ToolsConfig tools,
    AuditConfig audit,
    HeartbeatConfig heartbeat,
    DevicesConfig devices,
    TrustConfig trust
) {
    private static final int DEFAULT_MAX_WEBSOCKET_CONNECTIONS = 1000;
    private static final String DEFAULT_WORKSPACE_PATH = AgentDefaults.createDefault().workspace();

    public static Config createDefault() {
        return new Config(new AgentsConfig(AgentDefaults.createDefault()), null, null, null, null, null, null, null, null);
    }

    public Config {
        // Defensive copies and null-safe defaults
        if (agents == null) agents = new AgentsConfig(AgentDefaults.createDefault());
        if (channels == null) channels = new ChannelsConfig(null, null, null, null);
        if (providers == null) providers = new ProvidersConfig(null, null, null, null, null, null, null, null, null);
        if (gateway == null) gateway = new GatewayConfig("127.0.0.1", 8080);
        if (tools == null) tools = new ToolsConfig(null);
        if (audit == null) audit = new AuditConfig(true, ".jclaw/tool-audit.jsonl", 5_000_000L);
        if (heartbeat == null) heartbeat = new HeartbeatConfig(true, 30);
        if (devices == null) devices = new DevicesConfig(false, false);
        if (trust == null) trust = TrustConfig.disabled();
    }

    public String workspacePath() {
        Config.AgentDefaults agentDefaults = agents == null || agents.defaults() == null
            ? null
            : agents.defaults();
        String workspace = agentDefaults == null || agentDefaults.workspace() == null || agentDefaults.workspace().isBlank()
            ? DEFAULT_WORKSPACE_PATH
            : agentDefaults.workspace();
        if (workspace.startsWith("~")) {
            return System.getProperty("user.home") + workspace.substring(1);
        }
        return workspace;
    }

    public record AgentsConfig(AgentDefaults defaults) {
        public AgentsConfig {
            if (defaults == null) defaults = AgentDefaults.createDefault();
        }
    }

    public record AgentDefaults(
        String workspace,
        @JsonProperty("restrict_to_workspace") boolean restrictToWorkspace,
        String provider,
        String model,
        @JsonProperty("max_tokens") int maxTokens,
        double temperature,
        @JsonProperty("max_tool_iterations") int maxToolIterations
    ) {
        static AgentDefaults createDefault() {
            return new AgentDefaults(
                "~/.jclaw/workspace",
                true,
                "anthropic",
                "claude-3-5-sonnet-20241022",
                8192,
                0.7,
                20  // max_tool_iterations: match config.example.json and Go default
            );
        }
    }

    public record ChannelsConfig(
        TelegramConfig telegram,
        DiscordConfig discord,
        SlackConfig slack,
        WhatsAppConfig whatsapp
    ) {}

    public record TelegramConfig(
        boolean enabled,
        String token,
        String proxy,
        @JsonProperty("allow_from")
        @JsonDeserialize(using = FlexibleStringListDeserializer.class)
        List<String> allowFrom
    ) {}

    public record DiscordConfig(
        boolean enabled,
        String token,
        @JsonProperty("allow_from")
        @JsonDeserialize(using = FlexibleStringListDeserializer.class)
        List<String> allowFrom
    ) {}

    public record SlackConfig(
        boolean enabled,
        @JsonProperty("bot_token") String botToken,
        @JsonProperty("app_token") String appToken,
        @JsonProperty("allow_from")
        @JsonDeserialize(using = FlexibleStringListDeserializer.class)
        List<String> allowFrom
    ) {}

    public record WhatsAppConfig(
        boolean enabled,
        @JsonProperty("bridge_url") String bridgeUrl,
        @JsonProperty("allow_from")
        @JsonDeserialize(using = FlexibleStringListDeserializer.class)
        List<String> allowFrom
    ) {}

    public record ProvidersConfig(
        ProviderInfo anthropic,
        ProviderInfo openai,
        ProviderInfo openrouter,
        ProviderInfo groq,
        ProviderInfo zhipu,
        ProviderInfo gemini,
        ProviderInfo vllm,
        ProviderInfo nvidia,
        @JsonProperty("github_copilot") ProviderInfo githubCopilot
    ) {
        public static ProvidersConfig empty() {
            return new ProvidersConfig(null, null, null, null, null, null, null, null, null);
        }

        public ProvidersConfig(
            ProviderInfo anthropic,
            ProviderInfo openai,
            ProviderInfo openrouter,
            ProviderInfo groq,
            ProviderInfo zhipu,
            ProviderInfo gemini,
            ProviderInfo vllm,
            @JsonProperty("github_copilot") ProviderInfo githubCopilot
        ) {
            this(anthropic, openai, openrouter, groq, zhipu, gemini, vllm, null, githubCopilot);
        }

        public ProvidersConfig(
            ProviderInfo anthropic,
            ProviderInfo openai,
            ProviderInfo openrouter,
            ProviderInfo groq,
            ProviderInfo zhipu,
            ProviderInfo gemini,
            ProviderInfo vllm
        ) {
            this(anthropic, openai, openrouter, groq, zhipu, gemini, vllm, null, null);
        }
    }

    public Config withProviders(ProvidersConfig providers) {
        return new Config(agents(), channels(), providers, gateway(), tools(), audit(), heartbeat(), devices(), trust());
    }

    public Config withAgents(AgentsConfig agents) {
        return new Config(agents, channels(), providers(), gateway(), tools(), audit(), heartbeat(), devices(), trust());
    }

    public Config withChannels(ChannelsConfig channels) {
        return new Config(agents(), channels, providers(), gateway(), tools(), audit(), heartbeat(), devices(), trust());
    }

    public Config withGateway(GatewayConfig gateway) {
        return new Config(agents(), channels(), providers(), gateway, tools(), audit(), heartbeat(), devices(), trust());
    }

    public Config withTools(ToolsConfig tools) {
        return new Config(agents(), channels(), providers(), gateway(), tools, audit(), heartbeat(), devices(), trust());
    }

    public Config withAudit(AuditConfig audit) {
        return new Config(agents(), channels(), providers(), gateway(), tools(), audit, heartbeat(), devices(), trust());
    }

    public Config withHeartbeat(HeartbeatConfig heartbeat) {
        return new Config(agents(), channels(), providers(), gateway(), tools(), audit(), heartbeat, devices(), trust());
    }

    public Config withDevices(DevicesConfig devices) {
        return new Config(agents(), channels(), providers(), gateway(), tools(), audit(), heartbeat(), devices, trust());
    }

    public Config withTrust(TrustConfig trust) {
        return new Config(agents(), channels(), providers(), gateway(), tools(), audit(), heartbeat(), devices(), trust);
    }

    public record ProviderInfo(
        @JsonProperty("api_key") String apiKey,
        @JsonProperty("api_base") String apiBase,
        String proxy,
        @JsonProperty("auth_method") String authMethod,
        @JsonProperty("connect_mode") String connectMode,
        @JsonProperty("oauth_client_id") String oauthClientId,
        @JsonProperty("allow_dangerous_permissions") boolean allowDangerousPermissions
    ) {
        public ProviderInfo(
            String apiKey,
            String apiBase
        ) {
            this(apiKey, apiBase, null, null, null, null, false);
        }

        public ProviderInfo(
            String apiKey,
            String apiBase,
            String authMethod
        ) {
            this(apiKey, apiBase, null, authMethod, null, null, false);
        }

        public ProviderInfo(
            String apiKey,
            String apiBase,
            String authMethod,
            String connectMode
        ) {
            this(apiKey, apiBase, null, authMethod, connectMode, null, false);
        }

        public ProviderInfo(
            String apiKey,
            String apiBase,
            String proxy,
            String authMethod,
            String connectMode,
            boolean allowDangerousPermissions
        ) {
            this(apiKey, apiBase, proxy, authMethod, connectMode, null, allowDangerousPermissions);
        }
    }

    public record GatewayConfig(
        String host,
        int port,
        GatewayAuth auth,
        GatewayRateLimit rateLimit,
        GatewayTls tls,
        @JsonProperty("max_websocket_connections") Integer maxWebSocketConnections,
        @JsonProperty("allow_insecure_http") boolean allowInsecureHttp,
        @JsonProperty("trust_proxy") boolean trustProxy,
        @JsonProperty("trusted_hops") Integer trustedHops,
        GatewayBus bus
    ) {
        public GatewayConfig(String host, int port, GatewayAuth auth, GatewayRateLimit rateLimit, GatewayTls tls) {
            this(host, port, auth, rateLimit, tls, null, false, false, null, null);
        }

        public GatewayConfig(String host, int port, GatewayAuth auth, GatewayRateLimit rateLimit) {
            this(host, port, auth, rateLimit, null, null, false, false, null, null);
        }

        public GatewayConfig(
            String host,
            int port,
            GatewayAuth auth,
            GatewayRateLimit rateLimit,
            GatewayTls tls,
            Integer maxWebSocketConnections,
            boolean allowInsecureHttp,
            boolean trustProxy,
            Integer trustedHops
        ) {
            this(host, port, auth, rateLimit, tls, maxWebSocketConnections, allowInsecureHttp, trustProxy, trustedHops, null);
        }

        public GatewayConfig(String host, int port) {
            this(host, port, null, null);
        }

        public GatewayConfig {
            host = host == null || host.isBlank() ? "127.0.0.1" : host;
            port = (port <= 0 || port > 65535) ? 8080 : port;
            auth = auth == null ? new GatewayAuth(null, "X-API-Key") : auth;
            rateLimit = rateLimit == null ? new GatewayRateLimit(false, 100, 1) : rateLimit;
            tls = tls == null ? new GatewayTls() : tls;
            int normalizedMaxWebSocketConnections =
                maxWebSocketConnections == null || maxWebSocketConnections <= 0
                    ? DEFAULT_MAX_WEBSOCKET_CONNECTIONS
                    : maxWebSocketConnections;
            maxWebSocketConnections = normalizedMaxWebSocketConnections;
            trustedHops = (trustedHops == null || trustedHops <= 0) ? 1 : trustedHops;
            if (bus == null) {
                bus = new GatewayBus(null, null);
            }
        }
    }

    public record GatewayTls(
        boolean enabled,
        @JsonProperty("key_store_path") String keyStorePath,
        @JsonProperty("key_store_password") String keyStorePassword,
        @JsonProperty("key_manager_password") String keyManagerPassword,
        @JsonProperty("key_store_type") String keyStoreType,
        @JsonProperty("protocol") String protocol
    ) {
        public GatewayTls() {
            this(false, null, null, null, null, null);
        }

        public GatewayTls {
            if (keyStoreType == null || keyStoreType.isBlank()) {
                keyStoreType = "PKCS12";
            }
            if (protocol == null || protocol.isBlank()) {
                protocol = "TLSv1.3";
            }
        }
    }

    public record GatewayBus(
        @JsonProperty("inbound_capacity") Integer inboundCapacity,
        @JsonProperty("outbound_capacity") Integer outboundCapacity
    ) {}

    public record GatewayAuth(
        String token,
        @JsonProperty("required_token_header") String requiredTokenHeader,
        Boolean required
    ) {
        public GatewayAuth(String token, String requiredTokenHeader, boolean required) {
            this(token, requiredTokenHeader, Boolean.valueOf(required));
        }

        public GatewayAuth(String token, String requiredTokenHeader) {
            this(token, requiredTokenHeader, null);
        }

        public GatewayAuth {
            String normalizedRequiredTokenHeader = requiredTokenHeader;
            if (normalizedRequiredTokenHeader == null || normalizedRequiredTokenHeader.isBlank()) {
                normalizedRequiredTokenHeader = "X-API-Key";
            }
            requiredTokenHeader = normalizedRequiredTokenHeader;
        }
    }

    public record GatewayRateLimit(
        boolean enabled,
        @JsonProperty("max_requests") int maxRequests,
        @JsonProperty("window_seconds") int windowSeconds
    ) {
        public GatewayRateLimit {
            if (maxRequests <= 0) {
                maxRequests = 100;
            }
            if (windowSeconds <= 0) {
                windowSeconds = 1;
            }
        }
    }

    public record ToolsConfig(WebToolsConfig web) {}

    public record AuditConfig(boolean enabled, String path, @JsonProperty("max_bytes") long maxBytes) {
        public AuditConfig {
            if (path == null || path.isBlank()) {
                path = ".jclaw/tool-audit.jsonl";
            }
            if (maxBytes <= 0) {
                maxBytes = 5_000_000L;
            }
        }
    }

    public record WebToolsConfig(
        BraveConfig brave,
        DuckDuckGoConfig duckduckgo
    ) {}

    public record BraveConfig(
        boolean enabled,
        @JsonProperty("api_key") String apiKey,
        @JsonProperty("max_results") int maxResults
    ) {}

    public record DuckDuckGoConfig(
        boolean enabled,
        @JsonProperty("max_results") int maxResults
    ) {}

    public record HeartbeatConfig(boolean enabled, int interval) {}

    public record DevicesConfig(
        boolean enabled,
        @JsonProperty("monitor_usb") boolean monitorUsb
    ) {}

    /**
     * Configures the context trust and provenance filtering system.
     * When enabled=false (the default), all context parts are accepted regardless of trust score.
     */
    public record TrustConfig(
        boolean enabled,
        @JsonProperty("minimum_trust") double minimumTrust,
        @JsonProperty("channel_trust") Map<String, Double> channelTrust,
        @JsonProperty("tool_trust") Map<String, Double> toolTrust,
        @JsonProperty("bootstrap_file_trust") Double bootstrapFileTrust,
        @JsonProperty("memory_trust") Double memoryTrust,
        @JsonProperty("excluded_provenances") List<String> excludedProvenances,
        @JsonProperty("required_categories") List<String> requiredCategories
    ) {
        public TrustConfig {
            if (channelTrust == null) channelTrust = Map.of();
            if (toolTrust == null) toolTrust = Map.of();
            if (excludedProvenances == null) excludedProvenances = List.of();
            if (requiredCategories == null) requiredCategories = List.of();
            // Null means "not configured" — apply defaults. Explicit 0.0 is intentional.
            if (bootstrapFileTrust == null) bootstrapFileTrust = 0.85;
            if (memoryTrust == null) memoryTrust = 0.7;
            validateTrustRange("minimum_trust", minimumTrust);
            validateTrustRange("bootstrap_file_trust", bootstrapFileTrust);
            validateTrustRange("memory_trust", memoryTrust);
            for (Map.Entry<String, Double> e : channelTrust.entrySet()) {
                validateTrustRange("channel_trust[" + e.getKey() + "]", e.getValue());
            }
            for (Map.Entry<String, Double> e : toolTrust.entrySet()) {
                validateTrustRange("tool_trust[" + e.getKey() + "]", e.getValue());
            }
        }

        private static void validateTrustRange(String field, double value) {
            if (value < 0.0 || value > 1.0) {
                throw new IllegalArgumentException(
                    "trust config field '" + field + "' must be in [0.0, 1.0] but was " + value);
            }
        }

        /** Returns a disabled trust config — all context parts are accepted. */
        public static TrustConfig disabled() {
            return new TrustConfig(false, 0.0, null, null, null, null, null, null);
        }
    }
}
