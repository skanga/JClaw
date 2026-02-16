// src/test/java/com/jclaw/providers/ProviderFactoryTest.java
package com.jclaw.providers;

import com.jclaw.auth.AuthStore;
import com.jclaw.providers.backends.ClaudeCodeBackend;
import com.jclaw.providers.backends.CodexBackend;
import com.jclaw.providers.backends.GitHubCopilotBackend;
import com.jclaw.providers.unified.UnifiedBackendProvider;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class ProviderFactoryTest {
    @Test
    void testCreateAnthropicProviderRequiresCredentials() {
        Config config = ConfigLoader.createDefault();
        IllegalArgumentException error =
            assertThrows(IllegalArgumentException.class, () -> ProviderFactory.create(config));
        assertTrue(error.getMessage().toLowerCase().contains("anthropic"));
    }

    @Test
    void testCreateOpenAIProvider() {
        Config config = withProviders(
            "openai",
            "gpt-4o-mini",
            new Config.ProvidersConfig(
                null,
                providerInfo("openai-key", null),
                null,
                null,
                null,
                null,
                null
            )
        );

        LLMProvider provider = ProviderFactory.create(config);
        assertInstanceOf(OpenAICompatibleProvider.class, provider);
    }

    @Test
    void testAuthMethodOnlyAnthropicConfigRequiresStoredToken() {
        Config config = withProviders(
            "anthropic",
            "claude-3-5-sonnet-20241022",
            new Config.ProvidersConfig(
                providerInfo(null, null, "token"),
                null,
                null,
                null,
                null,
                null,
                null
            )
        );

        IllegalArgumentException error =
            assertThrows(IllegalArgumentException.class, () -> ProviderFactory.create(config));
        assertTrue(error.getMessage().contains("auth_method"));
    }

    @Test
    void testAuthMethodOnlyOpenAIConfigRequiresStoredToken() {
        Config config = withProviders(
            "openai",
            "gpt-4o-mini",
            new Config.ProvidersConfig(
                null,
                providerInfo(null, null, "oauth"),
                null,
                null,
                null,
                null,
                null
            )
        );

        IllegalArgumentException error =
            assertThrows(IllegalArgumentException.class, () -> ProviderFactory.create(config));
        assertTrue(error.getMessage().contains("auth_method"));
    }

    @Test
    void testModelBasedProviderSelection() {
        Config config = withProviders(
            "",
            "gpt-4o-mini",
            new Config.ProvidersConfig(
                providerInfo(null, null),
                providerInfo("openai-key", "https://api.openai.com/v1"),
                null,
                null,
                null,
                null,
                null
            )
        );

        LLMProvider provider = ProviderFactory.create(config);
        assertInstanceOf(OpenAICompatibleProvider.class, provider);
    }

    @Test
    void testModelFallbackToVllmWhenOpenRouterUnavailable() {
        Config config = withProviders(
            "",
            "llama-3.1-70b",
            new Config.ProvidersConfig(
                null,
                null,
                null,
                null,
                null,
                null,
                providerInfo("vllm-key", "https://api.openai.com/v1")
            )
        );

        LLMProvider provider = ProviderFactory.create(config);
        assertInstanceOf(OpenAICompatibleProvider.class, provider);
    }

    @Test
    void testNvidiaAliasMapsToVllm() {
        Config config = withProviders(
            "nvidia",
            "nvidia/llama-3.1-405b",
            new Config.ProvidersConfig(
                null,
                null,
                null,
                null,
                null,
                null,
                providerInfo("vllm-key", "https://integrate.api.nvidia.com/v1")
            )
        );

        LLMProvider provider = ProviderFactory.create(config);
        assertInstanceOf(OpenAICompatibleProvider.class, provider);
    }

    @Test
    void testUnknownProviderIsRejectedDeterministically() {
        Config config = withProviders(
            "not-a-provider",
            "claude-sonnet-4",
            new Config.ProvidersConfig(
                providerInfo("anthropic-key", "https://api.anthropic.com/v1"),
                null,
                null,
                null,
                null,
                null,
                null
            )
        );

        IllegalArgumentException error =
            assertThrows(IllegalArgumentException.class, () -> ProviderFactory.create(config));
        assertTrue(error.getMessage().contains("Unsupported provider"));
    }

    @Test
    void testExplicitProviderMisconfigurationDoesNotFallback() {
        Config config = withProviders(
            "anthropic",
            "claude-3-5-sonnet-20241022",
            new Config.ProvidersConfig(
                new Config.ProviderInfo("", "", null), // anthropic missing credentials
                null,
                providerInfo("openrouter-key", "https://openrouter.ai/api/v1"),
                null,
                null,
                null,
                null
            )
        );

        IllegalArgumentException error =
            assertThrows(IllegalArgumentException.class, () -> ProviderFactory.create(config));
        assertTrue(error.getMessage().toLowerCase().contains("anthropic"));
    }

    @Test
    void testCreateThrowsWhenNoMatchingProvider() {
        Config config = withProviders(
            "openrouter",
            "openrouter-model",
            new Config.ProvidersConfig(
                null,
                null,
                null,
                null,
                null,
                null,
                null
            )
        );

        assertThrows(IllegalArgumentException.class, () -> ProviderFactory.create(config));
    }

    @Test
    void testMoonshotHintNoLongerOverridesValidOpenAIModelHint() {
        Config config = withProviders(
            "",
            "moonshot-gpt-4o-mini",
            new Config.ProvidersConfig(
                null,
                providerInfo("openai-key", "https://api.openai.com/v1"),
                null,
                null,
                null,
                null,
                null
            )
        );

        LLMProvider provider = ProviderFactory.create(config);
        assertInstanceOf(OpenAICompatibleProvider.class, provider);
    }

    @Test
    void testDeepSeekPrefixNoLongerOverridesValidOpenAIModelHint() {
        Config config = withProviders(
            "",
            "deepseek/gpt-4o-mini",
            new Config.ProvidersConfig(
                null,
                providerInfo("openai-key", "https://api.openai.com/v1"),
                null,
                null,
                null,
                null,
                null
            )
        );

        LLMProvider provider = ProviderFactory.create(config);
        assertInstanceOf(OpenAICompatibleProvider.class, provider);
    }

    @Test
    void testRemovedProvidersAreRejectedDeterministically() {
        for (String provider : new String[] {"deepseek", "moonshot", "shengsuanyun"}) {
            Config config = withProviders(
                provider,
                "model-name",
                new Config.ProvidersConfig(
                    providerInfo("anthropic-key", "https://api.anthropic.com/v1"),
                    providerInfo("openai-key", "https://api.openai.com/v1"),
                    providerInfo("openrouter-key", "https://openrouter.ai/api/v1"),
                    null,
                    null,
                    null,
                    null
                )
            );

            IllegalArgumentException error =
                assertThrows(IllegalArgumentException.class, () -> ProviderFactory.create(config));
            assertTrue(error.getMessage().contains("Unsupported provider"));
        }
    }

    @Test
    void testClaudeCodeAliasesRouteToUnifiedClaudeBackend() throws Exception {
        for (String alias : new String[] {"claude-cli", "claude-code", "claudecode"}) {
            Config config = withProviders(
                alias,
                "claude-code",
                new Config.ProvidersConfig(
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null
                )
            );

            LLMProvider provider = ProviderFactory.create(config);
            UnifiedBackendProvider unified = assertInstanceOf(UnifiedBackendProvider.class, provider);
            assertInstanceOf(ClaudeCodeBackend.class, extractUnifiedBackend(unified));
        }
    }

    @Test
    void testOpenAiAuthMethodRoutesToUnifiedCodexBackend() throws Exception {
        Path dir = Files.createTempDirectory("jclaw-provider-factory-test");
        Path storePath = dir.resolve("auth.json");
        String previous = System.getProperty("jclaw.auth.store");

        try {
            System.setProperty("jclaw.auth.store", storePath.toString());
            AuthStore.saveCredential(
                "openai",
                new AuthStore.AuthCredential("stored-token", "oauth", "account-1", "refresh-1", Instant.now().plusSeconds(3600))
            );

            Config config = withProviders(
                "openai",
                "gpt-4o",
                new Config.ProvidersConfig(
                    null,
                    providerInfo(null, null, "oauth"),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null
                )
            );

            LLMProvider provider = ProviderFactory.create(config);
            UnifiedBackendProvider unified = assertInstanceOf(UnifiedBackendProvider.class, provider);
            assertInstanceOf(CodexBackend.class, extractUnifiedBackend(unified));
        } finally {
            if (previous == null) {
                System.clearProperty("jclaw.auth.store");
            } else {
                System.setProperty("jclaw.auth.store", previous);
            }

            if (Files.exists(storePath)) {
                Files.delete(storePath);
            }
            Files.delete(dir);
        }
    }

    @Test
    void testGitHubCopilotAliasesRouteToUnifiedCopilotBackend() throws Exception {
        for (String alias : new String[] {"github_copilot", "copilot"}) {
            Config config = withProviders(
                alias,
                "gpt-4.1",
                new Config.ProvidersConfig(
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    providerInfo(null, "localhost:4321", null, "grpc")
                )
            );

            LLMProvider provider = ProviderFactory.create(config);
            UnifiedBackendProvider unified = assertInstanceOf(UnifiedBackendProvider.class, provider);
            assertInstanceOf(GitHubCopilotBackend.class, extractUnifiedBackend(unified));
        }
    }

    private static Config withProviders(String provider, String model, Config.ProvidersConfig providers) {
        Config defaultsConfig = ConfigLoader.createDefault();
        return new Config(
            new Config.AgentsConfig(
                new Config.AgentDefaults(
                    defaultsConfig.agents().defaults().workspace(),
                    defaultsConfig.agents().defaults().restrictToWorkspace(),
                    provider,
                    model,
                    defaultsConfig.agents().defaults().maxTokens(),
                    defaultsConfig.agents().defaults().temperature(),
                    defaultsConfig.agents().defaults().maxToolIterations()
                )
            ),
            defaultsConfig.channels(),
            providers,
            defaultsConfig.gateway(),
            defaultsConfig.tools(),
            defaultsConfig.heartbeat(),
            defaultsConfig.devices()
        );
    }

    private static Config.ProviderInfo providerInfo(String apiKey, String apiBase) {
        return new Config.ProviderInfo(apiKey, apiBase, null);
    }

    private static Config.ProviderInfo providerInfo(String apiKey, String apiBase, String authMethod) {
        return new Config.ProviderInfo(apiKey, apiBase, authMethod);
    }

    private static Config.ProviderInfo providerInfo(
        String apiKey,
        String apiBase,
        String authMethod,
        String connectMode
    ) {
        return new Config.ProviderInfo(apiKey, apiBase, authMethod, connectMode);
    }

    private static Object extractUnifiedBackend(UnifiedBackendProvider provider) throws Exception {
        Field field = UnifiedBackendProvider.class.getDeclaredField("backend");
        field.setAccessible(true);
        return field.get(provider);
    }
}
