package com.jclaw.providers.unified;

import java.util.Map;

public record UnifiedToolCall(
    String id,
    String name,
    Map<String, Object> arguments
) {
    public UnifiedToolCall {
        arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
    }
}
