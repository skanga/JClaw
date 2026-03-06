// src/main/java/com/jclaw/providers/ProviderFactory.java
package com.jclaw.providers;

import com.jclaw.auth.AuthStore;
import com.jclaw.auth.OpenAIOAuthService;
import com.jclaw.config.Config;
import com.jclaw.providers.backends.ClaudeCodeBackendGenerator;
import com.jclaw.providers.backends.CodexBackendGenerator;
import com.jclaw.providers.backends.GitHubCopilotBackendGenerator;
import com.jclaw.providers.backends.http.HttpJsonClient;
import com.jclaw.providers.common.BackendProvider;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import static com.jclaw.util.TextUtils.hasText;

public class ProviderFactory {
    private static final String ANTHROPIC_DEFAULT_MODEL = "claude-3-5-sonnet-20241022";
    private static final String OPENAI_DEFAULT_MODEL = "gpt-4o-mini";
    private static final String OPENROUTER_DEFAULT_MODEL = "openai/gpt-4o-mini";
    private static final String GROQ_DEFAULT_MODEL = "llama-3.1-8b-instant";
    private static final String ZHIPU_DEFAULT_MODEL = "glm-4.7";
    private static final String GEMINI_DEFAULT_MODEL = "gemini-2.0-flash";
    private static final String VLLM_DEFAULT_MODEL = "llama-3.1-70b";
    private static final String NVIDIA_DEFAULT_MODEL = "llama-3.1-70b";
    private static final String CLAUDE_CODE_DEFAULT_MODEL = "claude-code";
    private static final String GITHUB_COPILOT_DEFAULT_MODEL = "gpt-4.1";
    private static final String[] OPENAI_MODEL_PREFIXES = {
        "gpt-",
        "gpt4", // keep compatibility for older shorthands
        "o1-",
        "o3-",
        "o4-",
        "text-",
        "whisper-",
        "tts-",
        "chatgpt-",
        "dall-e",
        "embedding-"
    };

    private static final String ANTHROPIC_DEFAULT_BASE = "https://api.anthropic.com/v1";
    private static final String OPENAI_DEFAULT_BASE = "https://api.openai.com/v1";
    private static final String OPENROUTER_DEFAULT_BASE = "https://openrouter.ai/api/v1";
    private static final String GROQ_DEFAULT_BASE = "https://api.groq.com/openai/v1";
    private static final String ZHIPU_DEFAULT_BASE = "https://open.bigmodel.cn/api/paas/v4";
    private static final String GEMINI_DEFAULT_BASE = "https://generativelanguage.googleapis.com/v1beta";
    private static final String NVIDIA_DEFAULT_BASE = "https://integrate.api.nvidia.com/v1";
    private static final String CODEX_DEFAULT_BASE = "https://chatgpt.com/backend-api/codex";
    private static final String GITHUB_COPILOT_DEFAULT_BASE = "localhost:4321";
    private static final String GITHUB_COPILOT_DEFAULT_CONNECT_MODE = "grpc";
    private static final Object OPENAI_TOKEN_SOURCE_LOCK = new Object();

    public static void shutdownExecutors() {
        BackendProvider.shutdownExecutor();
        LangChainProviderSupport.shutdownExecutor();
        HttpJsonClient.shutdownExecutor();
    }

