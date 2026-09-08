// src/main/java/com/jclaw/tools/Tool.java
package com.jclaw.tools;

import com.jclaw.runtime.ExecutionContext;
import java.util.Map;

/**
 * Base interface for all tools that can be used by the agent.
 * Tools are function-like capabilities (file I/O, web search, shell exec, etc.)
 */
public interface Tool {
    /**
     * Unique tool name (e.g., "read_file", "web_search")
     */
    String name();

    /**
     * Human-readable description of what the tool does
     */
    String description();

    /**
     * JSON Schema for tool parameters
     */
    Map<String, Object> parameters();

    /**
     * Execute the tool with given arguments
     */
    ToolResult execute(Map<String, Object> args);

    /**
     * Execute the tool with cancellation/deadline context.
     * Default implementation preserves backward compatibility.
     */
    default ToolResult execute(Map<String, Object> args, ExecutionContext context) {
        if (context != null) {
            context.throwIfCancelled();
        }
        return execute(args);
    }

    /** Explicitly configured read roots, used only by root-validated skill loading. */
    default java.util.List<java.nio.file.Path> additionalReadRoots() { return java.util.List.of(); }

    /** Canonical local paths accessed by this invocation, checked before execution. */
    default java.util.List<java.nio.file.Path> filesystemTargets(Map<String, Object> args) throws java.io.IOException {
        return java.util.List.of();
    }

    /**
     * Hook for optional resource cleanup when loop exits.
     */
    default void shutdown() {}
}
