package com.jclaw.providers.backends;

import com.fasterxml.jackson.databind.JsonNode;
import com.jclaw.providers.backends.process.DefaultProcessRunner;
import com.jclaw.providers.backends.process.ProcessRunner;
import com.jclaw.providers.common.BackendGenerator;
import com.jclaw.providers.common.ProviderRequest;
import com.jclaw.providers.common.ProviderResponse;
import com.jclaw.providers.common.ToolCall;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.util.JsonMappers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.jclaw.providers.backends.ToolCallParser.findMatchingBrace;
import static com.jclaw.providers.backends.ToolCallParser.findToolCallsStart;
import static com.jclaw.providers.backends.ToolCallParser.parseArguments;
import static com.jclaw.providers.backends.ToolCallParser.stripTrailingEscapedNewline;

public class ClaudeCodeBackendGenerator implements BackendGenerator {
    private final String command;
    private final String workspace;
    private final ProcessRunner processRunner;
    private final boolean allowDangerousPermissions;

    public ClaudeCodeBackendGenerator(String workspace) {
        this("claude", workspace, false, new DefaultProcessRunner());
    }

    public ClaudeCodeBackendGenerator(String workspace, boolean allowDangerousPermissions) {
        this("claude", workspace, allowDangerousPermissions, new DefaultProcessRunner());
    }

    public ClaudeCodeBackendGenerator(String command, String workspace, boolean allowDangerousPermissions, ProcessRunner processRunner) {
        this.command = command == null || command.isBlank() ? "claude" : command;
        this.workspace = workspace;
        this.allowDangerousPermissions = allowDangerousPermissions;
        this.processRunner = Objects.requireNonNull(processRunner, "processRunner");
    }

    @Override
    public ProviderResponse generate(ProviderRequest request, ExecutionContext context) throws Exception {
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

    private ProviderResponse parseClaudeCliResponse(String output) {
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
        List<ToolCall> toolCalls = extractToolCalls(resultText);

        String finishReason = toolCalls.isEmpty() ? "stop" : "tool_calls";
        String content = toolCalls.isEmpty() ? resultText : stripToolCallsJson(resultText);

        return new ProviderResponse(stripTrailingEscapedNewline(content), toolCalls, finishReason);
    }

    private String messagesToPrompt(List<ProviderRequest.RequestMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return "";
        }

        List<String> parts = new ArrayList<>();
        for (ProviderRequest.RequestMessage message : messages) {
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
        List<ProviderRequest.RequestMessage> messages,
        List<ProviderRequest.RequestTool> tools
    ) throws Exception {
        List<String> parts = new ArrayList<>();
        if (messages != null) {
            for (ProviderRequest.RequestMessage message : messages) {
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

    private String buildToolsPrompt(List<ProviderRequest.RequestTool> tools) throws Exception {
        StringBuilder builder = new StringBuilder();
        builder.append("## Available Tools\n\n");
        builder.append("When you need to use a tool, respond with ONLY a JSON object:\n\n");
        builder.append("```json\n");
        builder.append("{\"tool_calls\":[{\"id\":\"call_xxx\",\"type\":\"function\",\"function\":{\"name\":\"tool_name\",\"arguments\":\"{...}\"}}]}");
        builder.append("\n```\n\n");
        builder.append("CRITICAL: The 'arguments' field MUST be a JSON-encoded STRING.\n\n");
        builder.append("### Tool Definitions:\n\n");

        for (ProviderRequest.RequestTool tool : tools) {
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

    private List<ToolCall> extractToolCalls(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }

        int start = findToolCallsStart(text);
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

            List<ToolCall> output = new ArrayList<>();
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

                output.add(new ToolCall(id, name, parseArguments(rawArguments)));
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

        int start = findToolCallsStart(text);
        if (start < 0) {
            return text;
        }
        int end = findMatchingBrace(text, start);
        if (end <= start) {
            return text;
        }

        return stripTrailingEscapedNewline(text.substring(0, start)) + text.substring(end);
    }
}
