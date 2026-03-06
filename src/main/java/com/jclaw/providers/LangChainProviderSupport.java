package com.jclaw.providers;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.util.JsonMappers;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import com.jclaw.util.TextUtils;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ToolChoice;
import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonBooleanSchema;
import dev.langchain4j.model.chat.request.json.JsonEnumSchema;
import dev.langchain4j.model.chat.request.json.JsonIntegerSchema;
import dev.langchain4j.model.chat.request.json.JsonNumberSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonSchemaElement;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared LangChain4j conversion logic for provider implementations.
 */
final class LangChainProviderSupport {
    private static final ExecutorService PROVIDER_CALL_EXECUTOR = Executors.newCachedThreadPool();
    private static final Thread PROVIDER_CALL_EXECUTOR_SHUTDOWN_HOOK = new Thread(
        LangChainProviderSupport::shutdownExecutor,
        "jclaw-langchain-provider-executor-shutdown"
    );
    private static final long EXECUTOR_SHUTDOWN_TIMEOUT_SECONDS = 5L;

    static {
        Runtime.getRuntime().addShutdownHook(PROVIDER_CALL_EXECUTOR_SHUTDOWN_HOOK);
    }

    private LangChainProviderSupport() {
    }

    static LLMProvider.LLMResponse generate(ChatModel model, List<Message> messages, List<Tool> tools) {
        return generate(model, messages, tools, ExecutionContext.none());
    }

    static LLMProvider.LLMResponse generate(
        ChatModel model,
        List<Message> messages,
        List<Tool> tools,
        ExecutionContext context
    ) {
        ExecutionContext effectiveContext = context == null ? ExecutionContext.none() : context;
        effectiveContext.throwIfCancelled();

        List<ChatMessage> chatMessages = toChatMessages(messages);

        ChatRequest.Builder request = ChatRequest.builder().messages(chatMessages);
        List<ToolSpecification> toolSpecifications = toToolSpecifications(tools);
        if (!toolSpecifications.isEmpty()) {
            request.toolSpecifications(toolSpecifications);
            request.toolChoice(ToolChoice.AUTO);
        }

        Future<ChatResponse> callFuture = PROVIDER_CALL_EXECUTOR.submit(() -> model.chat(request.build()));
        ChatResponse response = waitForResponse(callFuture, effectiveContext);
        return toProviderResponse(response);
    }

