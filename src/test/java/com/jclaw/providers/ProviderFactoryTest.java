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
import java.lang.reflect.Method;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ProviderFactoryTest {
    @Test
    void testResolveModelStripsNvidiaPrefixForVllm() throws Exception {
        Method resolveModel = ProviderFactory.class.getDeclaredMethod("resolveModel", String.class, String.class);
        resolveModel.setAccessible(true);

        String resolvedVllm = (String) resolveModel.invoke(null, "vllm", "nvidia/llama-3.1-405b");
        assertEquals("llama-3.1-405b", resolvedVllm);

        String resolvedNvidia = (String) resolveModel.invoke(null, "nvidia", "nvidia/llama-3.1-405b");
        assertEquals("llama-3.1-405b", resolvedNvidia);

        String resolvedOpenRouter = (String) resolveModel.invoke(null, "openrouter", "nvidia/llama-3.1-405b");
        assertEquals("llama-3.1-405b", resolvedOpenRouter);
    }

    @Test
    void testResolveModelDefaultsByProvider() throws Exception {
        Method resolveModel = ProviderFactory.class.getDeclaredMethod("resolveModel", String.class, String.class);
        resolveModel.setAccessible(true);

        assertEquals("gpt-4o-mini", resolveModel.invoke(null, "openai", ""));
        assertEquals("openai/gpt-4o-mini", resolveModel.invoke(null, "openrouter", ""));
        assertEquals("claude-3-5-sonnet-20241022", resolveModel.invoke(null, "anthropic", ""));
        assertEquals("llama-3.1-70b", resolveModel.invoke(null, "nvidia", ""));
        assertEquals("llama-3.1-70b", resolveModel.invoke(null, "vllm", ""));
    }

    @Test
    void testResolveByModelHintPrefersOpenRouterForOpenRouterPrefix() throws Exception {
        Method resolveByModelHint = ProviderFactory.class.getDeclaredMethod(
            "resolveByModelHint",
            Config.ProvidersConfig.class,
            String.class
        );
        resolveByModelHint.setAccessible(true);

        Config.ProvidersConfig providers = new Config.ProvidersConfig(
            null,
            providerInfo("openai-key", "https://api.openai.com/v1"),
            providerInfo("openrouter-key", "https://openrouter.ai/api/v1"),
            null,
            null,
            null,
            null,
            null,
            null
        );

        Object resolved = resolveByModelHint.invoke(null, providers, "openrouter/meta-llama/llama-3.1-8b-instruct");
        Method providerMethod = resolved.getClass().getMethod("provider");
        assertEquals("openrouter", providerMethod.invoke(resolved));
    }

    @Test
    void testResolveByModelHintReturnsNullWhenHintTargetProviderNotConfigured() throws Exception {
        Method resolveByModelHint = ProviderFactory.class.getDeclaredMethod(
            "resolveByModelHint",
            Config.ProvidersConfig.class,
            String.class
        );
        resolveByModelHint.setAccessible(true);

        Config.ProvidersConfig providers = new Config.ProvidersConfig(
            null,
            providerInfo("openai-key", "https://api.openai.com/v1"),
            null,
            null,
            null,
            null,
            null,
            null,
            null
        );

        Object resolved = resolveByModelHint.invoke(null, providers, "openrouter/meta-llama/llama-3.1-8b-instruct");
        assertNull(resolved);
    }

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
    void testOpenAiProviderAppliesConfiguredProxy() throws Exception {
        Config config = withProviders(
            "openai",
            "gpt-4o-mini",
            new Config.ProvidersConfig(
                null,
                new Config.ProviderInfo("openai-key", "https://api.openai.com/v1", "http://127.0.0.1:8081", null, null, false),
                null,
                null,
                null,
                null,
                null
            )
        );

        LLMProvider provider = ProviderFactory.create(config);
        OpenAICompatibleProvider openAiProvider = assertInstanceOf(OpenAICompatibleProvider.class, provider);

        Proxy proxy = extractLangChainProxy(openAiProvider, URI.create("https://api.openai.com/v1/chat/completions"));
        assertEquals(Proxy.Type.HTTP, proxy.type());
        InetSocketAddress address = assertInstanceOf(InetSocketAddress.class, proxy.address());
        assertEquals("127.0.0.1", address.getHostString());
        assertEquals(8081, address.getPort());
    }

    @Test
    void testAnthropicProviderAppliesConfiguredProxy() throws Exception {
        Config config = withProviders(
            "anthropic",
            "claude-3-5-sonnet-20241022",
            new Config.ProvidersConfig(
                new Config.ProviderInfo(
                    "anthropic-key",
                    "https://api.anthropic.com/v1",
                    "http://127.0.0.1:9091",
                    null,
                    null,
                    false
                ),
                null,
                null,
                null,
                null,
                null,
                null
            )
        );

        LLMProvider provider = ProviderFactory.create(config);
        AnthropicProvider anthropicProvider = assertInstanceOf(AnthropicProvider.class, provider);

        Proxy proxy = extractLangChainProxy(anthropicProvider, URI.create("https://api.anthropic.com/v1/messages"));
        assertEquals(Proxy.Type.HTTP, proxy.type());
        InetSocketAddress address = assertInstanceOf(InetSocketAddress.class, proxy.address());
        assertEquals("127.0.0.1", address.getHostString());
        assertEquals(9091, address.getPort());
    }

    @Test
    void testAuthMethodOnlyAnthropicConfigRequiresStoredToken() {
        Path dir;
        try {
            dir = Files.createTempDirectory("jclaw-provider-factory-anthropic-authmethod");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        Path storePath = dir.resolve("auth.json");
        String previous = System.getProperty("jclaw.auth.store");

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

        try {
            System.setProperty("jclaw.auth.store", storePath.toString());
            AuthStore.deleteAll();
            IllegalArgumentException error =
                assertThrows(IllegalArgumentException.class, () -> ProviderFactory.create(config));
            assertTrue(error.getMessage().contains("auth_method"));
        } finally {
            if (previous == null) {
                System.clearProperty("jclaw.auth.store");
            } else {
                System.setProperty("jclaw.auth.store", previous);
            }
            AuthStore.deleteAll();
            try {
                if (Files.exists(storePath)) {
                    Files.delete(storePath);
                }
                Files.delete(dir);
            } catch (Exception ignored) {
            }
        }
    }

    @Test
    void testAuthMethodOnlyOpenAIConfigRequiresStoredToken() throws Exception {
        Path dir = Files.createTempDirectory("jclaw-provider-factory-openai-authmethod");
        Path storePath = dir.resolve("auth.json");
        String previous = System.getProperty("jclaw.auth.store");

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

        try {
            System.setProperty("jclaw.auth.store", storePath.toString());
            IllegalArgumentException error =
                assertThrows(IllegalArgumentException.class, () -> ProviderFactory.create(config));
            assertTrue(error.getMessage().contains("auth_method"));
        } finally {
            if (previous == null) {
                System.clearProperty("jclaw.auth.store");
            } else {
                System.setProperty("jclaw.auth.store", previous);
            }

            if (Files.exists(storePath)) {
                Files.delete(storePath);
            }
            Files.deleteIfExists(dir);
        }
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
    void testExplicitNvidiaProviderUsesNvidiaConfig() throws Exception {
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
                null,
                providerInfo("nvidia-key", "https://integrate.api.nvidia.com/v1"),
                null
            )
        );

        LLMProvider provider = ProviderFactory.create(config);
        OpenAICompatibleProvider openAi = assertInstanceOf(OpenAICompatibleProvider.class, provider);
        assertEquals("nvidia", readField(openAi, "provider"));
    }

    @Test
    void testExplicitNvidiaProviderDoesNotFallbackToVllmConfig() {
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
                providerInfo("vllm-key", "https://api.openai.com/v1"),
                null,
                null
            )
        );

        IllegalArgumentException error =
            assertThrows(IllegalArgumentException.class, () -> ProviderFactory.create(config));
        assertTrue(error.getMessage().contains("providers.nvidia"));
    }

    @Test
    void testNvidiaModelHintUsesNvidiaConfig() throws Exception {
        Config config = withProviders(
            "",
            "nvidia/llama-3.1-405b",
            new Config.ProvidersConfig(
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                providerInfo("nvidia-key", "https://integrate.api.nvidia.com/v1"),
                null
            )
        );

        LLMProvider provider = ProviderFactory.create(config);
        OpenAICompatibleProvider openAi = assertInstanceOf(OpenAICompatibleProvider.class, provider);
        assertEquals("nvidia", readField(openAi, "provider"));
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
    void testModelHintDoesNotInferOpenAIFromNonCanonicalPrefixes() throws Exception {
        Method resolveByModelHint = ProviderFactory.class.getDeclaredMethod(
            "resolveByModelHint",
            Config.ProvidersConfig.class,
            String.class
        );
        resolveByModelHint.setAccessible(true);

        Config.ProvidersConfig providers = new Config.ProvidersConfig(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null
        );

        assertNull(resolveByModelHint.invoke(null, providers, "deepseek/gpt-4o-mini"));
        assertNull(resolveByModelHint.invoke(null, providers, "moonshot-gpt-4o-mini"));
        assertNull(resolveByModelHint.invoke(null, providers, "gpt"));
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
    void testExplicitGptAliasIsRejectedByProviderResolver() {
        Config config = withProviders(
            "gpt",
            "gpt-4o-mini",
            new Config.ProvidersConfig(
                null,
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

        IllegalArgumentException error =
            assertThrows(IllegalArgumentException.class, () -> ProviderFactory.create(config));
        assertTrue(error.getMessage().contains("Unsupported provider"));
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
    void testOpenAiCodexBackendAppliesConfiguredProxy() throws Exception {
        Path dir = Files.createTempDirectory("jclaw-provider-factory-proxy-test");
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
                    new Config.ProviderInfo(null, null, "http://127.0.0.1:8899", "oauth", null, false),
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
            CodexBackend backend = assertInstanceOf(CodexBackend.class, extractUnifiedBackend(unified));

            Proxy proxy = extractCodexBackendProxy(backend);
            assertNotNull(proxy);
            assertEquals(Proxy.Type.HTTP, proxy.type());
            InetSocketAddress address = assertInstanceOf(InetSocketAddress.class, proxy.address());
            assertEquals("127.0.0.1", address.getHostString());
            assertEquals(8899, address.getPort());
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
    void testOpenAiAuthMethodDoesNotFallbackToApiKeyWhenStoreCredentialMissing() {
        Config config = withProviders(
            "openai",
            "gpt-4o",
            new Config.ProvidersConfig(
                null,
                providerInfo("openai-api-key", null, "oauth"),
                null,
                null,
                null,
                null,
                null,
                null
            )
        );

        Path dir;
        try {
            dir = Files.createTempDirectory("jclaw-provider-factory-missing-store");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        Path storePath = dir.resolve("auth.json");
        String previous = System.getProperty("jclaw.auth.store");
        try {
            System.setProperty("jclaw.auth.store", storePath.toString());
            AuthStore.deleteAll();

            IllegalArgumentException error =
                assertThrows(IllegalArgumentException.class, () -> ProviderFactory.create(config));
            assertTrue(error.getMessage().contains("Run `jclaw auth login --provider openai`"));
        } finally {
            if (previous == null) {
                System.clearProperty("jclaw.auth.store");
            } else {
                System.setProperty("jclaw.auth.store", previous);
            }
            try {
                if (Files.exists(storePath)) {
                    Files.delete(storePath);
                }
                Files.delete(dir);
            } catch (Exception ignored) {
            }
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

    @Test
    void testOpenAiCodexTokenSourceRefreshesAndPersistsCredential() throws Exception {
        Path dir = Files.createTempDirectory("jclaw-provider-factory-refresh-test");
        Path storePath = dir.resolve("auth.json");
        String previousStore = System.getProperty("jclaw.auth.store");
        String previousIssuer = System.getProperty("jclaw.openai.oauth.issuer");
        String previousClientId = System.getProperty("jclaw.openai.oauth.client_id");

        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/oauth/token", exchange -> {
            byte[] bytes = """
                {
                  "access_token": "refreshed-access-token",
                  "refresh_token": "refreshed-refresh-token",
                  "expires_in": 3600
                }
                """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        server.start();

        try {
            System.setProperty("jclaw.auth.store", storePath.toString());
            System.setProperty("jclaw.openai.oauth.issuer", "http://localhost:" + server.getAddress().getPort());
            System.setProperty("jclaw.openai.oauth.client_id", "test-client");

            AuthStore.saveCredential(
                "openai",
                new AuthStore.AuthCredential(
                    "stale-access-token",
                    "oauth",
                    "account-1",
                    "refresh-token-1",
                    Instant.now().plusSeconds(30)
                )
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
            CodexBackend backend = assertInstanceOf(CodexBackend.class, extractUnifiedBackend(unified));

            Field sourceField = CodexBackend.class.getDeclaredField("authTokenSource");
            sourceField.setAccessible(true);
            CodexBackend.AuthTokenSource tokenSource = (CodexBackend.AuthTokenSource) sourceField.get(backend);
            CodexBackend.AuthToken resolved = tokenSource.resolve();

            assertEquals("refreshed-access-token", resolved.accessToken());

            AuthStore.AuthCredential persisted = AuthStore.loadCredential("openai");
            assertNotNull(persisted);
            assertEquals("refreshed-access-token", persisted.accessToken());
            assertEquals("refreshed-refresh-token", persisted.refreshToken());
        } finally {
            server.stop(0);

            if (previousStore == null) {
                System.clearProperty("jclaw.auth.store");
            } else {
                System.setProperty("jclaw.auth.store", previousStore);
            }

            if (previousIssuer == null) {
                System.clearProperty("jclaw.openai.oauth.issuer");
            } else {
                System.setProperty("jclaw.openai.oauth.issuer", previousIssuer);
            }

            if (previousClientId == null) {
                System.clearProperty("jclaw.openai.oauth.client_id");
            } else {
                System.setProperty("jclaw.openai.oauth.client_id", previousClientId);
            }

            if (Files.exists(storePath)) {
                Files.delete(storePath);
            }
            Files.delete(dir);
        }
    }

    private static Config withProviders(String provider, String model, Config.ProvidersConfig providers) {
        Config defaultConfig = ConfigLoader.createDefault();
        return defaultConfig
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    defaultConfig.agents().defaults().workspace(),
                    defaultConfig.agents().defaults().restrictToWorkspace(),
                    provider,
                    model,
                    defaultConfig.agents().defaults().maxTokens(),
                    defaultConfig.agents().defaults().temperature(),
                    defaultConfig.agents().defaults().maxToolIterations()
                )
            ))
            .withProviders(providers);
    }

    @Test
    void testResolveApiBaseDefaultsToNvidiaEndpointWhenUnspecified() throws Exception {
        Method resolveApiBase = ProviderFactory.class.getDeclaredMethod("resolveApiBase", String.class, Config.ProviderInfo.class);
        resolveApiBase.setAccessible(true);

        Config.ProviderInfo nvidiaInfo = providerInfo("nvidia-api-key", null);
        String resolved = (String) resolveApiBase.invoke(null, "nvidia", nvidiaInfo);
        assertEquals("https://integrate.api.nvidia.com/v1", resolved);
    }

    @Test
    void testModelHintContainingNvidiaUsesNvidiaProvider() throws Exception {
        Method resolveByModelHint = ProviderFactory.class.getDeclaredMethod(
            "resolveByModelHint",
            Config.ProvidersConfig.class,
            String.class
        );
        resolveByModelHint.setAccessible(true);

        Config.ProvidersConfig providers = new Config.ProvidersConfig(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            providerInfo("nvidia-key", "https://integrate.api.nvidia.com/v1"),
            null
        );

        Object resolved = resolveByModelHint.invoke(null, providers, "meta-nvidia-llama-70b");
        assertNotNull(resolved);
        Method provider = resolved.getClass().getMethod("provider");
        assertEquals("nvidia", provider.invoke(resolved));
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

    private static Proxy extractLangChainProxy(Object provider, URI uri) throws Exception {
        Object model = readField(provider, "model");
        Object client = readField(model, "client");
        Object httpClient = readField(client, "httpClient");
        Object delegate = readField(httpClient, "delegate");
        HttpClient jdkClient = assertInstanceOf(HttpClient.class, delegate);
        ProxySelector selector = jdkClient.proxy().orElse(null);
        assertNotNull(selector);
        List<Proxy> selected = selector.select(uri);
        assertFalse(selected.isEmpty());
        return selected.getFirst();
    }

    private static Proxy extractCodexBackendProxy(CodexBackend backend) throws Exception {
        Object httpJsonClient = readField(backend, "httpJsonClient");
        Object okHttpClient = readField(httpJsonClient, "client");
        Method proxyMethod = okHttpClient.getClass().getMethod("proxy");
        return (Proxy) proxyMethod.invoke(okHttpClient);
    }

    private static Object readField(Object target, String fieldName) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        return field.get(target);
    }
}
