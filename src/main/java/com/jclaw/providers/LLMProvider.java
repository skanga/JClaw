// src/main/java/com/jclaw/providers/LLMProvider.java
package com.jclaw.providers;

import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import java.util.List;
import java.util.Map;

public interface LLMProvider {
    /**
     * Generate a response from the LLM
     * @param messages Conversation history
     * @param tools Available tools
     * @return LLM response
     */
    LLMResponse generate(List<Message> messages, List<Tool> tools);

    /**
     * Context-aware provider invocation with cooperative cancellation/deadline support.
     */
    default LLMResponse generate(List<Message> messages, List<Tool> tools, ExecutionContext context) {
        if (context != null) {
            context.throwIfCancelled();
        }
        return generate(messages, tools);
    }

    record LLMResponse(
        String content,
        List<ToolCall> toolCalls,
        String stopReason,
        UsageInfo usage
    ) {
        /** Convenience constructor for responses without usage info. */
        public LLMResponse(String content, List<ToolCall> toolCalls, String stopReason) {
            this(content, toolCalls, stopReason, null);
        }
    }

    record UsageInfo(
        int promptTokens,
        int completionTokens,
        int totalTokens
    ) {}

    record ToolCall(
        String id,
        String name,
        Map<String, Object> arguments
    ) {}
}
