// src/main/java/com/jclaw/tools/ToolRegistry.java
package com.jclaw.tools;

import com.jclaw.runtime.ExecutionContext;
import com.jclaw.security.ActionDecision;
import com.jclaw.security.ActionPolicyEngine;
import com.jclaw.util.AuditLogger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import static com.jclaw.util.TextUtils.hasText;

/**
 * Registry for managing available tools.
 */
public class ToolRegistry {
    private static final Logger log = LoggerFactory.getLogger(ToolRegistry.class);
    private static final int MAX_LOGGED_ARGS_LENGTH = 500;
    private static final int MAX_LOGGED_VALUE_LENGTH = 200;
    private static final String REDACTED_VALUE = "[REDACTED]";
    private static final Set<String> SENSITIVE_ARGUMENT_KEYS = Set.of(
        "apikey",
        "apikeys",
        "api-key",
        "api_key",
        "password",
        "token",
        "secret",
        "authorization",
        "bearer"
    );
    private static final Map<String, String> TOOL_CAPABILITIES = buildToolCapabilities();

    private final Map<String, Tool> tools = new ConcurrentHashMap<>();
    private final AuditLogger auditLogger;
    private final ActionPolicyEngine policyEngine;

    public ToolRegistry() {
        this(null, null);
    }

    public ToolRegistry(AuditLogger auditLogger) {
        this(auditLogger, null);
    }

    public ToolRegistry(AuditLogger auditLogger, ActionPolicyEngine policyEngine) {
        this.auditLogger = auditLogger;
        this.policyEngine = policyEngine;
    }

    public void register(Tool tool) {
        tools.put(tool.name(), tool);
    }

    public boolean hasTool(String name) {
        return tools.containsKey(name);
    }

    public Tool getTool(String name) {
        return tools.get(name);
    }

    public Collection<Tool> getAllTools() {
        return tools.values();
    }

    public int count() {
        return tools.size();
    }

    /**
     * Execute a tool with full context injection, timing, and logging.
     * Automatically injects channel/chatId on ContextualTool implementations.
     */
    public ToolResult executeWithContext(
        String name,
        Map<String, Object> args,
        String channel,
        String chatId,
        ExecutionContext context
    ) {
        return executeWithContext(name, args, channel, chatId, null, null, null, null, context);
    }

    /**
     * Execute a tool with full context and audit metadata.
     */
    public ToolResult executeWithContext(
        String name,
        Map<String, Object> args,
        String channel,
        String chatId,
        String sessionKey,
        String callId,
        ExecutionContext context
    ) {
        return executeWithContext(name, args, channel, chatId, sessionKey, callId, null, null, context);
    }

    public ToolResult executeWithContext(
        String name,
        Map<String, Object> args,
        String channel,
        String chatId,
        String sessionKey,
        String callId,
        Set<String> allowedCapabilities,
        ExecutionContext context
    ) {
        return executeWithContext(name, args, channel, chatId, sessionKey, callId, allowedCapabilities, null, context);
    }

