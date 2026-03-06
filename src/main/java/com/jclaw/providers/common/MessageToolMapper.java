package com.jclaw.providers.common;

import com.fasterxml.jackson.core.type.TypeReference;
import com.jclaw.providers.LLMProvider;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import com.jclaw.util.JsonMappers;
import com.jclaw.util.TextUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class MessageToolMapper {
    private MessageToolMapper() {}

    public static List<ProviderRequest.RequestMessage> toRequestMessages(List<Message> messages) {
        if (messages == null || messages.isEmpty()) {
            return List.of();
        }

        List<ProviderRequest.RequestMessage> mapped = new ArrayList<>();
        for (Message message : messages) {
            if (message == null) {
                continue;
            }

            mapped.add(new ProviderRequest.RequestMessage(
                message.role(),
                message.content(),
                extractToolCalls(message.toolCalls()),
                message.toolCallId()
            ));
        }
        return mapped;
    }

    public static List<ProviderRequest.RequestTool> toRequestTools(List<Tool> tools) {
        if (tools == null || tools.isEmpty()) {
            return List.of();
        }

        List<ProviderRequest.RequestTool> mapped = new ArrayList<>();
        for (Tool tool : tools) {
            if (tool == null) {
                continue;
            }

            mapped.add(new ProviderRequest.RequestTool(
                tool.name(),
                tool.description(),
                tool.parameters()
            ));
        }
        return mapped;
    }

    public static List<LLMProvider.ToolCall> toProviderToolCalls(List<ToolCall> toolCalls) {
        if (toolCalls == null || toolCalls.isEmpty()) {
            return List.of();
        }

        List<LLMProvider.ToolCall> mapped = new ArrayList<>(toolCalls.size());
        for (ToolCall toolCall : toolCalls) {
            if (toolCall == null) {
                continue;
            }
            mapped.add(new LLMProvider.ToolCall(toolCall.id(), toolCall.name(), toolCall.arguments()));
        }
        return mapped;
    }

    static List<ToolCall> extractToolCalls(Object rawToolCalls) {
        if (rawToolCalls == null) {
            return List.of();
        }

        // Tool-call payloads can be returned as a list or as a single object depending on provider.
        List<ToolCall> toolCalls = new ArrayList<>();
        if (rawToolCalls instanceof List<?> callList) {
            for (Object value : callList) {
                ToolCall call = parseToolCall(value);
                if (call != null) {
                    toolCalls.add(call);
                }
            }
            return toolCalls;
        }

        ToolCall single = parseToolCall(rawToolCalls);
        if (single != null) {
            toolCalls.add(single);
        }
        return toolCalls;
    }

    private static ToolCall parseToolCall(Object raw) {
        if (raw instanceof ToolCall toolCall) {
            return toolCall;
        }
        if (raw instanceof LLMProvider.ToolCall(String id, String name, Map<String, Object> arguments)) {
            return new ToolCall(id, name, arguments);
        }
        if (!(raw instanceof Map<?, ?> mapValue)) {
            return null;
        }

        // Support both flat tool-call shape and nested function arguments from OpenAI-style responses.
        String id = TextUtils.asString(mapValue.get("id"));
        String name = TextUtils.asString(mapValue.get("name"));
        Object arguments = mapValue.get("arguments");
        if (arguments == null && mapValue.get("function") instanceof Map<?, ?> functionMap) {
            if (name == null || name.isBlank()) {
                name = TextUtils.asString(functionMap.get("name"));
            }
            arguments = functionMap.get("arguments");
        }

        return new ToolCall(id, name, toArgumentsMap(arguments));
    }

    private static Map<String, Object> toArgumentsMap(Object arguments) {
        switch (arguments) {
            case null -> {
                return Map.of();
            }
            case Map<?, ?> rawMap -> {
                Map<String, Object> output = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                    String key = TextUtils.asString(entry.getKey());
                    if (key != null && !key.isBlank()) {
                        output.put(key, entry.getValue());
                    }
                }
                return output;
            }
            case String rawJson -> {
                try {
                    return JsonMappers.json().readValue(rawJson, new TypeReference<>() {
                    });
                } catch (Exception ignored) {
                    return Map.of("_raw", rawJson);
                }
            }
            default -> {
            }
        }
        return Map.of("value", arguments);
    }

}
