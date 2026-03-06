package com.jclaw.providers.backends;

import com.fasterxml.jackson.databind.JsonNode;
import com.jclaw.providers.backends.http.HttpJsonClient;
import com.jclaw.providers.common.BackendGenerator;
import com.jclaw.providers.common.ProviderRequest;
import com.jclaw.providers.common.ProviderResponse;
import com.jclaw.providers.common.ToolCall;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.util.JsonMappers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.jclaw.providers.backends.ToolCallParser.parseArguments;

public class CodexBackendGenerator implements BackendGenerator {
    private static final String DEFAULT_API_BASE = "https://chatgpt.com/backend-api/codex";
    private static final String DEFAULT_INSTRUCTIONS = "You are Codex, a coding assistant.";

    private final String apiBase;
    private final String apiKey;
    private final String accountId;
    private final AuthTokenSource authTokenSource;
    private final HttpJsonClient httpJsonClient;

    public CodexBackendGenerator(String apiBase, String apiKey, String accountId, HttpJsonClient httpJsonClient) {
        this(apiBase, apiKey, accountId, null, httpJsonClient);
    }

    public CodexBackendGenerator(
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
    public ProviderResponse generate(ProviderRequest request, ExecutionContext context) throws Exception {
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

    private Map<String, Object> buildPayload(ProviderRequest request) {
        List<Map<String, Object>> input = new ArrayList<>();
        String instructions = "";

        for (ProviderRequest.RequestMessage message : request.messages()) {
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
                        for (ToolCall toolCall : message.toolCalls()) {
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
        payload.put("stream", true);
        payload.put("instructions", instructions.isBlank() ? DEFAULT_INSTRUCTIONS : instructions);

        if (!request.tools().isEmpty()) {
            List<Map<String, Object>> tools = new ArrayList<>();
            for (ProviderRequest.RequestTool tool : request.tools()) {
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

    private ProviderResponse parseResponse(JsonNode response) {
        StringBuilder content = new StringBuilder();
        List<ToolCall> toolCalls = new ArrayList<>();

        JsonNode output = response.path("output");
        if (output.isArray()) {
            for (JsonNode item : output) {
                String type = item.path("type").asText("");
                if ("message".equals(type)) {
                    JsonNode contentNodes = item.path("content");
                    if (contentNodes.isArray()) {
                        for (JsonNode contentNode : contentNodes) {
                            String contentType = contentNode.path("type").asText("");
                            if ("output_text".equals(contentType) || "text".equals(contentType)) {
                                content.append(contentNode.path("text").asText(""));
                            }
                        }
                    }
                } else if ("function_call".equals(type)) {
                    String argumentsRaw = item.path("arguments").asText("");
                    toolCalls.add(new ToolCall(
                        item.path("call_id").asText(""),
                        item.path("name").asText(""),
                        parseArguments(argumentsRaw, "raw")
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

        return new ProviderResponse(content.toString(), toolCalls, stopReason);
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
