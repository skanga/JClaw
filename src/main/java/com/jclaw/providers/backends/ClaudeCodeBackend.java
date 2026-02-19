package com.jclaw.providers.backends;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.jclaw.providers.backends.process.DefaultProcessRunner;
import com.jclaw.providers.backends.process.ProcessRunner;
import com.jclaw.providers.unified.UnifiedProviderBackend;
import com.jclaw.providers.unified.UnifiedProviderRequest;
import com.jclaw.providers.unified.UnifiedProviderResponse;
import com.jclaw.providers.unified.UnifiedToolCall;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.util.JsonMappers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class ClaudeCodeBackend implements UnifiedProviderBackend {
    private final String command;
    private final String workspace;
    private final ProcessRunner processRunner;
    private final boolean allowDangerousPermissions;

    public ClaudeCodeBackend(String workspace) {
        this("claude", workspace, false, new DefaultProcessRunner());
    }

    public ClaudeCodeBackend(String workspace, boolean allowDangerousPermissions) {
        this("claude", workspace, allowDangerousPermissions, new DefaultProcessRunner());
    }

    public ClaudeCodeBackend(String command, String workspace, boolean allowDangerousPermissions, ProcessRunner processRunner) {
        this.command = command == null || command.isBlank() ? "claude" : command;
        this.workspace = workspace;
        this.allowDangerousPermissions = allowDangerousPermissions;
        this.processRunner = Objects.requireNonNull(processRunner, "processRunner");
    }

    @Override
    public UnifiedProviderResponse generate(UnifiedProviderRequest request, ExecutionContext context) throws Exception {
        ExecutionContext effectiveContext = context == null ? ExecutionContext.none() : context;
        effectiveContext.throwIfCancelled();

        String systemPrompt = buildSystemPrompt(request.messages(), request.tools());
        String prompt = messagesToPrompt(request.messages());

        List<String> args = new ArrayList<>();
        args.add("-p");
        args.add("--output-format");
        args.add("json");
        if (allowDangerousPermissions) {
            args.add("--dangerously-skip-permissions");
        }
        args.add("--no-chrome");
        if (!systemPrompt.isBlank()) {
            args.add("--system-prompt");
            args.add(systemPrompt);
        }
        if (!request.model().isBlank() && !"claude-code".equalsIgnoreCase(request.model())) {
            args.add("--model");
            args.add(request.model());
        }
        args.add("-");

        ProcessRunner.ProcessResult result = processRunner.run(
            command,
            args,
            prompt,
            workspace,
            effectiveContext
        );

        if (result.exitCode() != 0) {
            String stderr = result.stderr().strip();
            if (!stderr.isBlank()) {
                throw new RuntimeException("claude cli error: " + stderr);
            }
            throw new RuntimeException("claude cli error: process exited with code " + result.exitCode());
        }

        return parseClaudeCliResponse(result.stdout());
    }

    private UnifiedProviderResponse parseClaudeCliResponse(String output) throws Exception {
        JsonNode root;
        try {
            root = JsonMappers.json().readTree(output);
        } catch (Exception e) {
            throw new RuntimeException("failed to parse claude cli response: " + e.getMessage(), e);
        }

        if (root.path("is_error").asBoolean(false)) {
            throw new RuntimeException("claude cli returned error: " + root.path("result").asText(""));
        }

        String resultText = root.path("result").asText("");
        List<UnifiedToolCall> toolCalls = extractToolCalls(resultText);

        String finishReason = toolCalls.isEmpty() ? "stop" : "tool_calls";
        String content = toolCalls.isEmpty() ? resultText : stripToolCallsJson(resultText);

        return new UnifiedProviderResponse(stripTrailingEscapedNewline(content), toolCalls, finishReason);
    }

    private String messagesToPrompt(List<UnifiedProviderRequest.RequestMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return "";
        }

        List<String> parts = new ArrayList<>();
        for (UnifiedProviderRequest.RequestMessage message : messages) {
            if (message == null) {
                continue;
            }

            String role = message.role() == null ? "user" : message.role();
            switch (role) {
                case "system" -> {
                    // handled by --system-prompt
                }
                case "user" -> parts.add("User: " + message.content());
                case "assistant" -> parts.add("Assistant: " + message.content());
                case "tool" -> parts.add("[Tool Result for " + message.toolCallId() + "]: " + message.content());
                default -> parts.add("User: " + message.content());
            }
        }

        if (parts.size() == 1 && parts.getFirst().startsWith("User: ")) {
            return parts.getFirst().substring("User: ".length());
        }
        return String.join("\n", parts);
    }

    private String buildSystemPrompt(
        List<UnifiedProviderRequest.RequestMessage> messages,
        List<UnifiedProviderRequest.RequestTool> tools
    ) throws Exception {
        List<String> parts = new ArrayList<>();
        if (messages != null) {
            for (UnifiedProviderRequest.RequestMessage message : messages) {
                if (message != null && "system".equals(message.role())) {
                    parts.add(message.content());
                }
            }
        }

        if (tools != null && !tools.isEmpty()) {
            parts.add(buildToolsPrompt(tools));
        }

        return String.join("\n\n", parts);
    }

    private String buildToolsPrompt(List<UnifiedProviderRequest.RequestTool> tools) throws Exception {
        StringBuilder builder = new StringBuilder();
        builder.append("## Available Tools\n\n");
        builder.append("When you need to use a tool, respond with ONLY a JSON object:\n\n");
        builder.append("```json\n");
        builder.append("{\"tool_calls\":[{\"id\":\"call_xxx\",\"type\":\"function\",\"function\":{\"name\":\"tool_name\",\"arguments\":\"{...}\"}}]}");
        builder.append("\n```\n\n");
        builder.append("CRITICAL: The 'arguments' field MUST be a JSON-encoded STRING.\n\n");
        builder.append("### Tool Definitions:\n\n");

        for (UnifiedProviderRequest.RequestTool tool : tools) {
            if (tool == null || tool.name().isBlank()) {
                continue;
            }
            builder.append("#### ").append(tool.name()).append("\n");
            if (!tool.description().isBlank()) {
                builder.append("Description: ").append(tool.description()).append("\n");
            }
            if (!tool.parameters().isEmpty()) {
                builder.append("Parameters:\n```json\n");
                builder.append(JsonMappers.json().writeValueAsString(tool.parameters()));
                builder.append("\n```\n");
            }
            builder.append("\n");
        }

        return builder.toString();
    }

    private List<UnifiedToolCall> extractToolCalls(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }

        int start = text.indexOf("{\"tool_calls\"");
        if (start < 0) {
            return List.of();
        }
        int end = findMatchingBrace(text, start);
        if (end <= start) {
            return List.of();
        }

        String toolCallsJson = text.substring(start, end);
        try {
            JsonNode wrapper = JsonMappers.json().readTree(toolCallsJson);
            JsonNode calls = wrapper.path("tool_calls");
            if (!calls.isArray()) {
                return List.of();
            }

            List<UnifiedToolCall> output = new ArrayList<>();
            for (JsonNode callNode : calls) {
                String id = callNode.path("id").asText("");
                String name = callNode.path("name").asText("");

                JsonNode functionNode = callNode.path("function");
                if (name.isBlank() && functionNode.isObject()) {
                    name = functionNode.path("name").asText("");
                }

                String rawArguments = callNode.path("arguments").asText(null);
                if (rawArguments == null && functionNode.isObject()) {
                    rawArguments = functionNode.path("arguments").asText(null);
                }

                output.add(new UnifiedToolCall(id, name, parseArguments(rawArguments)));
            }
            return output;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private String stripToolCallsJson(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }

        int start = text.indexOf("{\"tool_calls\"");
        if (start < 0) {
            return text;
        }
        int end = findMatchingBrace(text, start);
        if (end <= start) {
            return text;
        }

        return stripTrailingEscapedNewline(text.substring(0, start)) + text.substring(end);
    }

    private String stripTrailingEscapedNewline(String value) {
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

    private Map<String, Object> parseArguments(String rawArguments) {
        if (rawArguments == null || rawArguments.isBlank()) {
            return Map.of();
        }

        try {
            return JsonMappers.json().readValue(rawArguments, new TypeReference<Map<String, Object>>() {});
        } catch (Exception ignored) {
            return Map.of("_raw", rawArguments);
        }
    }

    private int findMatchingBrace(String text, int startPos) {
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
}
