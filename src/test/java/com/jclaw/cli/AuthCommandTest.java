package com.jclaw.cli;

import com.jclaw.config.Config;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AuthCommandTest {

    @Test
    void setProviderCredentialsUpdatesOnlyRequestedProvider() {
        Config config = Config.createDefault().withProviders(new Config.ProvidersConfig(
            new Config.ProviderInfo("anthropic-key", "https://api.anthropic.com", "token"),
            new Config.ProviderInfo("openai-key", "https://api.openai.com", "token"),
            null,
            null,
            null,
            null,
            null,
            null,
            null
        ));

        Config updated = AuthCommand.setProviderCredentials(config, "openai", "new-openai-key", "oauth");

        assertEquals("new-openai-key", updated.providers().openai().apiKey());
        assertEquals("oauth", updated.providers().openai().authMethod());
        assertEquals("anthropic-key", updated.providers().anthropic().apiKey());
    }

    @Test
    void setProviderCredentialsRejectsUnknownProvider() {
        Config config = Config.createDefault();

        IllegalArgumentException error = assertThrows(
            IllegalArgumentException.class,
            () -> AuthCommand.setProviderCredentials(config, "unknown-provider", "token", "token")
        );
        assertEquals("Unsupported provider: unknown-provider", error.getMessage());
    }

    @Test
    void clearAllProviderCredentialsClearsApiKeysButPreservesMetadata() {
        Config config = Config.createDefault().withProviders(new Config.ProvidersConfig(
            new Config.ProviderInfo("anthropic-key", "https://api.anthropic.com", "token"),
            new Config.ProviderInfo("openai-key", "https://api.openai.com", "token"),
            new Config.ProviderInfo("openrouter-key", "https://api.openrouter.ai", "token"),
            new Config.ProviderInfo("groq-key", "https://api.groq.com", "token"),
            new Config.ProviderInfo("zhipu-key", "https://api.zhipu.com", "token"),
            new Config.ProviderInfo("gemini-key", "https://api.gemini.com", "token"),
            new Config.ProviderInfo("vllm-key", "https://api.vllm.com", "token"),
            new Config.ProviderInfo("nvidia-key", "https://api.nvidia.com", "token"),
            new Config.ProviderInfo("github-token", null, "token")
        ));

        Config cleared = AuthCommand.clearAllProviderCredentials(config);

        assertNull(cleared.providers().anthropic().apiKey());
        assertNull(cleared.providers().openai().apiKey());
        assertNull(cleared.providers().openrouter().apiKey());
        assertNull(cleared.providers().groq().apiKey());
        assertNull(cleared.providers().zhipu().apiKey());
        assertNull(cleared.providers().gemini().apiKey());
        assertNull(cleared.providers().vllm().apiKey());
        assertNull(cleared.providers().nvidia().apiKey());
        assertNull(cleared.providers().githubCopilot().apiKey());

        assertEquals("https://api.openrouter.ai", cleared.providers().openrouter().apiBase());
        assertEquals("https://api.nvidia.com", cleared.providers().nvidia().apiBase());
    }
}