    private static ChatResponse waitForResponse(Future<ChatResponse> callFuture, ExecutionContext context) {
        while (true) {
            context.throwIfCancelled();
            long remainingMs = context.remainingMillis();
            long waitMs = remainingMs == Long.MAX_VALUE ? 200L : Math.max(1L, Math.min(200L, remainingMs));

            try {
                return callFuture.get(waitMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
                if (context.isCancelled()) {
                    callFuture.cancel(true);
                    throw new CancellationException(context.cancellationReason());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                callFuture.cancel(true);
                throw new CancellationException("thread interrupted");
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException runtimeException) {
                    throw runtimeException;
                }
                throw new RuntimeException(cause);
            }
        }
    }

    private static LLMProvider.LLMResponse toProviderResponse(ChatResponse response) {
        AiMessage aiMessage = response != null ? response.aiMessage() : null;
        String content = aiMessage != null && aiMessage.text() != null ? aiMessage.text() : "";
        List<LLMProvider.ToolCall> toolCalls = toProviderToolCalls(aiMessage);
        String stopReason = toStopReason(response != null ? response.finishReason() : null, toolCalls);
        LLMProvider.UsageInfo usage = toUsageInfo(response != null ? response.tokenUsage() : null);
        return new LLMProvider.LLMResponse(content, toolCalls, stopReason, usage);
    }

    private static LLMProvider.UsageInfo toUsageInfo(TokenUsage tokenUsage) {
        if (tokenUsage == null) {
            return null;
        }
        int prompt = tokenUsage.inputTokenCount() != null ? tokenUsage.inputTokenCount() : 0;
        int completion = tokenUsage.outputTokenCount() != null ? tokenUsage.outputTokenCount() : 0;
        int total = tokenUsage.totalTokenCount() != null ? tokenUsage.totalTokenCount() : prompt + completion;
        return new LLMProvider.UsageInfo(prompt, completion, total);
    }

    private static String toStopReason(FinishReason finishReason, List<LLMProvider.ToolCall> toolCalls) {
        if (!toolCalls.isEmpty()) {
            return "tool_calls";
        }
        if (finishReason == null) {
            return "end_turn";
        }
        return switch (finishReason) {
            case STOP -> "end_turn";
            case LENGTH -> "max_tokens";
            case TOOL_EXECUTION -> "tool_calls";
            case CONTENT_FILTER -> "content_filter";
            case OTHER -> "other";
        };
    }

    private static List<LLMProvider.ToolCall> toProviderToolCalls(AiMessage aiMessage) {
        if (aiMessage == null || !aiMessage.hasToolExecutionRequests()) {
            return List.of();
        }

        List<LLMProvider.ToolCall> toolCalls = new ArrayList<>();
        for (ToolExecutionRequest request : aiMessage.toolExecutionRequests()) {
            toolCalls.add(new LLMProvider.ToolCall(
                request.id(),
                request.name(),
                parseArgumentsJson(request.arguments())
            ));
        }
        return toolCalls;
    }

    private static List<ChatMessage> toChatMessages(List<Message> messages) {
        if (messages == null || messages.isEmpty()) {
            return List.of();
        }

        Map<String, String> toolNamesById = new HashMap<>();
        AtomicInteger syntheticIds = new AtomicInteger(1);
        List<ChatMessage> chatMessages = new ArrayList<>();

        for (Message message : messages) {
            String role = message.role() == null ? "user" : message.role();
            switch (role) {
                case "assistant" -> {
                    List<LLMProvider.ToolCall> toolCalls = extractStoredToolCalls(message.toolCalls());
                    if (toolCalls.isEmpty()) {
                        chatMessages.add(AiMessage.from(contentOrEmpty(message.content())));
                        continue;
                    }

                    List<ToolExecutionRequest> requests = new ArrayList<>();
                    for (LLMProvider.ToolCall toolCall : toolCalls) {
                        String id = ensureCallId(toolCall.id(), syntheticIds);
                        String name = TextUtils.hasText(toolCall.name()) ? toolCall.name() : "tool";
                        requests.add(ToolExecutionRequest.builder()
                            .id(id)
                            .name(name)
                            .arguments(argumentsToJson(toolCall.arguments()))
                            .build());
                        toolNamesById.put(id, name);
                    }

                    chatMessages.add(AiMessage.from(contentOrEmpty(message.content()), requests));
                }
                case "system" -> chatMessages.add(SystemMessage.from(contentOrEmpty(message.content())));
                case "tool" -> {
                    String id = TextUtils.hasText(message.toolCallId())
                        ? message.toolCallId()
                        : "tool-" + syntheticIds.getAndIncrement();
                    String toolName = toolNamesById.getOrDefault(id, "tool");
                    chatMessages.add(ToolExecutionResultMessage.from(id, toolName, contentOrEmpty(message.content())));
                }
                default -> chatMessages.add(UserMessage.from(contentOrEmpty(message.content())));
            }
        }

        return chatMessages;
    }

    private static List<LLMProvider.ToolCall> extractStoredToolCalls(Object rawToolCalls) {
        if (rawToolCalls == null) {
            return List.of();
        }

        List<LLMProvider.ToolCall> toolCalls = new ArrayList<>();
        if (rawToolCalls instanceof List<?> callList) {
            for (Object value : callList) {
                LLMProvider.ToolCall call = parseStoredToolCall(value);
                if (call != null) {
                    toolCalls.add(call);
                }
            }
            return toolCalls;
        }

        LLMProvider.ToolCall single = parseStoredToolCall(rawToolCalls);
        if (single != null) {
            toolCalls.add(single);
        }
        return toolCalls;
    }

    private static LLMProvider.ToolCall parseStoredToolCall(Object value) {
        if (value instanceof LLMProvider.ToolCall call) {
            return call;
        }
        if (!(value instanceof Map<?, ?> mapValue)) {
            return null;
        }

        String id = TextUtils.asString(mapValue.get("id"));
        String name = TextUtils.asString(mapValue.get("name"));
        Map<String, Object> arguments = toArgumentsMap(mapValue.get("arguments"));
        return new LLMProvider.ToolCall(id, name, arguments);
    }

    private static List<ToolSpecification> toToolSpecifications(List<Tool> tools) {
        if (tools == null || tools.isEmpty()) {
            return List.of();
        }

        List<ToolSpecification> specifications = new ArrayList<>();
        for (Tool tool : tools) {
            if (tool == null) {
                continue;
            }
            specifications.add(ToolSpecification.builder()
                .name(tool.name())
                .description(tool.description())
                .parameters(toObjectSchema(tool.parameters()))
                .build());
        }
        return specifications;
    }

    private static JsonObjectSchema toObjectSchema(Map<String, Object> schema) {
        JsonObjectSchema.Builder builder = JsonObjectSchema.builder();
        if (schema == null || schema.isEmpty()) {
            return builder.build();
        }

        String description = TextUtils.asString(schema.get("description"));
        if (TextUtils.hasText(description)) {
            builder.description(description);
        }

        Object properties = schema.get("properties");
        if (properties instanceof Map<?, ?> propertyMap) {
            for (Map.Entry<?, ?> entry : propertyMap.entrySet()) {
                String name = TextUtils.asString(entry.getKey());
                if (!TextUtils.hasText(name)) {
                    continue;
                }
                builder.addProperty(name, toJsonSchemaElement(entry.getValue()));
            }
        }

        List<String> required = toStringList(schema.get("required"));
        if (!required.isEmpty()) {
            builder.required(required);
        }

        if (schema.get("additionalProperties") instanceof Boolean additionalProperties) {
            builder.additionalProperties(additionalProperties);
        }

        return builder.build();
    }

    private static JsonSchemaElement toJsonSchemaElement(Object rawSchema) {
        if (!(rawSchema instanceof Map<?, ?> rawMap)) {
            return JsonStringSchema.builder().build();
        }

        Map<String, Object> schema = toStringKeyMap(rawMap);
        String description = TextUtils.asString(schema.get("description"));
        List<String> enumValues = toStringList(schema.get("enum"));
        String type = normalizedType(schema, enumValues);

        return switch (type) {
            case "object" -> toObjectSchema(schema);
            case "array" -> {
                JsonArraySchema.Builder builder = JsonArraySchema.builder()
                    .items(toJsonSchemaElement(schema.get("items")));
                if (TextUtils.hasText(description)) {
                    builder.description(description);
                }
                yield builder.build();
            }
            case "integer" -> {
                JsonIntegerSchema.Builder builder = JsonIntegerSchema.builder();
                if (TextUtils.hasText(description)) {
                    builder.description(description);
                }
                yield builder.build();
            }
            case "number" -> {
                JsonNumberSchema.Builder builder = JsonNumberSchema.builder();
                if (TextUtils.hasText(description)) {
                    builder.description(description);
                }
                yield builder.build();
            }
            case "boolean" -> {
                JsonBooleanSchema.Builder builder = JsonBooleanSchema.builder();
                if (TextUtils.hasText(description)) {
                    builder.description(description);
                }
                yield builder.build();
            }
            case "enum" -> {
                JsonEnumSchema.Builder builder = JsonEnumSchema.builder()
                    .enumValues(enumValues);
                if (TextUtils.hasText(description)) {
                    builder.description(description);
                }
                yield builder.build();
            }
            default -> {
                JsonStringSchema.Builder builder = JsonStringSchema.builder();
                if (TextUtils.hasText(description)) {
                    builder.description(description);
                }
                yield builder.build();
            }
        };
    }

    private static String normalizedType(Map<String, Object> schema, List<String> enumValues) {
        String type = TextUtils.asString(schema.get("type"));
        if (TextUtils.hasText(type)) {
            return type;
        }
        if (!enumValues.isEmpty()) {
            return "enum";
        }
        if (schema.containsKey("properties")) {
            return "object";
        }
        if (schema.containsKey("items")) {
            return "array";
        }
        return "string";
    }

    private static Map<String, Object> parseArgumentsJson(String argumentsJson) {
        if (!TextUtils.hasText(argumentsJson)) {
            return Map.of();
        }

        try {
            JsonNode root = JsonMappers.json().readTree(argumentsJson);
            if (root != null && root.isObject()) {
                return JsonMappers.json().convertValue(root, new TypeReference<>() {
                });
            }
        } catch (Exception ignored) {
        }

        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("_raw", argumentsJson);
        return fallback;
    }

    private static Map<String, Object> toArgumentsMap(Object arguments) {
        switch (arguments) {
            case null -> {
                return Map.of();
            }
            case Map<?, ?> rawMap -> {
                return toStringKeyMap(rawMap);
            }
            case String rawJson -> {
                return parseArgumentsJson(rawJson);
            }
            default -> {
            }
        }

        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("value", arguments);
        return fallback;
    }

    private static String argumentsToJson(Map<String, Object> arguments) {
        if (arguments == null || arguments.isEmpty()) {
            return "{}";
        }
        try {
            return JsonMappers.json().writeValueAsString(arguments);
        } catch (Exception ignored) {
            return "{}";
        }
    }

    private static String ensureCallId(String id, AtomicInteger counter) {
        if (TextUtils.hasText(id)) {
            return id;
        }
        return "call_" + counter.getAndIncrement();
    }

    private static String contentOrEmpty(String content) {
        return content == null ? "" : content;
    }

    private static List<String> toStringList(Object value) {
        switch (value) {
            case null -> {
                return List.of();
            }
            case String[] stringArray -> {
                return Arrays.stream(stringArray)
                        .filter(TextUtils::hasText)
                        .toList();
            }
            case Object[] array -> {
                List<String> values = new ArrayList<>();
                for (Object item : array) {
                    String asString = TextUtils.asString(item);
                    if (TextUtils.hasText(asString)) {
                        values.add(asString);
                    }
                }
                return values;
            }
            case Iterable<?> iterable -> {
                List<String> values = new ArrayList<>();
                for (Object item : iterable) {
                    String asString = TextUtils.asString(item);
                    if (TextUtils.hasText(asString)) {
                        values.add(asString);
                    }
                }
                return values;
            }
            default -> {
            }
        }

        String singleValue = TextUtils.asString(value);
        return TextUtils.hasText(singleValue) ? List.of(singleValue) : List.of();
    }

    private static Map<String, Object> toStringKeyMap(Map<?, ?> input) {
        Map<String, Object> output = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : input.entrySet()) {
            String key = TextUtils.asString(entry.getKey());
            if (!TextUtils.hasText(key)) {
                continue;
            }
            output.put(key, entry.getValue());
        }
        return output;
    }

    static void shutdownExecutor() {
        PROVIDER_CALL_EXECUTOR.shutdown();
        try {
            if (!PROVIDER_CALL_EXECUTOR.awaitTermination(EXECUTOR_SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                PROVIDER_CALL_EXECUTOR.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            PROVIDER_CALL_EXECUTOR.shutdownNow();
        }
    }
}
