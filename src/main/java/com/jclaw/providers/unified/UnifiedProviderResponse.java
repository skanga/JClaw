package com.jclaw.providers.unified;

import com.jclaw.providers.LLMProvider;
import java.util.List;

public record UnifiedProviderResponse(
    String content,
    List<UnifiedToolCall> toolCalls,
    String stopReason,
    LLMProvider.UsageInfo usage
) {
    /** Convenience constructor for responses without usage info. */
    public UnifiedProviderResponse(String content, List<UnifiedToolCall> toolCalls, String stopReason) {
        this(content, toolCalls, stopReason, null);
    }

    public UnifiedProviderResponse {
        content = content == null ? "" : content;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        stopReason = stopReason == null ? "end_turn" : stopReason;
    }
}