    public static LLMProvider create(Config config) {
        String provider = normalize(config.agents().defaults().provider());
        String model = normalize(config.agents().defaults().model());
        int maxTokens = config.agents().defaults().maxTokens();
        double temperature = config.agents().defaults().temperature();

        // Alias checks happen first because these backends require custom generators and
        // bypass the normal OpenAI-compatible provider path.
        if (isClaudeCodeAlias(provider)) {
            String selectedModel = hasText(model) ? model : CLAUDE_CODE_DEFAULT_MODEL;
            boolean allowDangerousPermissions = providersAllowsDangerousPermissions(config.providers());
            return new BackendProvider(
                new ClaudeCodeBackendGenerator(config.workspacePath(), allowDangerousPermissions),
                selectedModel,
                backendOptions(maxTokens, temperature)
            );
        }

        if (isGitHubCopilotAlias(provider)) {
            Config.ProviderInfo copilot = config.providers() == null ? null : config.providers().githubCopilot();
            String selectedModel = hasText(model) ? model : GITHUB_COPILOT_DEFAULT_MODEL;
            String apiBase = hasText(providerApiBase(copilot)) ? providerApiBase(copilot) : GITHUB_COPILOT_DEFAULT_BASE;
            String connectMode = hasText(providerConnectMode(copilot))
                ? providerConnectMode(copilot)
                : GITHUB_COPILOT_DEFAULT_CONNECT_MODE;

            return new BackendProvider(
                new GitHubCopilotBackendGenerator(apiBase, connectMode, selectedModel),
                selectedModel,
                backendOptions(maxTokens, temperature)
            );
        }

        ResolvedProvider resolved = resolve(config, provider, model);

        if ("anthropic".equals(resolved.provider()) && shouldUseAuthMethod(config.providers() == null ? null : config.providers().anthropic())) {
            Config.ProviderInfo anthropicInfo = config.providers() == null ? null : config.providers().anthropic();
            AuthStore.AuthCredential credential = AuthStore.loadCredential("anthropic");
            if (credential == null || !hasText(credential.accessToken())) {
                throw new IllegalArgumentException(
                    "Provider 'anthropic' is configured for auth_method='"
                        + providerAuthMethod(anthropicInfo)
                        + "' but no stored token was found. Run `jclaw auth login --provider anthropic`."
                );
            }

            AnthropicProvider.TokenSource tokenSource = createAnthropicTokenSource();
            return new AnthropicProvider(
                tokenSource,
                resolved.model(),
                maxTokens,
                temperature,
                resolved.proxy()
            );
        }

        if ("openai".equals(resolved.provider()) && shouldUseCodex(config.providers() == null ? null : config.providers().openai())) {
            Config.ProviderInfo openaiInfo = config.providers() == null ? null : config.providers().openai();
            AuthStore.AuthCredential credential = AuthStore.loadCredential("openai");
            if (credential == null || !hasText(credential.accessToken())) {
                throw new IllegalArgumentException(
                    "Provider 'openai' is configured for auth_method='"
                        + providerAuthMethod(openaiInfo)
                        + "' but no stored token was found. Run `jclaw auth login --provider openai`."
                );
            }

            String token = credential.accessToken();
            String accountId = credential.accountId();
            String apiBase = hasText(providerApiBase(openaiInfo)) ? providerApiBase(openaiInfo) : CODEX_DEFAULT_BASE;
            CodexBackendGenerator.AuthTokenSource tokenSource = createOpenAiCodexTokenSource(openaiInfo);
            return new BackendProvider(
                new CodexBackendGenerator(apiBase, token, accountId, tokenSource, new HttpJsonClient(providerProxy(openaiInfo))),
                resolved.model(),
                backendOptions(maxTokens, temperature)
            );
        }

        return switch (resolved.provider()) {
            case "anthropic" -> new AnthropicProvider(
                resolved.apiKey(),
                resolved.model(),
                maxTokens,
                temperature,
                resolved.proxy()
            );
            case "openai", "openrouter", "groq", "zhipu", "gemini", "vllm", "nvidia" -> new OpenAICompatibleProvider(
                resolved.provider(),
                resolved.apiKey(),
                resolved.apiBase(),
                resolved.model(),
                maxTokens,
                temperature,
                resolved.proxy()
            );
            default -> throw new IllegalArgumentException("Unknown provider: " + resolved.provider());
        };
    }

    private static ResolvedProvider resolve(Config config, String configuredProvider, String requestedModel) {
        Config.ProvidersConfig providers = config.providers();
        if (hasText(configuredProvider)) {
            String explicitProvider = canonicalProvider(configuredProvider);
            if (explicitProvider == null) {
                throw new IllegalArgumentException(
                    "Unsupported provider: " + configuredProvider
                        + ". Supported: anthropic, openai, openrouter, groq, zhipu, gemini, vllm, nvidia, claude-cli, github_copilot"
                );
            }

            ResolvedProvider explicit = resolveByProvider(providers, explicitProvider, requestedModel);
            if (explicit != null) {
                return explicit;
            }

            throw new IllegalArgumentException(describeExplicitProviderError(providers, explicitProvider));
        }

        // Model-first resolution only applies when no explicit provider is set.
        // This supports shorthand usage like "gpt-4o" or "claude-opus".
        ResolvedProvider byModel = resolveByModelHint(providers, requestedModel);
        if (byModel != null) {
            return byModel;
        }

        ResolvedProvider fallbackVllm = resolveByProvider(providers, "vllm", requestedModel);
        if (fallbackVllm != null) {
            return fallbackVllm;
        }

        ResolvedProvider openrouterDefault = resolveByProvider(providers, "openrouter", requestedModel);
        if (openrouterDefault != null) {
            return openrouterDefault;
        }

        throw new IllegalArgumentException(
            "No API key configured for provider/model: provider=%s model=%s"
                .formatted(
                    configuredProvider.isBlank() ? "<auto>" : configuredProvider,
                    requestedModel.isBlank() ? "<default>" : requestedModel
                )
        );
    }

