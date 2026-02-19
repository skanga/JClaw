// src/main/java/com/jclaw/providers/AnthropicProvider.java
package com.jclaw.providers;

import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import dev.langchain4j.http.client.jdk.JdkHttpClient;
import dev.langchain4j.http.client.jdk.JdkHttpClientBuilder;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.chat.ChatModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.net.http.HttpClient;
import java.util.concurrent.CancellationException;

public class AnthropicProvider implements LLMProvider {
    private static final Logger log = LoggerFactory.getLogger(AnthropicProvider.class);
    private final String modelName;
    private final int maxTokens;
    private final double temperature;
    private final String proxy;
    private final TokenSource tokenSource;
    private final Object modelLock = new Object();
    private volatile String cachedToken;
    private volatile ChatModel model;

    /**
     * Callback for dynamically resolving the API key/token on each call.
     * Allows token refresh without rebuilding the provider.
     */
    @FunctionalInterface
    public interface TokenSource {
        String resolve();
    }

    public AnthropicProvider(String apiKey, String modelName, int maxTokens, double temperature) {
        this(apiKey, modelName, maxTokens, temperature, null);
    }

    public AnthropicProvider(String apiKey, String modelName, int maxTokens, double temperature, String proxy) {
        this.modelName = modelName;
        this.maxTokens = maxTokens;
        this.temperature = temperature;
        this.proxy = proxy;
        this.tokenSource = null;
        this.model = buildModel(apiKey, modelName, maxTokens, temperature, proxy);
    }

    /**
     * Create a provider that re-reads the token from the given source on each call.
     * Used for OAuth flows where tokens may be refreshed.
     */
    public AnthropicProvider(TokenSource tokenSource, String modelName, int maxTokens, double temperature, String proxy) {
        this.modelName = modelName;
        this.maxTokens = maxTokens;
        this.temperature = temperature;
        this.proxy = proxy;
        this.tokenSource = tokenSource;
        String initialToken = tokenSource.resolve();
        this.model = buildModel(initialToken, modelName, maxTokens, temperature, proxy);
        this.cachedToken = normalizeToken(initialToken);
    }

    AnthropicProvider(ChatModel model) {
        this.modelName = null;
        this.maxTokens = 0;
        this.temperature = 0;
        this.proxy = null;
        this.tokenSource = null;
        this.model = model;
    }

    private static ChatModel buildModel(String apiKey, String modelName, int maxTokens, double temperature, String proxy) {
        AnthropicChatModel.AnthropicChatModelBuilder builder = AnthropicChatModel.builder()
            .apiKey(apiKey != null && !apiKey.isEmpty() ? apiKey : "dummy-key-for-testing")
            .modelName(modelName)
            .maxTokens(maxTokens)
            .temperature(temperature);

        ProviderProxy.ProxyConfig proxyConfig = ProviderProxy.parse(proxy);
        if (proxyConfig != null) {
            JdkHttpClientBuilder httpClientBuilder = JdkHttpClient.builder().httpClientBuilder(
                HttpClient.newBuilder().proxy(proxyConfig.toProxySelector())
            );
            builder.httpClientBuilder(httpClientBuilder);
        }

        return builder.build();
    }

    @Override
    public LLMResponse generate(List<Message> messages, List<Tool> tools) {
        return generate(messages, tools, ExecutionContext.none());
    }

    @Override
    public LLMResponse generate(List<Message> messages, List<Tool> tools, ExecutionContext context) {
        try {
            ChatModel effectiveModel = resolveModel();
            return LangChainProviderSupport.generate(effectiveModel, messages, tools, context);
        } catch (CancellationException e) {
            String detail = e.getMessage() != null && !e.getMessage().isBlank()
                ? e.getMessage()
                : "request cancelled";
            log.warn("Anthropic provider call cancelled: {}", detail);
            return new LLMResponse("Error: request cancelled: " + detail, List.of(), "error");
        } catch (Exception e) {
            String detail = e.getMessage() != null && !e.getMessage().isBlank() ? e.getMessage() : e.getClass().getSimpleName();
            log.error("Failed to generate response: {}", detail);
            log.debug("Anthropic provider failure details", e);
            return new LLMResponse("Error: " + detail, List.of(), "error");
        }
    }

    private ChatModel resolveModel() {
        if (tokenSource == null) {
            return model;
        }
        String freshToken = tokenSource.resolve();
        String normalizedToken = normalizeToken(freshToken);
        if (normalizedToken == null) {
            return model;
        }
        if (normalizedToken.equals(cachedToken)) {
            return model;
        }

        synchronized (modelLock) {
            if (normalizedToken.equals(cachedToken)) {
                return model;
            }
            ChatModel rebuilt = buildModel(freshToken, modelName, maxTokens, temperature, proxy);
            model = rebuilt;
            cachedToken = normalizedToken;
            return rebuilt;
        }
    }

    private static String normalizeToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        return token;
    }
}
