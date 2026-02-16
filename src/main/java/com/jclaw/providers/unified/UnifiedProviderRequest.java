package com.jclaw.providers.unified;

import java.util.List;
import java.util.Map;

public record UnifiedProviderRequest(
    List<RequestMessage> messages,
    List<RequestTool> tools,
    String model,
    Map<String, Object> options
) {
    public UnifiedProviderRequest {
        messages = messages == null ? List.of() : List.copyOf(messages);
        tools = tools == null ? List.of() : List.copyOf(tools);
        model = model == null ? "" : model;
        options = options == null ? Map.of() : Map.copyOf(options);
    }

    public record RequestMessage(
        String role,
        String content,
        List<UnifiedToolCall> toolCalls,
        String toolCallId
    ) {
        public RequestMessage {
            role = role == null ? "user" : role;
            content = content == null ? "" : content;
            toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        }
    }

    public record RequestTool(
        String name,
        String description,
        Map<String, Object> parameters
    ) {
        public RequestTool {
            name = name == null ? "" : name;
            description = description == null ? "" : description;
            parameters = parameters == null ? Map.of() : Map.copyOf(parameters);
        }
    }
}
