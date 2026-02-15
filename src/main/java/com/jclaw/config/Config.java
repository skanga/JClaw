package com.jclaw.config;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

public record Config(
    AgentsConfig agents,
    ChannelsConfig channels,
    ProvidersConfig providers,
    GatewayConfig gateway,
    ToolsConfig tools,
    HeartbeatConfig heartbeat,
    DevicesConfig devices
) {
    public Config {
        // Defensive copies and null-safe defaults
        if (agents == null) agents = new AgentsConfig(AgentDefaults.createDefault());
        if (channels == null) channels = new ChannelsConfig(null, null, null, null, null, null, null, null);
        if (providers == null) providers = new ProvidersConfig(null, null, null, null, null, null, null);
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
            20
        );
    }
}

public record ChannelsConfig(
    TelegramConfig telegram,
    DiscordConfig discord,
    SlackConfig slack,
    WhatsAppConfig whatsapp,
    FeishuConfig feishu,
    QQConfig qq,
    DingTalkConfig dingtalk,
    LINEConfig line
) {}

public record TelegramConfig(
    boolean enabled,
    String token,
    String proxy,
    @JsonProperty("allow_from") List<String> allowFrom
) {}

public record DiscordConfig(
    boolean enabled,
    String token,
    @JsonProperty("allow_from") List<String> allowFrom
) {}

public record SlackConfig(
    boolean enabled,
    @JsonProperty("bot_token") String botToken,
    @JsonProperty("app_token") String appToken,
    @JsonProperty("allow_from") List<String> allowFrom
) {}

public record WhatsAppConfig(
    boolean enabled,
    @JsonProperty("bridge_url") String bridgeUrl,
    @JsonProperty("allow_from") List<String> allowFrom
) {}

public record FeishuConfig(
    boolean enabled,
    @JsonProperty("app_id") String appId,
    @JsonProperty("app_secret") String appSecret,
    @JsonProperty("encrypt_key") String encryptKey,
    @JsonProperty("verification_token") String verificationToken,
    @JsonProperty("allow_from") List<String> allowFrom
) {}

public record QQConfig(
    boolean enabled,
    @JsonProperty("app_id") String appId,
    @JsonProperty("app_secret") String appSecret,
    @JsonProperty("allow_from") List<String> allowFrom
) {}

public record DingTalkConfig(
    boolean enabled,
    @JsonProperty("client_id") String clientId,
    @JsonProperty("client_secret") String clientSecret,
    @JsonProperty("allow_from") List<String> allowFrom
) {}

public record LINEConfig(
    boolean enabled,
    @JsonProperty("channel_secret") String channelSecret,
    @JsonProperty("channel_access_token") String channelAccessToken,
    @JsonProperty("webhook_host") String webhookHost,
    @JsonProperty("webhook_port") int webhookPort,
    @JsonProperty("webhook_path") String webhookPath,
    @JsonProperty("allow_from") List<String> allowFrom
) {}

public record ProvidersConfig(
    ProviderInfo anthropic,
    ProviderInfo openai,
    ProviderInfo openrouter,
    ProviderInfo groq,
    ProviderInfo zhipu,
    ProviderInfo gemini,
    ProviderInfo vllm
) {}

public record ProviderInfo(
    @JsonProperty("api_key") String apiKey,
    @JsonProperty("api_base") String apiBase,
    @JsonProperty("auth_method") String authMethod
) {}

public record GatewayConfig(String host, int port) {}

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
