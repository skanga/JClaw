// src/main/java/com/jclaw/providers/LLMProvider.java
package com.jclaw.providers;

import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import java.util.List;

public interface LLMProvider {
    /**
     * Generate a response from the LLM
     * @param messages Conversation history
     * @param tools Available tools
     * @return LLM response
     */
    LLMResponse generate(List<Message> messages, List<Tool> tools);

    record LLMResponse(
        String content,
        List<ToolCall> toolCalls,
        String stopReason
    ) {}

    record ToolCall(
        String id,
        String name,
        java.util.Map<String, Object> arguments
    ) {}
}
