package com.jclaw.providers.common;

import com.jclaw.providers.LLMProvider;
import java.util.List;

public record ProviderResponse(
    String content,
    List<ToolCall> toolCalls,
    String stopReason,
    LLMProvider.UsageInfo usage
) {
    /** Convenience constructor for responses without usage info. */
    public ProviderResponse(String content, List<ToolCall> toolCalls, String stopReason) {
        this(content, toolCalls, stopReason, null);
    }

    public ProviderResponse {
        content = content == null ? "" : content;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        stopReason = stopReason == null ? "end_turn" : stopReason;
    }
}
