package com.jclaw.tools;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.Map;

/**
 * Structured result from tool execution with rich semantics.
 * <p>
 * Matches Go's picoclaw/pkg/tools/result.go architecture with:
 * - Separate content for LLM vs user
 * - Silent operations (no user spam)
 * - Async/background task support
 * - Error object preservation
 * <p>
 * Design patterns:
 * - ForLLM: Technical/verbose content for LLM context (required)
 * - ForUser: User-friendly summary shown immediately (optional)
 * - Silent: Suppress all user messages (e.g., file I/O)
 * - Async: Background operation, will complete later
 * - Error: Underlying exception for logging (not serialized)
 */
public record ToolResult(
    String forLLM,        // Required: Content for LLM context
    String forUser,       // Optional: Content shown to user immediately
    boolean silent,       // Suppress user messages
    boolean isError,      // Error indicator
    boolean async,        // Background operation
    @JsonIgnore
    Throwable error,      // Underlying exception (not serialized)
    Map<String, Object> metadata  // Additional context
) {

    /**
     * Compact constructor for validation and defaults
     */
    public ToolResult {
        if (forLLM == null) {
            forLLM = "";
        }
        if (forUser == null) {
            forUser = "";
        }
        if (metadata == null) {
            metadata = Map.of();
        }
    }

    /**
     * Basic success result with content for LLM.
     * No immediate user feedback.
     * <p>
     * Use when:
     * - User doesn't need immediate notification
     * - LLM will synthesize response
     * <p>
     * Example:
     * <pre>
     * return ToolResult.success("File contents: " + data);
     * </pre>
     */
    public static ToolResult success(String forLLM) {
        return new ToolResult(forLLM, "", false, false, false, null, Map.of());
    }

    /**
     * Silent result - content only for LLM, no user message.
     * <p>
     * Use for operations that should not spam the user:
     * - File reads/writes
     * - State updates
     * - Background operations
     * - Internal bookkeeping
     * <p>
     * Example:
     * <pre>
     * return ToolResult.silent("Config file saved to " + path);
     * </pre>
     */
    public static ToolResult silent(String forLLM) {
        return new ToolResult(forLLM, "", true, false, false, null, Map.of());
    }

    /**
     * Async result - background operation that will complete later.
     * <p>
     * Use for long-running operations:
     * - Subagent spawns
     * - Background processing
     * - External API calls with callbacks
     * <p>
     * Example:
     * <pre>
     * return ToolResult.async("Subagent spawned, task ID: " + taskId);
     * </pre>
     */
    public static ToolResult async(String forLLM) {
        return new ToolResult(forLLM, "", false, false, true, null, Map.of());
    }

    /**
     * Error result with message.
     * <p>
     * Example:
     * <pre>
     * return ToolResult.error("Failed to connect to database");
     * </pre>
     */
    public static ToolResult error(String message) {
        return new ToolResult(message, "", false, true, false, null, Map.of());
    }

    /**
     * Error result with underlying exception.
     * Preserves exception for logging while showing message to user/LLM.
     * <p>
     * Example:
     * <pre>
     * try {
     *     // ...
     * } catch (IOException e) {
     *     return ToolResult.error("Failed to read file", e);
     * }
     * </pre>
     */
    public static ToolResult error(String message, Throwable cause) {
        return new ToolResult(message, "", false, true, false, cause, Map.of());
    }

    /**
     * User result - same content for both LLM and user.
     * User sees content immediately, LLM gets it as context.
     * <p>
     * Use when user needs to see the result directly:
     * - Command execution output
     * - Web fetch results
     * - Query results
     * - Search summaries
     * <p>
     * Example:
     * <pre>
     * return ToolResult.user("Command output:\n" + stdout);
     * </pre>
     */
    public static ToolResult user(String content) {
        return new ToolResult(content, content, false, false, false, null, Map.of());
    }

    /**
     * Rich result with separate LLM and user content.
     * User sees friendly summary immediately, LLM gets detailed context.
     * <p>
     * Use when user needs summary but LLM needs full details:
     * - Web search: user sees "Found 5 results", LLM gets full JSON
     * - File analysis: user sees "10 files", LLM gets file list
     * - Error details: user sees "Failed", LLM gets stack trace
     * <p>
     * Example:
     * <pre>
     * return ToolResult.rich(
     *     "Full search results: " + jsonData,           // LLM context
     *     "Found 5 results:\n- Item 1\n- Item 2..."    // User summary
     * );
     * </pre>
     */
    public static ToolResult rich(String forLLM, String forUser) {
        return new ToolResult(forLLM, forUser, false, false, false, null, Map.of());
    }

    /**
     * Add metadata for additional context.
     * Metadata can include:
     * - File paths, URLs
     * - Timing information
     * - Attachment references
     * - Custom tool-specific data
     */
    public ToolResult withMetadata(Map<String, Object> meta) {
        return new ToolResult(forLLM, forUser, silent, isError, async, error, meta);
    }

    /**
     * Add underlying error/exception.
     * The error is preserved for logging but not serialized to JSON.
     */
    public ToolResult withError(Throwable cause) {
        return new ToolResult(forLLM, forUser, silent, isError, async, cause, metadata);
    }

    /**
     * Check if this result should send immediate user feedback.
     * Returns true if:
     * - Not silent
     * - Has forUser content
     */
    public boolean shouldNotifyUser() {
        return !silent && !forUser.isEmpty();
    }

    /**
     * Get content for LLM with error fallback.
     * If forLLM is empty but error exists, uses error message.
     */
    public String getContentForLLM() {
        if (!forLLM.isEmpty()) {
            return forLLM;
        }
        if (error != null) {
            return error.getMessage() != null ? error.getMessage() : error.toString();
        }
        return "";
    }
}
