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

        assertNotNull(config.providers().openai());
        assertEquals("openai-env-key", config.providers().openai().apiKey());

        assertNotNull(config.tools().web().duckduckgo());
        assertEquals(9, config.tools().web().duckduckgo().maxResults());
    }

    @Test
    void testLoadSupportsPicoclawCompatibleEnvPrefix(@TempDir Path tempDir) throws Exception {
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
            "PICOCLAW_AGENTS_DEFAULTS_PROVIDER", "openai",
            "PICOCLAW_PROVIDERS_OPENAI_API_KEY", "compat-openai-key"
        );

        Config config = ConfigLoader.load(configFile, environment);
        assertEquals("openai", config.agents().defaults().provider());
        assertNotNull(config.providers().openai());
        assertEquals("compat-openai-key", config.providers().openai().apiKey());
    }

    @Test
    void testLoadPrefersJclawPrefixWhenBothPrefixesArePresent(@TempDir Path tempDir) throws Exception {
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
            "JCLAW_AGENTS_DEFAULTS_PROVIDER", "openai",
            "PICOCLAW_AGENTS_DEFAULTS_PROVIDER", "anthropic"
        );

        Config config = ConfigLoader.load(configFile, environment);
        assertEquals("openai", config.agents().defaults().provider());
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

}
