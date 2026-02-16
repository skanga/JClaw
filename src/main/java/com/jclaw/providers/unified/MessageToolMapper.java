package com.jclaw.providers.unified;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.providers.LLMProvider;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class MessageToolMapper {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private MessageToolMapper() {}

    public static List<UnifiedProviderRequest.RequestMessage> toRequestMessages(List<Message> messages) {
        if (messages == null || messages.isEmpty()) {
            return List.of();
        }

        List<UnifiedProviderRequest.RequestMessage> mapped = new ArrayList<>();
        for (Message message : messages) {
            if (message == null) {
                continue;
            }

            mapped.add(new UnifiedProviderRequest.RequestMessage(
                message.role(),
                message.content(),
                extractToolCalls(message.toolCalls()),
                message.toolCallId()
            ));
        }
        return mapped;
    }

    public static List<UnifiedProviderRequest.RequestTool> toRequestTools(List<Tool> tools) {
        if (tools == null || tools.isEmpty()) {
            return List.of();
        }

        List<UnifiedProviderRequest.RequestTool> mapped = new ArrayList<>();
        for (Tool tool : tools) {
            if (tool == null) {
                continue;
            }

            mapped.add(new UnifiedProviderRequest.RequestTool(
                tool.name(),
                tool.description(),
                tool.parameters()
            ));
        }
        return mapped;
    }

    public static List<LLMProvider.ToolCall> toProviderToolCalls(List<UnifiedToolCall> toolCalls) {
        if (toolCalls == null || toolCalls.isEmpty()) {
            return List.of();
        }

        List<LLMProvider.ToolCall> mapped = new ArrayList<>(toolCalls.size());
        for (UnifiedToolCall toolCall : toolCalls) {
            if (toolCall == null) {
                continue;
            }
            mapped.add(new LLMProvider.ToolCall(toolCall.id(), toolCall.name(), toolCall.arguments()));
        }
        return mapped;
    }

    static List<UnifiedToolCall> extractToolCalls(Object rawToolCalls) {
        if (rawToolCalls == null) {
            return List.of();
        }

        List<UnifiedToolCall> toolCalls = new ArrayList<>();
        if (rawToolCalls instanceof List<?> callList) {
            for (Object value : callList) {
                UnifiedToolCall call = parseToolCall(value);
                if (call != null) {
                    toolCalls.add(call);
                }
            }
            return toolCalls;
        }

        UnifiedToolCall single = parseToolCall(rawToolCalls);
        if (single != null) {
            toolCalls.add(single);
        }
        return toolCalls;
    }

    private static UnifiedToolCall parseToolCall(Object raw) {
        if (raw instanceof UnifiedToolCall toolCall) {
            return toolCall;
        }
        if (raw instanceof LLMProvider.ToolCall toolCall) {
            return new UnifiedToolCall(toolCall.id(), toolCall.name(), toolCall.arguments());
        }
        if (!(raw instanceof Map<?, ?> mapValue)) {
            return null;
        }

        String id = asString(mapValue.get("id"));
        String name = asString(mapValue.get("name"));
        Object arguments = mapValue.get("arguments");
        if (arguments == null && mapValue.get("function") instanceof Map<?, ?> functionMap) {
            if (name == null || name.isBlank()) {
                name = asString(functionMap.get("name"));
            }
            arguments = functionMap.get("arguments");
        }

        return new UnifiedToolCall(id, name, toArgumentsMap(arguments));
    }

    private static Map<String, Object> toArgumentsMap(Object arguments) {
        if (arguments == null) {
            return Map.of();
        }
        if (arguments instanceof Map<?, ?> rawMap) {
            Map<String, Object> output = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                String key = asString(entry.getKey());
                if (key != null && !key.isBlank()) {
                    output.put(key, entry.getValue());
                }
            }
            return output;
        }
        if (arguments instanceof String rawJson) {
            try {
                return MAPPER.readValue(rawJson, new TypeReference<Map<String, Object>>() {});
            } catch (Exception ignored) {
                return Map.of("_raw", rawJson);
            }
        }
        return Map.of("value", arguments);
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString();
    }
}
