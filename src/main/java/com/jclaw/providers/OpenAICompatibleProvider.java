package com.jclaw.providers;

import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import dev.langchain4j.http.client.jdk.JdkHttpClient;
import dev.langchain4j.http.client.jdk.JdkHttpClientBuilder;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Locale;
import java.net.http.HttpClient;
import java.util.concurrent.CancellationException;
import static com.jclaw.util.TextUtils.hasText;

public class OpenAICompatibleProvider implements LLMProvider {
    private static final Logger log = LoggerFactory.getLogger(OpenAICompatibleProvider.class);
    private final ChatModel model;
    private final String provider;
    private static final String DUMMY_API_KEY = "dummy-key-for-testing";
    private static final String FALLBACK_API_BASE = "https://api.openai.com/v1";

    public OpenAICompatibleProvider(
        String provider,
        String apiKey,
        String apiBase,
        String modelName,
        int maxTokens,
        double temperature
    ) {
        this(provider, apiKey, apiBase, modelName, maxTokens, temperature, null);
    }

    public OpenAICompatibleProvider(
        String provider,
        String apiKey,
        String apiBase,
        String modelName,
        int maxTokens,
        double temperature,
        String proxy
    ) {
        this.provider = provider;
        OpenAiChatModel.OpenAiChatModelBuilder builder = OpenAiChatModel.builder()
            .apiKey(apiKey != null && !apiKey.isEmpty() ? apiKey : DUMMY_API_KEY)
            .baseUrl(hasText(apiBase) ? apiBase : FALLBACK_API_BASE)
            .modelName(modelName)
            .temperature(resolveTemperature(modelName, temperature));

        ProviderProxy.ProxyConfig proxyConfig = ProviderProxy.parse(proxy);
        if (proxyConfig != null) {
            JdkHttpClientBuilder httpClientBuilder = JdkHttpClient.builder().httpClientBuilder(
                HttpClient.newBuilder().proxy(proxyConfig.toProxySelector())
            );
            builder.httpClientBuilder(httpClientBuilder);
        }

        if (usesMaxCompletionTokens(modelName)) {
            builder.maxCompletionTokens(maxTokens);
        } else {
            builder.maxTokens(maxTokens);
        }

        this.model = builder.build();
    }

    OpenAICompatibleProvider(String provider, ChatModel model) {
        this.provider = provider;
        this.model = model;
    }

    @Override
    public LLMResponse generate(List<Message> messages, List<Tool> tools) {
        return generate(messages, tools, ExecutionContext.none());
    }

    @Override
    public LLMResponse generate(List<Message> messages, List<Tool> tools, ExecutionContext context) {
        try {
            return LangChainProviderSupport.generate(model, messages, tools, context);
        } catch (CancellationException e) {
            String detail = e.getMessage() != null && !e.getMessage().isBlank()
                ? e.getMessage()
                : "request cancelled";
            log.warn("OpenAI-compatible provider call cancelled: {}", detail);
            return new LLMResponse("Error: request cancelled: " + detail, List.of(), "error");
        } catch (Exception e) {
            String detail = e.getMessage() != null && !e.getMessage().isBlank() ? e.getMessage() : e.getClass().getSimpleName();
            log.error("Failed to generate response using {} provider: {}", provider, detail);
            log.debug("Provider failure details for {}", provider, e);
            return new LLMResponse("Error: " + detail, List.of(), "error");
        }
    }

    private static boolean usesMaxCompletionTokens(String modelName) {
        String lowerModel = normalizeModelName(modelName);
        return lowerModel.contains("glm") || lowerModel.contains("o1");
    }

    private static double resolveTemperature(String modelName, double configuredTemperature) {
        String lowerModel = normalizeModelName(modelName);
        if (lowerModel.contains("kimi") && lowerModel.contains("k2")) {
            return 1.0;
        }
        return configuredTemperature;
    }

    private static String normalizeModelName(String modelName) {
        return modelName == null ? "" : modelName.toLowerCase(Locale.ROOT);
    }
}

