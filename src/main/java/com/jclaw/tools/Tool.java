// src/main/java/com/jclaw/tools/Tool.java
package com.jclaw.tools;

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
}
