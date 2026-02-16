package com.jclaw.tools;

import com.jclaw.cron.CronJob;
import com.jclaw.cron.CronService;

import java.util.List;
import java.util.Map;

/**
 * Tool for scheduling and managing cron jobs from the agent loop.
 */
public class CronTool implements Tool, ContextualTool {
    private final CronService cronService;
    private final ThreadLocal<String> channel = ThreadLocal.withInitial(() -> "");
    private final ThreadLocal<String> chatId = ThreadLocal.withInitial(() -> "");

    public CronTool(CronService cronService) {
        this.cronService = cronService;
    }

    @Override
    public String name() {
        return "cron";
    }

    @Override
    public String description() {
        return "Schedule reminders or tasks. Use add/list/remove/enable/disable actions.";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of(
                "action", Map.of(
                    "type", "string",
                    "enum", List.of("add", "list", "remove", "enable", "disable"),
                    "description", "Management action"
                ),
                "message", Map.of(
                    "type", "string",
                    "description", "Task/reminder message"
                ),
                "command", Map.of(
                    "type", "string",
                    "description", "Optional shell command to run when triggered"
                ),
                "at_seconds", Map.of(
                    "type", "integer",
                    "description", "Run once after N seconds"
                ),
                "every_seconds", Map.of(
                    "type", "integer",
                    "description", "Run every N seconds"
                ),
                "cron_expr", Map.of(
                    "type", "string",
                    "description", "Cron expression for recurring schedules"
                ),
                "job_id", Map.of(
                    "type", "string",
                    "description", "Job id for remove/enable/disable"
                ),
                "deliver", Map.of(
                    "type", "boolean",
                    "description", "Send payload directly to channel"
                )
            ),
            "required", new String[]{"action"}
        );
    }

    @Override
    public void setContext(String channel, String chatId) {
        this.channel.set(channel == null ? "" : channel);
        this.chatId.set(chatId == null ? "" : chatId);
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        if (cronService == null) {
            return ToolResult.error("Cron service not configured");
        }

        String action = asString(args.get("action"));
        if (!hasText(action)) {
            return ToolResult.error("action is required");
        }

        return switch (action) {
            case "add" -> addJob(args);
            case "list" -> listJobs();
            case "remove" -> removeJob(args);
            case "enable" -> setEnabled(args, true);
            case "disable" -> setEnabled(args, false);
            default -> ToolResult.error("unknown action: " + action);
        };
    }

    private ToolResult addJob(Map<String, Object> args) {
        String currentChannel = channel.get();
        String currentChatId = chatId.get();
        if (!hasText(currentChannel) || !hasText(currentChatId)) {
            return ToolResult.error("no session context (channel/chat_id not set)");
        }

        String message = asString(args.get("message"));
        String command = asString(args.get("command"));
        if (!hasText(message) && !hasText(command)) {
            return ToolResult.error("message or command is required for add");
        }

        Integer atSeconds = asInt(args.get("at_seconds"));
        Integer everySeconds = asInt(args.get("every_seconds"));
        String cronExpr = asString(args.get("cron_expr"));
        if (atSeconds == null && everySeconds == null && !hasText(cronExpr)) {
            return ToolResult.error("one of at_seconds, every_seconds, or cron_expr is required");
        }

        // Match Go semantics: prefer at_seconds, then every_seconds, then cron_expr.
        if (atSeconds != null) {
            everySeconds = null;
            cronExpr = null;
        } else if (everySeconds != null) {
            cronExpr = null;
        }

        boolean deliver = asBoolean(args.get("deliver"), true);
        if (hasText(command)) {
            deliver = false;
        }

        String previewSource = hasText(message) ? message : command;
        String name = truncate(previewSource, 30);
        boolean deleteAfterRun = atSeconds != null;

        CronJob job = cronService.addJob(
            name,
            message,
            command,
            deliver,
            currentChannel,
            currentChatId,
            atSeconds,
            everySeconds,
            cronExpr,
            deleteAfterRun
        );

        return ToolResult.silent("Cron job added: " + job.name() + " (id: " + job.id() + ")");
    }

    private ToolResult listJobs() {
        List<CronJob> jobs = cronService.listJobs();
        if (jobs.isEmpty()) {
            return ToolResult.silent("No scheduled jobs");
        }

        StringBuilder result = new StringBuilder("Scheduled jobs:\n");
        for (CronJob job : jobs) {
            result.append("- ")
                .append(job.name())
                .append(" (id: ")
                .append(job.id())
                .append(", ")
                .append(scheduleSummary(job))
                .append(")\n");
        }
        return ToolResult.silent(result.toString().trim());
    }

    private ToolResult removeJob(Map<String, Object> args) {
        String jobId = asString(args.get("job_id"));
        if (!hasText(jobId)) {
            return ToolResult.error("job_id is required for remove");
        }
        if (!cronService.removeJob(jobId)) {
            return ToolResult.error("Job " + jobId + " not found");
        }
        return ToolResult.silent("Cron job removed: " + jobId);
    }

    private ToolResult setEnabled(Map<String, Object> args, boolean enabled) {
        String jobId = asString(args.get("job_id"));
        if (!hasText(jobId)) {
            return ToolResult.error("job_id is required");
        }
        if (!cronService.setJobEnabled(jobId, enabled)) {
            return ToolResult.error("Job " + jobId + " not found");
        }
        return ToolResult.silent("Cron job " + (enabled ? "enabled: " : "disabled: ") + jobId);
    }

    private String scheduleSummary(CronJob job) {
        if (job == null || job.schedule() == null) {
            return "unknown";
        }
        return switch (job.schedule().kind()) {
            case "at" -> "one-time";
            case "every" -> {
                Long everyMs = job.schedule().everyMs();
                yield everyMs != null ? "every " + (everyMs / 1000) + "s" : "every";
            }
            case "cron" -> hasText(job.schedule().expr()) ? job.schedule().expr() : "cron";
            default -> "unknown";
        };
    }

    private Integer asInt(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private boolean asBoolean(Object value, boolean defaultValue) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof String text && !text.isBlank()) {
            return Boolean.parseBoolean(text.trim());
        }
        return defaultValue;
    }

    private String asString(Object value) {
        return value == null ? null : value.toString();
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private String truncate(String value, int maxLen) {
        if (!hasText(value) || value.length() <= maxLen) {
            return hasText(value) ? value : "cron-job";
        }
        return value.substring(0, maxLen);
    }
}