    private static ResolvedProvider resolveByModelHint(
        Config.ProvidersConfig providers,
        String model
    ) {
        String lowerModel = model.toLowerCase(Locale.ROOT);

        if (
            lowerModel.startsWith("openrouter/")
                || lowerModel.startsWith("anthropic/")
                || lowerModel.startsWith("openai/")
                || lowerModel.startsWith("meta-llama/")
                || lowerModel.startsWith("google/")
        ) {
            return resolveByProvider(providers, "openrouter", model);
        }

        if (lowerModel.contains("claude") || lowerModel.startsWith("anthropic/")) {
            return resolveByProvider(providers, "anthropic", model);
        }

        if (isOpenAiModelHint(lowerModel)) {
            return resolveByProvider(providers, "openai", model);
        }

        if (lowerModel.contains("gemini") || lowerModel.startsWith("google/")) {
            return resolveByProvider(providers, "gemini", model);
        }

        if (lowerModel.contains("glm") || lowerModel.contains("zhipu") || lowerModel.contains("zai")) {
            return resolveByProvider(providers, "zhipu", model);
        }

        if (lowerModel.contains("groq") || lowerModel.startsWith("groq/")) {
            return resolveByProvider(providers, "groq", model);
        }

        if (lowerModel.contains("nvidia") || lowerModel.startsWith("nvidia/")) {
            return resolveByProvider(providers, "nvidia", model);
        }

        return null;
    }

    private static ResolvedProvider resolveByProvider(
        Config.ProvidersConfig providers,
        String provider,
        String requestedModel
    ) {
        Config.ProviderInfo providerInfo = providerInfo(providers, provider);
        if (providerInfo == null) {
            return null;
        }

        if (!isProviderConfigured(provider, providerInfo)) {
            return null;
        }

        String credential = providerCredential(provider, providerInfo);
        // Most providers require an API key; vllm is exception-driven and only
        // needs a base URL, so its validation is intentionally looser.
        if (!"vllm".equals(provider) && !hasText(credential)) {
            return null;
        }

        String apiBase = resolveApiBase(provider, providerInfo);
        if (!hasText(apiBase)) {
            return null;
        }

        return new ResolvedProvider(
            provider,
            resolveModel(provider, requestedModel),
            credential,
            apiBase,
            providerProxy(providerInfo)
        );
    }

    private static Config.ProviderInfo providerInfo(
        Config.ProvidersConfig providers,
        String provider
    ) {
        if (providers == null) {
            return null;
        }

        return switch (provider) {
            case "anthropic" -> providers.anthropic();
            case "openai" -> providers.openai();
            case "openrouter" -> providers.openrouter();
            case "groq" -> providers.groq();
            case "zhipu" -> providers.zhipu();
            case "gemini" -> providers.gemini();
            case "vllm" -> providers.vllm();
            case "nvidia" -> providers.nvidia();
            case "github_copilot" -> providers.githubCopilot();
            default -> null;
        };
    }

    private static boolean isProviderConfigured(String provider, Config.ProviderInfo info) {
        if ("vllm".equals(provider)) {
            return hasText(info.apiBase());
        }

        if ("anthropic".equals(provider) || "openai".equals(provider)) {
            return hasText(providerApiKey(info)) || hasText(providerAuthMethod(info));
        }

        if ("github_copilot".equals(provider)) {
            return true;
        }

        return hasText(providerApiKey(info));
    }

    private static String providerApiKey(Config.ProviderInfo provider) {
        return provider == null ? null : provider.apiKey();
    }

