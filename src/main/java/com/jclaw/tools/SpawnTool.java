package com.jclaw.tools;

import com.jclaw.providers.LLMProvider;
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
public class SpawnTool implements Tool {
    private static final Logger log = LoggerFactory.getLogger(SpawnTool.class);

    private final LLMProvider provider;
    private final ToolRegistry tools;
    private final ExecutorService executor;
    private final ConcurrentHashMap<String, SubagentTask> tasks;
    private final AtomicInteger nextId;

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
    public ToolResult execute(Map<String, Object> args) {
        String task = (String) args.get("task");
        if (task == null || task.isEmpty()) {
            return ToolResult.error("task is required");
        }

        String label = (String) args.getOrDefault("label", "");

        String taskId = "subagent-" + nextId.getAndIncrement();
        SubagentTask subagentTask = new SubagentTask(taskId, task, label);
        tasks.put(taskId, subagentTask);

        // Start async execution
        executor.submit(() -> executeTask(subagentTask));

        String message = label.isEmpty()
            ? String.format("Spawned subagent for task: %s", task)
            : String.format("Spawned subagent '%s' for task: %s", label, task);

        return ToolResult.success(message);
    }

    private void executeTask(SubagentTask task) {
        try {
            task.status = "running";

            // Build messages for subagent
            List<Message> messages = new ArrayList<>();
            messages.add(new Message(
                "system",
                "You are a subagent. Complete the given task independently and report the result. Use tools as needed."
            ));
            messages.add(new Message("user", task.task));

            // Execute with LLM
            LLMProvider.LLMResponse response = provider.generate(
                messages,
                tools.getAllTools().stream().toList()
            );

            task.result = response.content();
            task.status = "completed";

            log.info("Subagent {} completed: {}", task.id, task.label);
        } catch (Exception e) {
            task.status = "failed";
            task.result = "Error: " + e.getMessage();
            log.error("Subagent {} failed", task.id, e);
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

    public void shutdown() {
        executor.shutdownNow();
    }

    /**
     * Represents a subagent task
     */
    public static class SubagentTask {
        public final String id;
        public final String task;
        public final String label;
        public volatile String status; // "pending", "running", "completed", "failed"
        public volatile String result;
        public final long created;

        public SubagentTask(String id, String task, String label) {
            this.id = id;
            this.task = task;
            this.label = label;
            this.status = "pending";
            this.result = null;
            this.created = System.currentTimeMillis();
        }
    }
}