    public ToolResult executeWithContext(
        String name,
        Map<String, Object> args,
        String channel,
        String chatId,
        String sessionKey,
        String callId,
        Set<String> allowedCapabilities,
        String activeSkill,
        ExecutionContext context
    ) {
        ExecutionContext execution = (context == null ? ExecutionContext.none() : context)
            .ensureRequest().withCapabilities(allowedCapabilities, activeSkill);
        allowedCapabilities = execution.capabilities();
        activeSkill = execution.activeSkill();
        log.info("Tool execution started: tool={} args={}", name, sanitizeArgsForLog(args));

        long start = System.currentTimeMillis();
        ToolResult result = null;
        Exception error = null;
        Tool tool = tools.get(name);
        if (tool == null) {
            log.error("Tool not found: {}", name);
            result = ToolResult.error("tool \"" + name + "\" not found");
            persistAudit(sessionKey, name, callId, args, duration(start), false, result.forLLM(), "tool_missing", activeSkill);
            return result;
        }

        if (allowedCapabilities != null) {
            String requiredCapability = TOOL_CAPABILITIES.get(name);
            boolean scheduledShell = "cron".equals(name) && args != null && "add".equals(args.get("action"))
                && args.get("command") instanceof String command && !command.isBlank();
            if (scheduledShell && !allowedCapabilities.contains("shell")) requiredCapability = "shell";
            if (requiredCapability != null && !allowedCapabilities.contains(requiredCapability)) {
                result = ToolResult.error(
                    "Tool blocked by active skill capabilities: " + name + " requires capability '" + requiredCapability + "'"
                );
                persistAudit(sessionKey, name, callId, args, duration(start), false, result.forLLM(), "capability_denied", activeSkill);
                return result;
            }
        }

        if (policyEngine != null) {
            ActionPolicyEngine.Evaluation evaluation;
            try {
                evaluation = new ActionPolicyEngine.Evaluation(ActionDecision.ALLOW, "paths allowed");
                for (java.nio.file.Path path : tool.filesystemTargets(args == null ? Map.of() : args)) {
                    evaluation = policyEngine.evaluatePath(path, tool.additionalReadRoots());
                    if (evaluation.decision() == ActionDecision.DENY) break;
                }
                if (evaluation.decision() != ActionDecision.DENY) {
                    boolean scheduledShell = "cron".equals(name) && args != null && "add".equals(args.get("action"))
                        && args.get("command") instanceof String command && !command.isBlank();
                    evaluation = scheduledShell
                        ? policyEngine.evaluateWithBudget("exec", args, null)
                        : policyEngine.evaluateWithBudget(name, args == null ? Map.of() : args, execution.actionBudget());
                }
            } catch (Exception e) {
                evaluation = new ActionPolicyEngine.Evaluation(ActionDecision.DENY, "filesystem authorization failed: " + e.getMessage());
            }
            if (evaluation.decision() == ActionDecision.DENY) {
                result = ToolResult.error("Tool blocked by policy: " + evaluation.reason());
                persistAudit(sessionKey, name, callId, args, duration(start), false, result.forLLM(), "policy_denied", activeSkill);
                return result;
            }
            if (evaluation.decision() == ActionDecision.DRY_RUN) {
                result = ToolResult.success("Dry-run: skipped by policy (" + evaluation.reason() + ")").withMetadata(Map.of("dry_run", true));
                persistAudit(sessionKey, name, callId, args, duration(start), true, null, "dry_run", activeSkill);
                return result;
            }
        }

        // Contextual tools receive channel/chat routing when both values are provided.
        if (tool instanceof ContextualTool contextualTool
            && hasText(channel) && hasText(chatId)) {
            contextualTool.setContext(channel, chatId);
        }

        try {
            result = tool.execute(args == null ? Map.of() : args, execution);
        } catch (Exception e) {
            error = e;
            long duration = duration(start);
            log.error("Tool execution failed: tool={} duration={}ms error={}", name, duration, e.getMessage());
            result = ToolResult.error("Tool execution failed: " + e.getMessage(), e);
        } finally {
            long duration = duration(start);
            boolean success = result != null && !result.isError();
            String auditError = result != null && result.isError()
                ? (error != null && error.getMessage() != null ? error.getMessage() : result.forLLM())
                : null;
            persistAudit(sessionKey, name, callId, args, duration, success, auditError, auditEventType(name, success), activeSkill);
        }

        long duration = System.currentTimeMillis() - start;
        if (result.isError()) {
            log.error("Tool execution failed: tool={} duration={}ms error={}", name, duration, result.forLLM());
        } else if (result.async()) {
            log.info("Tool started (async): tool={} duration={}ms", name, duration);
        } else {
            log.info("Tool execution completed: tool={} duration={}ms result_length={}", name, duration, result.forLLM().length());
        }

        return result;
    }