    private static String providerApiBase(Config.ProviderInfo provider) {
        return provider == null ? null : provider.apiBase();
    }

    private static String providerProxy(Config.ProviderInfo provider) {
        return provider == null ? null : provider.proxy();
    }

    private static String providerAuthMethod(Config.ProviderInfo provider) {
        return provider == null ? null : provider.authMethod();
    }

    private static String providerConnectMode(Config.ProviderInfo provider) {
        return provider == null ? null : provider.connectMode();
    }

    private static String providerCredential(String provider, Config.ProviderInfo providerInfo) {
        String apiKey = providerApiKey(providerInfo);
        if (hasText(apiKey)) {
            return apiKey;
        }

        if (!("anthropic".equals(provider) || "openai".equals(provider))) {
            return null;
        }

        if (!hasText(providerAuthMethod(providerInfo))) {
            return null;
        }

        String storedToken = AuthStore.loadAccessToken(provider);
        if (hasText(storedToken)) {
            return storedToken;
        }

        return null;
    }

    private static String resolveApiBase(String provider, Config.ProviderInfo info) {
        String configured = info.apiBase();

        return switch (provider) {
            case "anthropic" -> hasText(configured) ? configured : ANTHROPIC_DEFAULT_BASE;
            case "openai" -> hasText(configured) ? configured : OPENAI_DEFAULT_BASE;
            case "openrouter" -> hasText(configured) ? configured : OPENROUTER_DEFAULT_BASE;
            case "groq" -> hasText(configured) ? configured : GROQ_DEFAULT_BASE;
            case "zhipu" -> hasText(configured) ? configured : ZHIPU_DEFAULT_BASE;
            case "gemini" -> hasText(configured) ? configured : GEMINI_DEFAULT_BASE;
            case "vllm" -> configured;
            case "nvidia" -> hasText(configured) ? configured : NVIDIA_DEFAULT_BASE;
            case "github_copilot" -> hasText(configured) ? configured : GITHUB_COPILOT_DEFAULT_BASE;
            default -> null;
        };
    }

    private static String resolveModel(String provider, String requestedModel) {
        if (hasText(requestedModel)) {
            int separator = requestedModel.indexOf('/');
            if (separator > 0) {
                String prefix = requestedModel.substring(0, separator);
                if ("nvidia".equals(prefix)) {
                    return requestedModel.substring(separator + 1);
                }
            }
            return requestedModel;
        }

        return switch (provider) {
            case "anthropic" -> ANTHROPIC_DEFAULT_MODEL;
            case "openai" -> OPENAI_DEFAULT_MODEL;
            case "openrouter" -> OPENROUTER_DEFAULT_MODEL;
            case "groq" -> GROQ_DEFAULT_MODEL;
            case "zhipu" -> ZHIPU_DEFAULT_MODEL;
            case "gemini" -> GEMINI_DEFAULT_MODEL;
            case "vllm" -> VLLM_DEFAULT_MODEL;
            case "nvidia" -> NVIDIA_DEFAULT_MODEL;
            case "claude-cli" -> CLAUDE_CODE_DEFAULT_MODEL;
            case "github_copilot" -> GITHUB_COPILOT_DEFAULT_MODEL;
            default -> OPENAI_DEFAULT_MODEL;
        };
    }

    private static boolean shouldUseAuthMethod(Config.ProviderInfo info) {
        String authMethod = normalize(providerAuthMethod(info));
        return "oauth".equals(authMethod) || "token".equals(authMethod);
    }

    private static boolean shouldUseCodex(Config.ProviderInfo openaiInfo) {
        return shouldUseAuthMethod(openaiInfo);
    }

    private static AnthropicProvider.TokenSource createAnthropicTokenSource() {
        return () -> {
            AuthStore.AuthCredential credential = AuthStore.loadCredential("anthropic");
            if (credential == null || !hasText(credential.accessToken())) {
                throw new IllegalArgumentException(
                    "No Anthropic token found. Run `jclaw auth login --provider anthropic`."
                );
            }
            return credential.accessToken();
        };
    }

