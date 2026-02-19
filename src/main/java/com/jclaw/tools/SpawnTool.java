package com.jclaw.tools;

import com.jclaw.providers.LLMProvider;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Spawn tool for creating subagent tasks that run asynchronously
 */
public class SpawnTool implements Tool, ContextualTool {
    private static final Logger log = LoggerFactory.getLogger(SpawnTool.class);
    private static final int DEFAULT_MAX_ITERATIONS = 10;

    @FunctionalInterface
    public interface CompletionCallback {
        void onComplete(SubagentTask task, ToolResult result);
    }

    private final LLMProvider provider;
    private final ToolRegistry tools;
    private final ExecutorService executor;
    private final ConcurrentHashMap<String, SubagentTask> tasks;
    private final AtomicInteger nextId;
    private final ThreadLocal<String> originChannel = ThreadLocal.withInitial(() -> "cli");
    private final ThreadLocal<String> originChatId = ThreadLocal.withInitial(() -> "direct");
    private volatile CompletionCallback completionCallback;

    public SpawnTool(LLMProvider provider, ToolRegistry tools) {
        this.provider = provider;
        this.tools = tools;
        this.executor = Executors.newCachedThreadPool();
        this.tasks = new ConcurrentHashMap<>();
        this.nextId = new AtomicInteger(1);
    }

    @Override
    public String name() {
        return "spawn";
    }

    @Override
    public String description() {
        return "Spawn a subagent to handle a task asynchronously. Use this for parallel or long-running tasks. The subagent will complete the task and report results.";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of(
                "task", Map.of(
                    "type", "string",
                    "description", "The task for the subagent to complete"
                ),
                "label", Map.of(
                    "type", "string",
                    "description", "Optional label for the task (for tracking)"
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

        String task = stringArg(args, "task");
        if (task == null || task.isEmpty()) {
            return ToolResult.error("task is required");
        }

        String label = stringArg(args, "label");
        if (label == null) {
            label = "";
        }
        String currentChannel = originChannel.get();
        String currentChatId = originChatId.get();

        String taskId = "subagent-" + nextId.getAndIncrement();
        SubagentTask subagentTask = new SubagentTask(
            taskId,
            task,
            label,
            currentChannel,
            currentChatId,
            requestContext.child()
        );
        tasks.put(taskId, subagentTask);

        // Start async execution
        executor.submit(() -> executeTask(subagentTask));

        String message = label.isEmpty()
            ? String.format("Spawned subagent for task: %s", task)
            : String.format("Spawned subagent '%s' for task: %s", label, task);

        return ToolResult.async(message).withMetadata(Map.of("task_id", taskId));
    }

    private void executeTask(SubagentTask task) {
        ToolResult completionResult;
        try {
            task.status = "running";
            updateSubagentToolContexts(task.originChannel, task.originChatId);

            // Build messages for subagent
            List<Message> messages = new ArrayList<>();
            messages.add(new Message(
                "system",
                "You are a subagent. Complete the given task independently and report the result. Use tools as needed."
            ));
            messages.add(new Message("user", task.task));

            ToolLoopRunner.Result result = ToolLoopRunner.run(
                provider, tools, messages, DEFAULT_MAX_ITERATIONS,
                task.originChannel, task.originChatId, task.context
            );
            task.result = result.content();
            task.status = "completed";

            String forUser = buildCompletionMessage(task, false);
            String forLLM = "Subagent " + task.id + " completed (" + labelOrDefault(task.label) + "): "
                + truncate(task.result, 4000);
            completionResult = ToolResult.rich(forLLM, forUser).withMetadata(Map.of(
                "task_id", task.id,
                "status", task.status,
                "label", task.label == null ? "" : task.label
            ));
            log.info("Subagent {} completed: {}", task.id, task.label);
        } catch (Exception e) {
            String detail = e.getMessage() != null && !e.getMessage().isBlank()
                ? e.getMessage()
                : e.getClass().getSimpleName();
            task.status = "failed";
            task.result = "Error: " + detail;
            String forUser = buildCompletionMessage(task, true);
            completionResult = new ToolResult(
                "Subagent " + task.id + " failed (" + labelOrDefault(task.label) + "): " + task.result,
                forUser,
                false,
                true,
                false,
                e,
                Map.of(
                    "task_id", task.id,
                    "status", task.status,
                    "label", task.label == null ? "" : task.label
                )
            );
            log.error("Subagent {} failed: {}", task.id, detail);
            log.debug("Subagent {} failure details", task.id, e);
        }

        CompletionCallback callback = completionCallback;
        if (callback != null) {
            try {
                callback.onComplete(task, completionResult);
            } catch (Exception e) {
                String detail = e.getMessage() != null && !e.getMessage().isBlank()
                    ? e.getMessage()
                    : e.getClass().getSimpleName();
                log.error("Subagent completion callback failed for {}: {}", task.id, detail);
                log.debug("Subagent completion callback failure details for {}", task.id, e);
            }
        }
    }

    /**
     * Get status of a subagent task
     */
    public SubagentTask getTask(String taskId) {
        return tasks.get(taskId);
    }

    /**
     * Get all tasks
     */
    public List<SubagentTask> getAllTasks() {
        return new ArrayList<>(tasks.values());
    }

    public void setMessageSendCallback(MessageTool.SendCallback callback) {
        Tool tool = tools.getTool("message");
        if (tool instanceof MessageTool messageTool) {
            messageTool.setSendCallback(callback);
        }
    }

    public void setCompletionCallback(CompletionCallback callback) {
        this.completionCallback = callback;
    }

    public void shutdown() {
        for (SubagentTask task : tasks.values()) {
            if (task.context != null) {
                task.context.cancel("spawn tool shutdown");
            }
        }
        executor.shutdownNow();
    }

    /**
     * Represents a subagent task
     */
    public static class SubagentTask {
        public final String id;
        public final String task;
        public final String label;
        public final String originChannel;
        public final String originChatId;
        public final ExecutionContext context;
        public volatile String status; // "pending", "running", "completed", "failed"
        public volatile String result;
        public final long created;

        public SubagentTask(
            String id,
            String task,
            String label,
            String originChannel,
            String originChatId,
            ExecutionContext context
        ) {
            this.id = id;
            this.task = task;
            this.label = label;
            this.originChannel = originChannel;
            this.originChatId = originChatId;
            this.context = context;
            this.status = "pending";
            this.result = null;
            this.created = System.currentTimeMillis();
        }
    }

    private void updateSubagentToolContexts(String channel, String chatId) {
        Tool messageTool = tools.getTool("message");
        if (messageTool instanceof ContextualTool contextual) {
            contextual.setContext(channel, chatId);
        }
    }

    private String buildCompletionMessage(SubagentTask task, boolean failed) {
        String status = failed ? "failed" : "completed";
        String prefix = "Subagent '" + labelOrDefault(task.label) + "' " + status + ".";
        if (task.result == null || task.result.isBlank()) {
            return prefix;
        }
        return prefix + "\n\n" + truncate(task.result, 2000);
    }

    private String labelOrDefault(String label) {
        return (label == null || label.isBlank()) ? "unnamed" : label;
    }

    private String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value == null ? "" : value;
        }
        return value.substring(0, maxLen) + "...";
    }

    private static String stringArg(Map<String, Object> args, String key) {
        if (args == null) {
            return null;
        }

        Object value = args.get(key);
        return value instanceof String ? (String) value : null;
    }
}
