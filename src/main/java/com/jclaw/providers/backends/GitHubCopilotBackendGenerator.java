package com.jclaw.providers.backends;

import com.fasterxml.jackson.databind.JsonNode;
import com.jclaw.providers.backends.copilot.CopilotSessionClient;
import com.jclaw.providers.backends.copilot.GrpcCopilotSessionClient;
import com.jclaw.providers.common.BackendGenerator;
import com.jclaw.providers.common.ProviderRequest;
import com.jclaw.providers.common.ProviderResponse;
import com.jclaw.providers.common.ToolCall;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.util.JsonMappers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.jclaw.providers.backends.ToolCallParser.findMatchingBrace;
import static com.jclaw.providers.backends.ToolCallParser.findToolCallsStart;
import static com.jclaw.providers.backends.ToolCallParser.parseArguments;
import static com.jclaw.providers.backends.ToolCallParser.stripTrailingEscapedNewline;

public class GitHubCopilotBackendGenerator implements BackendGenerator {
    private final String apiBase;
    private final String connectMode;
    private final String defaultModel;
    private final CopilotSessionClient grpcClient;

    public GitHubCopilotBackendGenerator(String apiBase, String connectMode, String defaultModel) {
        this(apiBase, connectMode, defaultModel, new GrpcCopilotSessionClient(apiBase));
    }

    public GitHubCopilotBackendGenerator(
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
    public ProviderResponse generate(ProviderRequest request, ExecutionContext context) throws Exception {
        ExecutionContext effectiveContext = context == null ? ExecutionContext.none() : context;
        effectiveContext.throwIfCancelled();

        String mode = connectMode == null || connectMode.isBlank()
            ? "grpc"
            : connectMode.strip().toLowerCase(Locale.ROOT);

        // Only grpc transport is implemented today; fail fast on unsupported modes.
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

        return new ProviderResponse(parsed.content(), parsed.toolCalls(), stopReason);
    }

    private String serializePrompt(List<ProviderRequest.RequestMessage> messages) throws Exception {
        List<Map<String, String>> output = new ArrayList<>();
        if (messages != null) {
            for (ProviderRequest.RequestMessage message : messages) {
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

        // Copilot output can include plain text plus a tool_calls JSON block.
        // Find the JSON object and treat surrounding text as assistant content.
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

        List<ToolCall> toolCalls = parseToolCallsFromNode(root);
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

        // If parsing fails, attempt a tolerant repair to recover from truncated/misaligned braces.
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

    private List<ToolCall> parseToolCallsFromNode(JsonNode root) {
        JsonNode calls = root.path("tool_calls");
        if (!calls.isArray()) {
            return List.of();
        }

        List<ToolCall> output = new ArrayList<>();
        for (JsonNode call : calls) {
            if (call == null || !call.isObject()) {
                continue;
            }

            // Accept either flat or nested "function" layouts for tool definitions.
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

            output.add(new ToolCall(
                call.path("id").asText(""),
                name,
                parseArguments(args)
            ));
        }

        return output;
    }

    private static String normalizeStopReason(String stopReason) {
        return stopReason == null || stopReason.isBlank() ? "end_turn" : stopReason.strip();
    }

    private record CopilotParseResult(String content, List<ToolCall> toolCalls) {}
}
