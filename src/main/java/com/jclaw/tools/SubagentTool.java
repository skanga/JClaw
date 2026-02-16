package com.jclaw.tools;

import com.jclaw.providers.LLMProvider;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Synchronous subagent execution tool.
 */
public class SubagentTool implements Tool, ContextualTool {
    private final LLMProvider provider;
    private final ToolRegistry tools;
    private final int maxIterations;

    private final ThreadLocal<String> originChannel = ThreadLocal.withInitial(() -> "cli");
    private final ThreadLocal<String> originChatId = ThreadLocal.withInitial(() -> "direct");

    public SubagentTool(LLMProvider provider, ToolRegistry tools) {
        this(provider, tools, 10);
    }

    public SubagentTool(LLMProvider provider, ToolRegistry tools, int maxIterations) {
        this.provider = provider;
        this.tools = tools;
        this.maxIterations = maxIterations > 0 ? maxIterations : 10;
    }

    @Override
    public String name() {
        return "subagent";
    }

    @Override
    public String description() {
        return "Execute a delegated task synchronously and return the subagent result.";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of(
                "task", Map.of(
                    "type", "string",
                    "description", "Task for subagent to complete"
                ),
                "label", Map.of(
                    "type", "string",
                    "description", "Optional task label"
                )
            ),
            "required", new String[]{"task"}
        );
    }

    @Override
    public void setContext(String channel, String chatId) {
        originChannel.set(channel == null || channel.isBlank() ? "cli" : channel);
        originChatId.set(chatId == null || chatId.isBlank() ? "direct" : chatId);
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        return execute(args, ExecutionContext.none());
    }

    @Override
    public ToolResult execute(Map<String, Object> args, ExecutionContext context) {
        ExecutionContext requestContext = context == null ? ExecutionContext.none() : context;
        requestContext.throwIfCancelled();

        String task = asString(args.get("task"));
        if (task == null || task.isBlank()) {
            return ToolResult.error("task is required");
        }

        if (provider == null || tools == null) {
            return ToolResult.error("Subagent manager not configured");
        }

        String currentChannel = originChannel.get();
        String currentChatId = originChatId.get();
        updateSubagentToolContexts(currentChannel, currentChatId);

        List<Message> messages = new ArrayList<>();
        messages.add(new Message(
            "system",
            "You are a subagent. Complete the given task independently and provide a clear, concise result."
        ));
        messages.add(new Message("user", task));

        ToolLoopRunner.Result result;
        try {
            result = ToolLoopRunner.run(
                provider,
                tools,
                messages,
                maxIterations,
                currentChannel,
                currentChatId,
                requestContext
            );
        } catch (RuntimeException e) {
            return ToolResult.error("Subagent failed: " + e.getMessage(), e);
        }

        String label = asString(args.get("label"));
        String labelText = label == null || label.isBlank() ? "(unnamed)" : label;
        String llmContent = "Subagent task completed:\n"
            + "Label: " + labelText + "\n"
            + "Origin: " + currentChannel + ":" + currentChatId + "\n"
            + "Iterations: " + result.iterations() + "\n"
            + "Result: " + result.content();

        String forUser = truncate(result.content(), 500);
        return ToolResult.rich(llmContent, forUser);
    }

    private void updateSubagentToolContexts(String channel, String chatId) {
        Tool messageTool = tools.getTool("message");
        if (messageTool instanceof ContextualTool contextual) {
            contextual.setContext(channel, chatId);
        }
    }

    public void setMessageSendCallback(MessageTool.SendCallback callback) {
        Tool tool = tools.getTool("message");
        if (tool instanceof MessageTool messageTool) {
            messageTool.setSendCallback(callback);
        }
    }

    private String asString(Object value) {
        return value == null ? null : value.toString();
    }

    private String truncate(String text, int maxLen) {
        if (text == null || text.length() <= maxLen) {
            return text == null ? "" : text;
        }
        return text.substring(0, maxLen) + "...";
    }
}
