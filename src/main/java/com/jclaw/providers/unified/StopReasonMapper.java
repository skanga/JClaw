package com.jclaw.providers.unified;

import java.util.List;
import java.util.Locale;

public final class StopReasonMapper {
    private StopReasonMapper() {}

    public static String normalize(String backendStopReason, List<UnifiedToolCall> toolCalls) {
        if (toolCalls != null && !toolCalls.isEmpty()) {
            return "tool_calls";
        }

        if (backendStopReason == null || backendStopReason.isBlank()) {
            return "end_turn";
        }

        String reason = backendStopReason.strip().toLowerCase(Locale.ROOT);

        return switch (reason) {
            case "end_turn", "stop", "stopped", "completed", "complete", "done", "success" -> "end_turn";
            case "tool_calls", "tool_call", "tool_use", "tool_execution", "function_call", "function_calls" -> "tool_calls";
            case "length", "max_tokens", "max_output_tokens", "incomplete", "token_limit" -> "max_tokens";
            case "error", "failed", "failure", "cancelled", "canceled", "timeout" -> "error";
            default -> "end_turn";
        };
    }
}
