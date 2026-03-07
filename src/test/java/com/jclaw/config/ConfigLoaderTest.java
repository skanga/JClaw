package com.jclaw.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class ConfigLoaderTest {
    @Test
    void defaultPolicyPathUsesJclawHome(@TempDir Path homeDir) {
        String previousHome = System.getProperty("user.home");
        try {
            System.setProperty("user.home", homeDir.toString());
            assertEquals(homeDir.resolve(".jclaw").resolve("policy.json"), ConfigLoader.getDefaultPolicyPath());
        } finally {
            System.setProperty("user.home", previousHome);
        }
    }

    @Test
    void loadsValidConfigFromFile(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "model": "claude-3-5-sonnet-20241022",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20
                }
              },
              "gateway": {
                "max_websocket_connections": 42
              }
            }
            """);

        Config config = ConfigLoader.load(configFile, Map.of());
        assertNotNull(config);
        assertEquals("/tmp/workspace", config.agents().defaults().workspace());
        assertEquals("claude-3-5-sonnet-20241022", config.agents().defaults().model());
        assertEquals(8192, config.agents().defaults().maxTokens());
        assertEquals(42, config.gateway().maxWebSocketConnections());
    }

    @Test
    void createsDefaultConfigWithFallbacks() {
        Config config = ConfigLoader.createDefault();
        assertNotNull(config);
        assertTrue(config.agents().defaults().workspace().contains(".jclaw"));
        assertEquals(20, config.agents().defaults().maxToolIterations());
        assertNotNull(config.audit());
        assertTrue(config.audit().enabled());
        assertEquals(".jclaw/tool-audit.jsonl", config.audit().path());
        assertEquals("TLSv1.3", config.gateway().tls().protocol());
    }

    @Test
    void loadRejectsUnknownRootKey(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "model": "claude-3-5-sonnet-20241022",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20
                }
              },
              "chanels": {}
            }
            """);

        Exception error = assertThrows(Exception.class, () -> ConfigLoader.load(configFile, Map.of()));
        assertTrue(error.getMessage().contains("unknown key"));
        assertTrue(error.getMessage().contains("chanels"));
    }

    @Test
    void loadRejectsUnknownNestedKey(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "model": "claude-3-5-sonnet-20241022",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20,
                  "temperatur": 0.7
                }
              }
            }
            """);

        Exception error = assertThrows(Exception.class, () -> ConfigLoader.load(configFile, Map.of()));
        assertTrue(error.getMessage().contains("unknown key"));
        assertTrue(error.getMessage().contains("agents.defaults.temperatur"));
    }

    @Test
    void loadRejectsBlankWorkspacePath(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": ""
                }
              }
            }
            """);

        Exception error = assertThrows(Exception.class, () -> ConfigLoader.load(configFile, Map.of()));
        assertTrue(error.getMessage().contains("agents.defaults.workspace must be set"));
    }

    @Test
    void loadRejectsInvalidWorkspacePath(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "nul\\u0000path"
                }
              }
            }
            """);

        Exception error = assertThrows(Exception.class, () -> ConfigLoader.load(configFile, Map.of()));
        assertTrue(error.getMessage().contains("agents.defaults.workspace is invalid"));
    }

    @Test
    void loadRejectsRemovedChannelFamilies(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "channels": {
                "feishu": {
                  "enabled": true
                }
              }
            }
            """);

        Exception error = assertThrows(Exception.class, () -> ConfigLoader.load(configFile, Map.of()));
        assertTrue(error.getMessage().contains("unknown key"));
        assertTrue(error.getMessage().contains("channels.feishu"));
    }

    @Test
    void loadAppliesEnvironmentOverrides(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "provider": "anthropic",
                  "model": "claude-3-5-sonnet-20241022",
                  "max_tokens": 8192,
                  "temperature": 0.7,
                  "max_tool_iterations": 20
                }
              },
              "gateway": {
                "host": "0.0.0.0",
                "port": 8080
              }
            }
            """);

        Map<String, String> environment = Map.ofEntries(
            Map.entry("JCLAW_AGENTS_DEFAULTS_MODEL", "gpt-4o-mini"),
            Map.entry("JCLAW_AGENTS_DEFAULTS_MAX_TOOL_ITERATIONS", "42"),
            Map.entry("JCLAW_CHANNELS_TELEGRAM_ALLOW_FROM", "123456,7890"),
            Map.entry("JCLAW_CHANNELS_TELEGRAM_PROXY", "http://127.0.0.1:7890"),
            Map.entry("JCLAW_PROVIDERS_OPENAI_API_KEY", "openai-env-key"),
            Map.entry("JCLAW_PROVIDERS_OPENAI_OAUTH_CLIENT_ID", "openai-env-client-id"),
            Map.entry("JCLAW_GATEWAY_PORT", "9090"),
            Map.entry("JCLAW_HEARTBEAT_ENABLED", "false"),
            Map.entry("JCLAW_TOOLS_WEB_DUCKDUCKGO_MAX_RESULTS", "9"),
            Map.entry("JCLAW_GATEWAY_TLS_ENABLED", "true"),
            Map.entry("JCLAW_GATEWAY_TLS_KEY_STORE_PATH", "/tmp/gateway.p12"),
            Map.entry("JCLAW_GATEWAY_TLS_KEY_STORE_PASSWORD", "super-secret"),
            Map.entry("JCLAW_GATEWAY_TLS_KEY_STORE_TYPE", "PKCS12"),
            Map.entry("JCLAW_GATEWAY_TLS_PROTOCOL", "TLSv1.3"),
            Map.entry("JCLAW_GATEWAY_MAX_WEBSOCKET_CONNECTIONS", "250")
        );

        Config config = ConfigLoader.load(configFile, environment);
        assertEquals("gpt-4o-mini", config.agents().defaults().model());
        assertEquals(42, config.agents().defaults().maxToolIterations());
        assertEquals(9090, config.gateway().port());
        assertFalse(config.heartbeat().enabled());

        assertNotNull(config.channels().telegram());
        assertEquals(2, config.channels().telegram().allowFrom().size());
        assertEquals("123456", config.channels().telegram().allowFrom().getFirst());
        assertEquals("http://127.0.0.1:7890", config.channels().telegram().proxy());

        assertNotNull(config.providers().openai());
        assertEquals("openai-env-key", config.providers().openai().apiKey());
        assertEquals("openai-env-client-id", config.providers().openai().oauthClientId());

        assertNotNull(config.tools().web().duckduckgo());
        assertEquals(9, config.tools().web().duckduckgo().maxResults());
        assertTrue(config.gateway().tls().enabled());
        assertEquals("/tmp/gateway.p12", config.gateway().tls().keyStorePath());
        assertEquals("super-secret", config.gateway().tls().keyStorePassword());
        assertEquals("PKCS12", config.gateway().tls().keyStoreType());
        assertEquals("TLSv1.3", config.gateway().tls().protocol());
        assertEquals(250, config.gateway().maxWebSocketConnections());
    }

    @Test
    void loadRejectsEnabledGatewayTlsWithoutKeystorePath(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "provider": "anthropic",
                  "model": "claude-3-5-sonnet-20241022",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20
                }
              },
              "gateway": {
                "tls": {
                  "enabled": true
                }
              }
            }
            """);

        Exception error = assertThrows(Exception.class, () -> ConfigLoader.load(configFile, Map.of()));
        assertTrue(error.getMessage().contains("gateway.tls.key_store_path"));
        assertTrue(error.getMessage().contains("gateway.tls.key_store_password"));
    }

    @Test
    void loadAppliesAuditDefaults(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "provider": "anthropic",
                  "model": "claude-3-5-sonnet-20241022",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20
                }
              }
            }
            """);

        Config config = ConfigLoader.load(configFile, Map.of());
        assertNotNull(config.audit());
        assertTrue(config.audit().enabled());
        assertEquals(".jclaw/tool-audit.jsonl", config.audit().path());
    }

    @Test
    void loadAppliesAuditEnvironmentOverrides(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "provider": "anthropic",
                  "model": "claude-3-5-sonnet-20241022",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20
                }
              }
            }
            """);

        Map<String, String> environment = Map.of(
            "JCLAW_AUDIT_ENABLED", "false",
            "JCLAW_AUDIT_PATH", "custom/audit.log"
        );

        Config config = ConfigLoader.load(configFile, environment);
        assertFalse(config.audit().enabled());
        assertEquals("custom/audit.log", config.audit().path());
    }

    @Test
    void loadRejectsInvalidAuditPath(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "provider": "anthropic",
                  "model": "claude-3-5-sonnet-20241022",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20
                }
              },
              "audit": {
                "path": "nul\\u0000path"
              }
            }
            """);

        Exception error = assertThrows(Exception.class, () -> ConfigLoader.load(configFile, Map.of()));
        assertTrue(error.getMessage().contains("audit.path"));
    }

    @Test
    void loadUsesJclawPrefixWithoutFallbackToCompatPrefix(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "provider": "anthropic",
                  "model": "claude-3-5-sonnet-20241022",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20
                }
              }
            }
            """);

        Map<String, String> environment = Map.of(
            "JCLAW_AGENTS_DEFAULTS_PROVIDER", "openai"
        );

        Config config = ConfigLoader.load(configFile, environment);
        assertEquals("openai", config.agents().defaults().provider());
    }

    @Test
    void loadAppliesTelegramMediumProxyEnvironmentVariable(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "provider": "openai",
                  "model": "gpt-4o-mini",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20
                }
              }
            }
            """);

        Map<String, String> environment = Map.of(
            "JCLAW_CHANNELS_TELEGRAM_MEDIUM_PROXY", "http://127.0.0.1:7070",
            "JCLAW_CHANNELS_TELEGRAM_PROXY", "http://127.0.0.1:9090"
        );

        Config config = ConfigLoader.load(configFile, environment);
        assertNotNull(config.channels().telegram());
        assertEquals("http://127.0.0.1:9090", config.channels().telegram().proxy());
    }

    @Test
    void loadRejectsInvalidEnvironmentValue(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "model": "claude-3-5-sonnet-20241022",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20
                }
              }
            }
            """);

        Map<String, String> environment = Map.of(
            "JCLAW_AGENTS_DEFAULTS_MAX_TOKENS", "not-an-int"
        );

        Exception error = assertThrows(Exception.class, () -> ConfigLoader.load(configFile, environment));
        assertTrue(error.getMessage().contains("JCLAW_AGENTS_DEFAULTS_MAX_TOKENS"));
    }

    @Test
    void loadAppliesGitHubCopilotEnvironmentOverrides(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "provider": "github_copilot",
                  "model": "gpt-4.1",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20
                }
              }
            }
            """);

        Map<String, String> environment = Map.of(
            "JCLAW_PROVIDERS_GITHUB_COPILOT_API_BASE", "localhost:4321",
            "JCLAW_PROVIDERS_GITHUB_COPILOT_CONNECT_MODE", "grpc"
        );

        Config config = ConfigLoader.load(configFile, environment);
        assertNotNull(config.providers().githubCopilot());
        assertEquals("localhost:4321", config.providers().githubCopilot().apiBase());
        assertEquals("grpc", config.providers().githubCopilot().connectMode());
    }

    @Test
    void loadParsesProviderProxyAndNvidiaConfigFields(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "provider": "openai",
                  "model": "gpt-4o-mini",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20
                }
              },
              "providers": {
                "openai": {
                  "api_key": "openai-key",
                  "api_base": "https://api.openai.com/v1",
                  "proxy": "http://127.0.0.1:8080",
                  "auth_method": "token"
                },
                "nvidia": {
                  "api_key": "nvidia-key",
                  "api_base": "https://integrate.api.nvidia.com/v1",
                  "proxy": "http://127.0.0.1:8888"
                },
                "github_copilot": {
                  "api_base": "localhost:4321",
                  "connect_mode": "grpc"
                }
              }
            }
            """);

        Config config = ConfigLoader.load(configFile, Map.of());
        assertNotNull(config.providers().openai());
        assertEquals("http://127.0.0.1:8080", config.providers().openai().proxy());
        assertNotNull(config.providers().nvidia());
        assertEquals("nvidia-key", config.providers().nvidia().apiKey());
        assertEquals("https://integrate.api.nvidia.com/v1", config.providers().nvidia().apiBase());
        assertEquals("http://127.0.0.1:8888", config.providers().nvidia().proxy());
        assertNotNull(config.providers().githubCopilot());
        assertEquals("grpc", config.providers().githubCopilot().connectMode());
    }

    @Test
    void trustConfigDefaultsToDisabled() {
        Config config = ConfigLoader.createDefault();
        assertNotNull(config.trust());
        assertFalse(config.trust().enabled(), "Trust filtering should be disabled by default");
        assertEquals(0.0, config.trust().minimumTrust());
    }

    @Test
    void trustConfigNullFieldDefaultsToDisabled(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "model": "claude-3-5-sonnet-20241022",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20
                }
              }
            }
            """);

        Config config = ConfigLoader.load(configFile, Map.of());
        assertNotNull(config.trust());
        assertFalse(config.trust().enabled());
    }

    @Test
    void trustConfigDeserializesFromJson(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "model": "claude-3-5-sonnet-20241022",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20
                }
              },
              "trust": {
                "enabled": true,
                "minimum_trust": 0.75,
                "channel_trust": { "discord": 0.6 },
                "tool_trust": { "web_fetch": 0.4 },
                "bootstrap_file_trust": 0.8,
                "memory_trust": 0.65,
                "excluded_provenances": ["tool_result:web_fetch"],
                "required_categories": ["system"]
              }
            }
            """);

        Config config = ConfigLoader.load(configFile, Map.of());
        assertNotNull(config.trust());
        assertTrue(config.trust().enabled());
        assertEquals(0.75, config.trust().minimumTrust(), 0.001);
        assertEquals(0.6, config.trust().channelTrust().get("discord"), 0.001);
        assertEquals(0.4, config.trust().toolTrust().get("web_fetch"), 0.001);
        assertEquals(0.8, config.trust().bootstrapFileTrust(), 0.001);
        assertEquals(0.65, config.trust().memoryTrust(), 0.001);
        assertTrue(config.trust().excludedProvenances().contains("tool_result:web_fetch"));
        assertTrue(config.trust().requiredCategories().contains("system"));
    }

    @Test
    void trustConfigExplicitZeroBootstrapFileTrustPreserved(@TempDir Path tempDir) throws Exception {
        // Explicit 0.0 in JSON must survive round-trip — the whole reason bootstrapFileTrust uses boxed Double.
        // If null-defaulting used double instead of Double, 0.0 would be indistinguishable from "not set".
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "model": "claude-3-5-sonnet-20241022",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20
                }
              },
              "trust": {
                "enabled": true,
                "minimum_trust": 0.0,
                "bootstrap_file_trust": 0.0,
                "memory_trust": 0.0
              }
            }
            """);

        Config config = ConfigLoader.load(configFile, Map.of());
        assertEquals(0.0, config.trust().bootstrapFileTrust(), 0.0,
            "explicit bootstrap_file_trust: 0.0 must not be replaced by the 0.85 default");
        assertEquals(0.0, config.trust().memoryTrust(), 0.0,
            "explicit memory_trust: 0.0 must not be replaced by the 0.70 default");
    }

    @Test
    void withTrustWither() {
        Config config = ConfigLoader.createDefault();
        Config.TrustConfig trustConfig = new Config.TrustConfig(
                true, 0.8, Map.of(), Map.of(), 0.85, 0.7, List.of(), List.of()
        );
        Config updated = config.withTrust(trustConfig);
        assertTrue(updated.trust().enabled());
        assertEquals(0.8, updated.trust().minimumTrust(), 0.001);
        // Other fields preserved
        assertNotNull(updated.agents());
        assertNotNull(updated.gateway());
    }

    @Test
    void loadAppliesNvidiaAndProxyEnvironmentOverrides(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "provider": "nvidia",
                  "model": "meta/llama",
                  "max_tokens": 8192,
                  "max_tool_iterations": 20
                }
              }
            }
            """);

        Map<String, String> environment = Map.of(
            "JCLAW_PROVIDERS_OPENAI_PROXY", "http://127.0.0.1:8080",
            "JCLAW_PROVIDERS_NVIDIA_API_KEY", "nvidia-env-key",
            "JCLAW_PROVIDERS_NVIDIA_API_BASE", "https://integrate.api.nvidia.com/v1",
            "JCLAW_PROVIDERS_NVIDIA_PROXY", "http://127.0.0.1:8888"
        );

        Config config = ConfigLoader.load(configFile, environment);
        assertNotNull(config.providers().openai());
        assertEquals("http://127.0.0.1:8080", config.providers().openai().proxy());
        assertNotNull(config.providers().nvidia());
        assertEquals("nvidia-env-key", config.providers().nvidia().apiKey());
        assertEquals("https://integrate.api.nvidia.com/v1", config.providers().nvidia().apiBase());
        assertEquals("http://127.0.0.1:8888", config.providers().nvidia().proxy());
    }

    @Test
    void publicHostDefaultsRateLimitingWhenMissing(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "gateway": {
                "host": "0.0.0.0",
                "port": 9090
              }
            }
            """);

        Config config = ConfigLoader.load(configFile, Map.of());
        assertTrue(config.gateway().rateLimit().enabled());
        assertEquals(60, config.gateway().rateLimit().maxRequests());
        assertEquals(60, config.gateway().rateLimit().windowSeconds());
    }

    @Test
    void loopbackHostKeepsRateLimitingDisabledByDefault(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "gateway": {
                "host": "127.0.0.1",
                "port": 9090
              }
            }
            """);

        Config config = ConfigLoader.load(configFile, Map.of());
        assertFalse(config.gateway().rateLimit().enabled());
    }

    @Test
    void loadsProxyAndInsecureFlags(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "gateway": {
                "host": "0.0.0.0",
                "port": 8443,
                "allow_insecure_http": true,
                "trust_proxy": true,
                "trusted_hops": 2
              }
            }
            """);

        Config config = ConfigLoader.load(configFile, Map.of());
        assertTrue(config.gateway().allowInsecureHttp());
        assertTrue(config.gateway().trustProxy());
        assertEquals(2, config.gateway().trustedHops());
    }

}