    private static CodexBackendGenerator.AuthTokenSource createOpenAiCodexTokenSource(
        Config.ProviderInfo openaiInfo
    ) {
        return () -> {
            synchronized (OPENAI_TOKEN_SOURCE_LOCK) {
                AuthStore.AuthCredential credential = AuthStore.loadCredential("openai");
                if (credential == null) {
                    throw new IllegalArgumentException(
                        "No OpenAI token found. Run `jclaw auth login --provider openai`."
                    );
                }

                if ("oauth".equals(normalize(credential.authMethod()))
                    && credential.needsRefresh()
                    && hasText(credential.refreshToken())) {
                    OpenAIOAuthService oauthService = new OpenAIOAuthService(
                        OpenAIOAuthService.openAIOAuthConfig(openaiInfo)
                    );
                    AuthStore.AuthCredential refreshed = oauthService.refreshAccessToken(credential);
                    AuthStore.saveCredential("openai", refreshed);
                    credential = refreshed;
                }

                String token = credential.accessToken();
                String accountId = credential.accountId();
                if (!hasText(token)) {
                    throw new IllegalArgumentException(
                        "No OpenAI token found. Run `jclaw auth login --provider openai`."
                    );
                }
                return new CodexBackendGenerator.AuthToken(token, accountId);
            }
        };
    }

    private static String canonicalProvider(String provider) {
        return switch (provider) {
            case "anthropic", "claude" -> "anthropic";
            case "openai" -> "openai";
            case "openrouter" -> "openrouter";
            case "groq" -> "groq";
            case "zhipu", "glm" -> "zhipu";
            case "gemini", "google" -> "gemini";
            case "vllm" -> "vllm";
            case "nvidia" -> "nvidia";
            case "claude-cli", "claude-code", "claudecode" -> "claude-cli";
            case "github_copilot", "copilot" -> "github_copilot";
            default -> null;
        };
    }

    private static boolean isClaudeCodeAlias(String provider) {
        return "claude-cli".equals(provider) || "claude-code".equals(provider) || "claudecode".equals(provider);
    }

    private static boolean isOpenAiModelHint(String model) {
        for (String prefix : OPENAI_MODEL_PREFIXES) {
            if (model.startsWith(prefix)) {
                return true;
            }
        }
        return model.startsWith("openai/");
    }

    private static boolean providersAllowsDangerousPermissions(Config.ProvidersConfig providers) {
        Config.ProviderInfo anthropic = providers == null ? null : providers.anthropic();
        return anthropic != null && anthropic.allowDangerousPermissions();
    }

    private static boolean isGitHubCopilotAlias(String provider) {
        return "github_copilot".equals(provider) || "copilot".equals(provider);
    }

    private static Map<String, Object> backendOptions(int maxTokens, double temperature) {
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("max_tokens", maxTokens);
        options.put("temperature", temperature);
        return options;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
    }

    private static String describeExplicitProviderError(Config.ProvidersConfig providers, String provider) {
        Config.ProviderInfo info = providerInfo(providers, provider);
        if (info == null) {
            return "Provider '" + provider + "' is selected but providers." + provider + " is not configured.";
        }

        if ("vllm".equals(provider)) {
            return "Provider 'vllm' requires providers.vllm.api_base to be set.";
        }

        if ("anthropic".equals(provider) || "openai".equals(provider)) {
            boolean hasApiKey = hasText(providerApiKey(info));
            boolean hasAuthMethod = hasText(providerAuthMethod(info));

            if (!hasApiKey && !hasAuthMethod) {
                return "Provider '" + provider + "' requires either providers." + provider + ".api_key "
                    + "or providers." + provider + ".auth_method.";
            }

            if (hasAuthMethod && !hasApiKey && !hasText(AuthStore.loadAccessToken(provider))) {
                return "Provider '" + provider + "' is configured for auth_method='"
                    + providerAuthMethod(info)
                    + "' but no stored token was found. Run `jclaw auth login --provider "
                    + provider + "` or set providers." + provider + ".api_key.";
            }

            return "Provider '" + provider + "' is misconfigured.";
        }

        if ("claude-cli".equals(provider)) {
            return "Provider 'claude-cli' requires the Claude CLI command to be available on PATH.";
        }

        if ("github_copilot".equals(provider)) {
            return "Provider 'github_copilot' requires providers.github_copilot.connect_mode (default grpc).";
        }

        return "Provider '" + provider + "' requires providers." + provider + ".api_key to be set.";
    }

    private record ResolvedProvider(
        String provider,
        String model,
        String apiKey,
        String apiBase,
        String proxy
    ) {}
}
