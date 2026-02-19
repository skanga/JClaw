package com.jclaw.providers.backends;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.jclaw.providers.backends.http.HttpJsonClient;
import com.jclaw.providers.unified.UnifiedProviderBackend;
import com.jclaw.providers.unified.UnifiedProviderRequest;
import com.jclaw.providers.unified.UnifiedProviderResponse;
import com.jclaw.providers.unified.UnifiedToolCall;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.util.JsonMappers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class CodexBackend implements UnifiedProviderBackend {
    private static final String DEFAULT_API_BASE = "https://chatgpt.com/backend-api/codex";
    private static final String DEFAULT_INSTRUCTIONS = "You are Codex, a coding assistant.";

    private final String apiBase;
    private final String apiKey;
    private final String accountId;
    private final AuthTokenSource authTokenSource;
    private final HttpJsonClient httpJsonClient;

    public CodexBackend(String apiBase, String apiKey, String accountId, HttpJsonClient httpJsonClient) {
        this(apiBase, apiKey, accountId, null, httpJsonClient);
    }

    public CodexBackend(
        String apiBase,
        String apiKey,
        String accountId,
        AuthTokenSource authTokenSource,
        HttpJsonClient httpJsonClient
    ) {
        this.apiBase = (apiBase == null || apiBase.isBlank()) ? DEFAULT_API_BASE : trimTrailingSlash(apiBase);
        this.apiKey = apiKey;
        this.accountId = accountId;
        this.authTokenSource = authTokenSource;
        this.httpJsonClient = httpJsonClient == null ? new HttpJsonClient() : httpJsonClient;
    }

    @Override
    public UnifiedProviderResponse generate(UnifiedProviderRequest request, ExecutionContext context) throws Exception {
        ExecutionContext effectiveContext = context == null ? ExecutionContext.none() : context;
        effectiveContext.throwIfCancelled();

        Map<String, Object> payload = buildPayload(request);
        Map<String, String> headers = new LinkedHashMap<>();

        AuthToken token = resolveToken();
        String effectiveToken = token.accessToken();
        String effectiveAccountId = token.accountId();

        if (effectiveToken != null && !effectiveToken.isBlank()) {
            headers.put("Authorization", "Bearer " + effectiveToken);
        }
        if (effectiveAccountId != null && !effectiveAccountId.isBlank()) {
            headers.put("Chatgpt-Account-Id", effectiveAccountId);
        }

        JsonNode response = httpJsonClient.postJson(apiBase + "/responses", headers, payload, effectiveContext);
        return parseResponse(response);
    }

    private AuthToken resolveToken() throws Exception {
        if (authTokenSource != null) {
            AuthToken token = authTokenSource.resolve();
            if (token != null) {
                return token;
            }
        }
        return new AuthToken(apiKey, accountId);
    }

    private Map<String, Object> buildPayload(UnifiedProviderRequest request) {
        List<Map<String, Object>> input = new ArrayList<>();
        String instructions = "";

        for (UnifiedProviderRequest.RequestMessage message : request.messages()) {
            if (message == null) {
                continue;
            }
            switch (message.role()) {
                case "system" -> instructions = message.content();
                case "user" -> {
                    if (message.toolCallId() != null && !message.toolCallId().isBlank()) {
                        input.add(Map.of(
                            "type", "function_call_output",
                            "call_id", message.toolCallId(),
                            "output", message.content() == null ? "" : message.content()
                        ));
                    } else {
                        input.add(messageItem("user", message.content()));
                    }
                }
                case "assistant" -> {
                    if (!message.toolCalls().isEmpty()) {
                        if (message.content() != null && !message.content().isBlank()) {
                            input.add(messageItem("assistant", message.content()));
                        }
                        for (UnifiedToolCall toolCall : message.toolCalls()) {
                            input.add(Map.of(
                                "type", "function_call",
                                "call_id", toolCall.id() == null ? "" : toolCall.id(),
                                "name", toolCall.name() == null ? "" : toolCall.name(),
                                "arguments", toJson(toolCall.arguments())
                            ));
                        }
                    } else {
                        input.add(messageItem("assistant", message.content()));
                    }
                }
                case "tool" -> input.add(Map.of(
                    "type", "function_call_output",
                    "call_id", message.toolCallId() == null ? "" : message.toolCallId(),
                    "output", message.content() == null ? "" : message.content()
                ));
                default -> input.add(messageItem("user", message.content()));
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", request.model());
        payload.put("input", input);
        payload.put("store", false);
        payload.put("instructions", instructions.isBlank() ? DEFAULT_INSTRUCTIONS : instructions);

        Object maxTokens = request.options().get("max_tokens");
        if (maxTokens instanceof Number maxTokensNumber) {
            payload.put("max_output_tokens", maxTokensNumber.intValue());
        }
        Object temperature = request.options().get("temperature");
        if (temperature instanceof Number temperatureNumber) {
            payload.put("temperature", temperatureNumber.doubleValue());
        }

        if (!request.tools().isEmpty()) {
            List<Map<String, Object>> tools = new ArrayList<>();
            for (UnifiedProviderRequest.RequestTool tool : request.tools()) {
                tools.add(Map.of(
                    "type", "function",
                    "name", tool.name(),
                    "description", tool.description(),
                    "parameters", tool.parameters(),
                    "strict", false
                ));
            }
            payload.put("tools", tools);
        }

        return payload;
    }

    private UnifiedProviderResponse parseResponse(JsonNode response) {
        StringBuilder content = new StringBuilder();
        List<UnifiedToolCall> toolCalls = new ArrayList<>();

        JsonNode output = response.path("output");
        if (output.isArray()) {
            for (JsonNode item : output) {
                String type = item.path("type").asText("");
                if ("message".equals(type)) {
                    JsonNode contentNodes = item.path("content");
                    if (contentNodes.isArray()) {
                        for (JsonNode contentNode : contentNodes) {
                            if ("output_text".equals(contentNode.path("type").asText(""))) {
                                content.append(contentNode.path("text").asText(""));
                            }
                        }
                    }
                } else if ("function_call".equals(type)) {
                    String argumentsRaw = item.path("arguments").asText("");
                    toolCalls.add(new UnifiedToolCall(
                        item.path("call_id").asText(""),
                        item.path("name").asText(""),
                        parseArguments(argumentsRaw)
                    ));
                }
            }
        }

        String stopReason = "end_turn";
        if (!toolCalls.isEmpty()) {
            stopReason = "tool_calls";
        }
        if ("incomplete".equals(response.path("status").asText(""))) {
            stopReason = "max_tokens";
        }

        return new UnifiedProviderResponse(content.toString(), toolCalls, stopReason);
    }

    private Map<String, Object> parseArguments(String argumentsRaw) {
        if (argumentsRaw == null || argumentsRaw.isBlank()) {
            return Map.of();
        }
        try {
            return JsonMappers.json().readValue(argumentsRaw, new TypeReference<Map<String, Object>>() {});
        } catch (Exception ignored) {
            return Map.of("raw", argumentsRaw);
        }
    }

    private static Map<String, Object> messageItem(String role, String content) {
        return Map.of(
            "type", "message",
            "role", role,
            "content", content == null ? "" : content
        );
    }

    private static String toJson(Map<String, Object> value) {
        try {
            return JsonMappers.json().writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception ignored) {
            return "{}";
        }
    }

    private static String trimTrailingSlash(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return value.substring(0, end);
    }

    @FunctionalInterface
    public interface AuthTokenSource {
        AuthToken resolve() throws Exception;
    }

    public record AuthToken(String accessToken, String accountId) {}
}
