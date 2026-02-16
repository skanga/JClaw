// src/main/java/com/jclaw/providers/AnthropicProvider.java
package com.jclaw.providers;

import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.chat.ChatModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CancellationException;

public class AnthropicProvider implements LLMProvider {
    private static final Logger log = LoggerFactory.getLogger(AnthropicProvider.class);
    private final ChatModel model;

    public AnthropicProvider(String apiKey, String modelName, int maxTokens, double temperature) {
        this.model = AnthropicChatModel.builder()
            .apiKey(apiKey != null && !apiKey.isEmpty() ? apiKey : "dummy-key-for-testing")
            .modelName(modelName)
            .maxTokens(maxTokens)
            .temperature(temperature)
            .build();
    }

    AnthropicProvider(ChatModel model) {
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
            log.warn("Anthropic provider call cancelled: {}", detail);
            return new LLMResponse("Error: request cancelled: " + detail, List.of(), "error");
        } catch (Exception e) {
            String detail = e.getMessage() != null && !e.getMessage().isBlank() ? e.getMessage() : e.getClass().getSimpleName();
            log.error("Failed to generate response: {}", detail);
            log.debug("Anthropic provider failure details", e);
            return new LLMResponse("Error: " + detail, List.of(), "error");
        }
    }
}

