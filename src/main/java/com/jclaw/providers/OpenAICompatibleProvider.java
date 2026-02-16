package com.jclaw.providers;

import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CancellationException;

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
        this.provider = provider;
        this.model = OpenAiChatModel.builder()
            .apiKey(apiKey != null && !apiKey.isEmpty() ? apiKey : DUMMY_API_KEY)
            .baseUrl(hasText(apiBase) ? apiBase : FALLBACK_API_BASE)
            .modelName(modelName)
            .maxTokens(maxTokens)
            .temperature(temperature)
            .build();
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

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}

