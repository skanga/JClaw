// src/main/java/com/jclaw/tools/ToolRegistry.java
package com.jclaw.tools;

import com.jclaw.runtime.ExecutionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import static com.jclaw.util.TextUtils.hasText;

/**
 * Registry for managing available tools.
 */
public class ToolRegistry {
    private static final Logger log = LoggerFactory.getLogger(ToolRegistry.class);

    private final Map<String, Tool> tools = new ConcurrentHashMap<>();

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
     * Matches Go's ToolRegistry.ExecuteWithContext behavior.
     */
    public ToolResult executeWithContext(
        String name,
        Map<String, Object> args,
        String channel,
        String chatId,
        ExecutionContext context
    ) {
        log.info("Tool execution started: tool={} args={}", name, truncateArgs(args));

        Tool tool = tools.get(name);
        if (tool == null) {
            log.error("Tool not found: {}", name);
            return ToolResult.error("tool \"" + name + "\" not found");
        }

        if (tool instanceof ContextualTool contextualTool
            && hasText(channel) && hasText(chatId)) {
            contextualTool.setContext(channel, chatId);
        }

        long start = System.currentTimeMillis();
        ToolResult result;
        try {
            ExecutionContext effectiveContext = context == null ? ExecutionContext.none() : context;
            result = tool.execute(args == null ? Map.of() : args, effectiveContext);
        } catch (Exception e) {
            long duration = System.currentTimeMillis() - start;
            log.error("Tool execution failed: tool={} duration={}ms error={}", name, duration, e.getMessage());
            return ToolResult.error("Tool execution failed: " + e.getMessage(), e);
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

    private static String truncateArgs(Map<String, Object> args) {
        if (args == null || args.isEmpty()) {
            return "{}";
        }
        String str = args.toString();
        return str.length() <= 100 ? str : str.substring(0, 100) + "...";
    }
}
