package com.jclaw.providers.unified;

import java.util.List;

public record UnifiedProviderResponse(
    String content,
    List<UnifiedToolCall> toolCalls,
    String stopReason
) {
    public UnifiedProviderResponse {
        content = content == null ? "" : content;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        stopReason = stopReason == null ? "end_turn" : stopReason;
    }
}
