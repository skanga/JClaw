package com.jclaw.config;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.util.List;

public record Config(
    AgentsConfig agents,
    ChannelsConfig channels,
    ProvidersConfig providers,
    GatewayConfig gateway,
    ToolsConfig tools,
    HeartbeatConfig heartbeat,
    DevicesConfig devices
) {
    public static Config createDefault() {
        return new Config(new AgentsConfig(AgentDefaults.createDefault()), null, null, null, null, null, null);
    }

    public Config {
        // Defensive copies and null-safe defaults
        if (agents == null) agents = new AgentsConfig(AgentDefaults.createDefault());
        if (channels == null) channels = new ChannelsConfig(null, null, null, null);
        if (providers == null) providers = new ProvidersConfig(null, null, null, null, null, null, null, null, null);
        if (gateway == null) gateway = new GatewayConfig("0.0.0.0", 8080);
        if (tools == null) tools = new ToolsConfig(null);
        if (heartbeat == null) heartbeat = new HeartbeatConfig(true, 30);
        if (devices == null) devices = new DevicesConfig(false, false);
    }

    public String workspacePath() {
        String workspace = agents.defaults().workspace();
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
        return new Config(agents(), channels(), providers, gateway(), tools(), heartbeat(), devices());
    }

    public Config withAgents(AgentsConfig agents) {
        return new Config(agents, channels(), providers(), gateway(), tools(), heartbeat(), devices());
    }

    public Config withChannels(ChannelsConfig channels) {
        return new Config(agents(), channels, providers(), gateway(), tools(), heartbeat(), devices());
    }

    public Config withGateway(GatewayConfig gateway) {
        return new Config(agents(), channels(), providers(), gateway, tools(), heartbeat(), devices());
    }

    public Config withTools(ToolsConfig tools) {
        return new Config(agents(), channels(), providers(), gateway(), tools, heartbeat(), devices());
    }

    public Config withHeartbeat(HeartbeatConfig heartbeat) {
        return new Config(agents(), channels(), providers(), gateway(), tools(), heartbeat, devices());
    }

    public Config withDevices(DevicesConfig devices) {
        return new Config(agents(), channels(), providers(), gateway(), tools(), heartbeat(), devices);
    }

    public record ProviderInfo(
        @JsonProperty("api_key") String apiKey,
        @JsonProperty("api_base") String apiBase,
        String proxy,
        @JsonProperty("auth_method") String authMethod,
        @JsonProperty("connect_mode") String connectMode,
        @JsonProperty("allow_dangerous_permissions") boolean allowDangerousPermissions
    ) {
        public ProviderInfo(
            String apiKey,
            String apiBase
        ) {
            this(apiKey, apiBase, null, null, null, false);
        }

        public ProviderInfo(
            String apiKey,
            String apiBase,
            String authMethod
        ) {
            this(apiKey, apiBase, null, authMethod, null, false);
        }

        public ProviderInfo(
            String apiKey,
            String apiBase,
            String authMethod,
            String connectMode
        ) {
            this(apiKey, apiBase, null, authMethod, connectMode, false);
        }
    }

    public record GatewayConfig(String host, int port, GatewayAuth auth, GatewayRateLimit rateLimit) {
        public GatewayConfig(String host, int port, GatewayAuth auth, GatewayRateLimit rateLimit) {
            this.host = host == null || host.isBlank() ? "0.0.0.0" : host;
            this.port = (port <= 0 || port > 65535) ? 8080 : port;
            this.auth = auth == null ? new GatewayAuth(null, "X-API-Key") : auth;
            this.rateLimit = rateLimit == null ? new GatewayRateLimit(false, 100, 1) : rateLimit;
        }

        public GatewayConfig(String host, int port) {
            this(host, port, null, null);
        }
    }

    public record GatewayAuth(
        String token,
        @JsonProperty("required_token_header") String requiredTokenHeader
    ) {
        public GatewayAuth(String token, String requiredTokenHeader) {
            this.token = token;
            this.requiredTokenHeader = (requiredTokenHeader == null || requiredTokenHeader.isBlank())
                ? "X-API-Key"
                : requiredTokenHeader;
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
}
