// src/main/java/com/jclaw/tools/ToolResult.java
package com.jclaw.tools;

/**
 * Result of a tool execution
 */
public record ToolResult(
    boolean isSuccess,
    String content,
    ResultType type
) {
    public enum ResultType {
        SUCCESS,
        ERROR,
        SILENT  // For heartbeat/background tasks that don't need user-visible output
    }

    public static ToolResult success(String content) {
        return new ToolResult(true, content, ResultType.SUCCESS);
    }

    public static ToolResult error(String message) {
        return new ToolResult(false, "[ERROR] " + message, ResultType.ERROR);
    }

    public static ToolResult silent(String content) {
        return new ToolResult(true, content, ResultType.SILENT);
    }
}