    private void persistAudit(
        String sessionKey,
        String tool,
        String callId,
        Map<String, Object> args,
        long durationMs,
        boolean success,
        String error,
        String eventType,
        String activeSkill
    ) {
        if (auditLogger == null) {
            return;
        }

        String effectiveSessionKey = sessionKey == null || sessionKey.isBlank() ? "unknown" : sessionKey;
        String effectiveTool = tool == null ? "" : tool;
        String effectiveCallId = callId == null || callId.isBlank() ? "unknown" : callId;
        try {
            // Best effort audit logging must not interrupt tool execution flow.
            auditLogger.log(
                effectiveSessionKey,
                effectiveTool,
                effectiveCallId,
                args,
                durationMs,
                success,
                error,
                eventType,
                activeSkill
            );
        } catch (RuntimeException e) {
            log.warn("Failed to persist audit record for tool={}: {}", effectiveTool, e.getMessage());
            log.debug("Audit persistence failure for tool={}", effectiveTool, e);
        }
    }

    private static long duration(long start) {
        return System.currentTimeMillis() - start;
    }

    private static String auditEventType(String toolName, boolean success) {
        if ("use_skill".equals(toolName)) {
            return success ? "skill_activated" : "skill_activation_error";
        }
        if ("clear_skill".equals(toolName)) {
            return success ? "skill_cleared" : "skill_clear_error";
        }
        return success ? "tool_success" : "tool_error";
    }

    private static Map<String, String> buildToolCapabilities() {
        Map<String, String> mappings = new HashMap<>();
        mappings.put("read_file", "read");
        mappings.put("list_dir", "read");
        mappings.put("write_file", "write");
        mappings.put("append_file", "write");
        mappings.put("edit_file", "write");
        mappings.put("exec", "shell");
        mappings.put("web_search", "network");
        mappings.put("web_fetch", "network");
        mappings.put("message", "message");
        mappings.put("spawn", "subagent");
        mappings.put("subagent", "subagent");
        mappings.put("use_skill", "read");
        mappings.put("cron", "cron");
        mappings.put("transcribe_audio", "media");
        mappings.put("transcribe", "media");
        mappings.put("transcription", "media");
        return Map.copyOf(mappings);
    }

    /**
     * List all registered tool names.
     */
    public List<String> list() {
        List<String> names = new ArrayList<>(tools.keySet());
        Collections.sort(names);
        return names;
    }

    /**
     * Get human-readable tool summaries for system prompts.
     */
    public List<String> getSummaries() {
        List<String> summaries = new ArrayList<>(tools.size());
        for (String name : list()) {
            Tool tool = tools.get(name);
            if (tool != null) {
                summaries.add("- `" + name + "` - " + tool.description());
            }
        }
        return summaries;
    }

    private static String sanitizeArgsForLog(Map<String, Object> args) {
        if (args == null || args.isEmpty()) {
            return "{}";
        }
        Map<String, Object> sanitizedArgs = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : args.entrySet()) {
            String key = entry.getKey();
            if (key == null) {
                continue;
            }
            String normalizedKey = normalizeKey(key);
            if (SENSITIVE_ARGUMENT_KEYS.contains(normalizedKey)) {
                sanitizedArgs.put(key, REDACTED_VALUE);
            } else {
                sanitizedArgs.put(key, sanitizeForLog(entry.getValue()));
            }
        }

        return truncate(sanitizedArgs.toString(), MAX_LOGGED_ARGS_LENGTH);
    }

    private static Object sanitizeForLog(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sanitizedMap = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                Object key = entry.getKey();
                if (key == null) {
                    continue;
                }
                String rawKey = String.valueOf(key);
                String normalizedKey = normalizeKey(rawKey);
                if (SENSITIVE_ARGUMENT_KEYS.contains(normalizedKey)) {
                    sanitizedMap.put(rawKey, REDACTED_VALUE);
                } else {
                    sanitizedMap.put(rawKey, sanitizeForLog(entry.getValue()));
                }
            }
            return sanitizedMap;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(ToolRegistry::sanitizeForLog).toList();
        }
        if (value instanceof Object[] array) {
            return java.util.Arrays.stream(array).map(ToolRegistry::sanitizeForLog).toList();
        }
        if (value instanceof String valueText) {
            return truncate(valueText, MAX_LOGGED_VALUE_LENGTH);
        }
        return value;
    }

    private static String normalizeKey(String key) {
        return key
            .toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]+", "");
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength) + "...";
    }
}
