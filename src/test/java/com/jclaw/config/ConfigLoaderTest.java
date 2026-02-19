package com.jclaw.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class ConfigLoaderTest {
    @Test
    void testLoadConfig(@TempDir Path tempDir) throws Exception {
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
        assertNotNull(config);
        assertEquals("/tmp/workspace", config.agents().defaults().workspace());
        assertEquals("claude-3-5-sonnet-20241022", config.agents().defaults().model());
        assertEquals(8192, config.agents().defaults().maxTokens());
    }

    @Test
    void testDefaultConfig() {
        Config config = ConfigLoader.createDefault();
        assertNotNull(config);
        assertTrue(config.agents().defaults().workspace().contains(".jclaw"));
        assertEquals(20, config.agents().defaults().maxToolIterations());
    }

    @Test
    void testLoadRejectsUnknownRootKey(@TempDir Path tempDir) throws Exception {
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
    void testLoadRejectsUnknownNestedKey(@TempDir Path tempDir) throws Exception {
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
    void testLoadRejectsRemovedChannelFamilies(@TempDir Path tempDir) throws Exception {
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
    void testLoadAppliesEnvironmentOverrides(@TempDir Path tempDir) throws Exception {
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

        Map<String, String> environment = Map.of(
            "JCLAW_AGENTS_DEFAULTS_MODEL", "gpt-4o-mini",
            "JCLAW_AGENTS_DEFAULTS_MAX_TOOL_ITERATIONS", "42",
            "JCLAW_CHANNELS_TELEGRAM_ALLOW_FROM", "123456,7890",
            "JCLAW_CHANNELS_TELEGRAM_PROXY", "http://127.0.0.1:7890",
            "JCLAW_PROVIDERS_OPENAI_API_KEY", "openai-env-key",
            "JCLAW_GATEWAY_PORT", "9090",
            "JCLAW_HEARTBEAT_ENABLED", "false",
            "JCLAW_TOOLS_WEB_DUCKDUCKGO_MAX_RESULTS", "9"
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

        assertNotNull(config.tools().web().duckduckgo());
        assertEquals(9, config.tools().web().duckduckgo().maxResults());
    }

    @Test
    void testLoadUsesJclawPrefixWithoutFallbackToCompatPrefix(@TempDir Path tempDir) throws Exception {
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
    void testLoadAppliesTelegramMediumProxyEnvironmentVariable(@TempDir Path tempDir) throws Exception {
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
    void testLoadRejectsInvalidEnvironmentValue(@TempDir Path tempDir) throws Exception {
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
    void testLoadAppliesGitHubCopilotEnvironmentOverrides(@TempDir Path tempDir) throws Exception {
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
    void testLoadParsesProviderProxyAndNvidiaConfigFields(@TempDir Path tempDir) throws Exception {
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
    void testLoadAppliesNvidiaAndProxyEnvironmentOverrides(@TempDir Path tempDir) throws Exception {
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

}
