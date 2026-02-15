// src/main/java/com/jclaw/providers/AnthropicProvider.java
package com.jclaw.providers;

import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.output.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class AnthropicProvider implements LLMProvider {
    private static final Logger log = LoggerFactory.getLogger(AnthropicProvider.class);
    private final ChatLanguageModel model;

    public AnthropicProvider(String apiKey, String modelName, int maxTokens, double temperature) {
        this.model = AnthropicChatModel.builder()
            .apiKey(apiKey != null && !apiKey.isEmpty() ? apiKey : "dummy-key-for-testing")
            .modelName(modelName)
            .maxTokens(maxTokens)
            .temperature(temperature)
            .build();
    }

    @Override
    public LLMResponse generate(List<Message> messages, List<Tool> tools) {
        try {
            // Convert messages to langchain4j format
            List<ChatMessage> chatMessages = new ArrayList<>();
            for (Message msg : messages) {
                chatMessages.add(switch (msg.role()) {
                    case "user" -> new UserMessage(msg.content());
                    case "assistant" -> new AiMessage(msg.content());
                    case "system" -> new SystemMessage(msg.content());
                    default -> new UserMessage(msg.content());
                });
            }

            // Generate response (tool calling would need langchain4j's agent framework)
            Response<AiMessage> response = model.generate(chatMessages);
            String content = response.content().text();

            return new LLMResponse(content, List.of(), "end_turn");
        } catch (Exception e) {
            log.error("Failed to generate response", e);
            return new LLMResponse("Error: " + e.getMessage(), List.of(), "error");
        }
    }
}
