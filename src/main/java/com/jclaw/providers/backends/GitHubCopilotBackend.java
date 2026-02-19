package com.jclaw.providers.backends;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.jclaw.providers.backends.copilot.CopilotSessionClient;
import com.jclaw.providers.backends.copilot.GrpcCopilotSessionClient;
import com.jclaw.providers.unified.UnifiedProviderBackend;
import com.jclaw.providers.unified.UnifiedProviderRequest;
import com.jclaw.providers.unified.UnifiedProviderResponse;
import com.jclaw.providers.unified.UnifiedToolCall;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.util.JsonMappers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class GitHubCopilotBackend implements UnifiedProviderBackend {
    private final String apiBase;
    private final String connectMode;
    private final String defaultModel;
    private final CopilotSessionClient grpcClient;

    public GitHubCopilotBackend(String apiBase, String connectMode, String defaultModel) {
        this(apiBase, connectMode, defaultModel, new GrpcCopilotSessionClient(apiBase));
    }

    public GitHubCopilotBackend(
        String apiBase,
        String connectMode,
        String defaultModel,
        CopilotSessionClient grpcClient
    ) {
        this.apiBase = apiBase;
        this.connectMode = connectMode;
        this.defaultModel = defaultModel;
        this.grpcClient = grpcClient;
    }

    @Override
    public UnifiedProviderResponse generate(UnifiedProviderRequest request, ExecutionContext context) throws Exception {
        ExecutionContext effectiveContext = context == null ? ExecutionContext.none() : context;
        effectiveContext.throwIfCancelled();

        String mode = connectMode == null || connectMode.isBlank()
            ? "grpc"
            : connectMode.strip().toLowerCase(Locale.ROOT);

        if (!"grpc".equals(mode)) {
            throw new IllegalArgumentException(
                "Unsupported github_copilot connect_mode '" + mode + "'. Supported: grpc"
            );
        }

        String model = request.model() != null && !request.model().isBlank() ? request.model() : defaultModel;
        String prompt = serializePrompt(request.messages());
        CopilotSessionClient.CopilotSessionResponse response = grpcClient.send(effectiveContext, model, prompt);
        CopilotParseResult parsed = parseToolCalls(response.content());
        String stopReason = parsed.toolCalls().isEmpty()
            ? normalizeStopReason(response.stopReason())
            : "tool_calls";

        return new UnifiedProviderResponse(parsed.content(), parsed.toolCalls(), stopReason);
    }

    private String serializePrompt(List<UnifiedProviderRequest.RequestMessage> messages) throws Exception {
        List<Map<String, String>> output = new ArrayList<>();
        if (messages != null) {
            for (UnifiedProviderRequest.RequestMessage message : messages) {
                if (message == null) {
                    continue;
                }
                Map<String, String> entry = new LinkedHashMap<>();
                entry.put("role", message.role() == null || message.role().isBlank() ? "user" : message.role());
                entry.put("content", message.content() == null ? "" : message.content());
                output.add(entry);
            }
        }
        return JsonMappers.json().writeValueAsString(output);
    }

    private CopilotParseResult parseToolCalls(String content) {
        if (content == null || content.isBlank()) {
            return new CopilotParseResult("", List.of());
        }

        int toolCallStart = findToolCallsStart(content);
        if (toolCallStart < 0) {
            return new CopilotParseResult(content.strip(), List.of());
        }

        int toolCallEnd = findMatchingBrace(content, toolCallStart);
        int toolCallPayloadEnd = toolCallEnd > toolCallStart ? toolCallEnd : content.length();
        JsonNode root = parseToolCallPayload(content.substring(toolCallStart, toolCallPayloadEnd));
        if (root == null) {
            return new CopilotParseResult(content.strip(), List.of());
        }

        List<UnifiedToolCall> toolCalls = parseToolCallsFromNode(root);
        if (toolCalls.isEmpty()) {
            return new CopilotParseResult(content.strip(), List.of());
        }

        String before = stripTrailingEscapedNewline(content.substring(0, toolCallStart));
        String after = toolCallEnd > toolCallStart ? content.substring(toolCallEnd) : "";
        String text = (before + "\n" + after).strip();
        return new CopilotParseResult(text, toolCalls);
    }

    private static JsonNode parseToolCallPayload(String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }

        try {
            return JsonMappers.json().readTree(payload);
        } catch (Exception ignored) {
            // fall through to repair attempt
        }

        String repaired = repairToolCallPayload(payload);
        if (repaired.isBlank() || repaired.equals(payload)) {
            return null;
        }
        try {
            return JsonMappers.json().readTree(repaired);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String repairToolCallPayload(String payload) {
        StringBuilder builder = new StringBuilder(payload.length() + 16);
        boolean inString = false;
        boolean escaped = false;
        int objectDepth = 0;
        int arrayDepth = 0;

        for (int i = 0; i < payload.length(); i++) {
            char c = payload.charAt(i);
            if (inString) {
                builder.append(c);
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }

            if (c == '"') {
                inString = true;
                builder.append(c);
                continue;
            }
            if (c == '{') {
                builder.append(c);
                objectDepth++;
                continue;
            }
            if (c == '}') {
                if (objectDepth > 0) {
                    objectDepth--;
                }
                builder.append(c);
                continue;
            }
            if (c == '[') {
                builder.append(c);
                arrayDepth++;
                continue;
            }
            if (c == ']') {
                if (arrayDepth == 1 && objectDepth > 1) {
                    while (objectDepth > 1) {
                        builder.append('}');
                        objectDepth--;
                    }
                }
                if (arrayDepth > 0) {
                    arrayDepth--;
                }
                builder.append(c);
                continue;
            }

            builder.append(c);
        }

        while (arrayDepth > 0) {
            builder.append(']');
            arrayDepth--;
        }
        while (objectDepth > 1) {
            builder.append('}');
            objectDepth--;
        }

        return builder.toString();
    }

    private static int findToolCallsStart(String content) {
        int keyIndex = content.indexOf("\"tool_calls\"");
        if (keyIndex < 0) {
            return -1;
        }
        return content.lastIndexOf('{', keyIndex);
    }

    private static int findMatchingBrace(String text, int startPos) {
        if (startPos < 0 || startPos >= text.length() || text.charAt(startPos) != '{') {
            return -1;
        }

        int depth = 0;
        boolean inString = false;
        boolean escaped = false;

        for (int i = startPos; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                    continue;
                }
                if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }

            if (c == '"') {
                inString = true;
                continue;
            }

            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i + 1;
                }
            }
        }
        return -1;
    }

    private static String stripTrailingEscapedNewline(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }

        String result = value;
        while (true) {
            String stripped = result.stripTrailing();
            if (!stripped.equals(result)) {
                result = stripped;
                continue;
            }
            if (result.endsWith("\\n")) {
                result = result.substring(0, result.length() - 2);
                continue;
            }
            return result;
        }
    }

    private List<UnifiedToolCall> parseToolCallsFromNode(JsonNode root) {
        JsonNode calls = root.path("tool_calls");
        if (!calls.isArray()) {
            return List.of();
        }

        List<UnifiedToolCall> output = new ArrayList<>();
        for (JsonNode call : calls) {
            if (call == null || !call.isObject()) {
                continue;
            }

            JsonNode function = call.path("function");
            String name = call.path("name").asText("");
            if (name.isBlank() && function.isObject()) {
                name = function.path("name").asText("");
            }
            if (name.isBlank()) {
                continue;
            }

            JsonNode args = call.path("arguments");
            if ((args == null || args.isMissingNode() || args.isNull()) && function.isObject()) {
                args = function.path("arguments");
            }

            output.add(new UnifiedToolCall(
                call.path("id").asText(""),
                name,
                parseArguments(args)
            ));
        }

        return output;
    }

    private Map<String, Object> parseArguments(JsonNode arguments) {
        if (arguments == null || arguments.isMissingNode() || arguments.isNull()) {
            return Map.of();
        }

        if (arguments.isTextual()) {
            String rawArguments = arguments.asText();
            try {
                JsonNode parsed = JsonMappers.json().readTree(rawArguments);
                if (parsed != null && parsed.isObject()) {
                    return JsonMappers.json().convertValue(parsed, new TypeReference<Map<String, Object>>() {});
                }
            } catch (Exception ignored) {
                // fall through
            }
            return Map.of("_raw", rawArguments);
        }

        if (arguments.isObject()) {
            try {
                return JsonMappers.json().convertValue(arguments, new TypeReference<Map<String, Object>>() {});
            } catch (Exception ignored) {
                // fall through
            }
        }

        return Map.of();
    }

    private static String normalizeStopReason(String stopReason) {
        return stopReason == null || stopReason.isBlank() ? "end_turn" : stopReason.strip();
    }

    private record CopilotParseResult(String content, List<UnifiedToolCall> toolCalls) {}
}
