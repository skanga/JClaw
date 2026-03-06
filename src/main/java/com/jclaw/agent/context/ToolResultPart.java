package com.jclaw.agent.context;

/**
 * The result of a tool execution. Trust depends on which tool produced it
 * (e.g. web_fetch results are less trusted than local file reads).
 * <p>
 * <b>Current usage:</b> This record is used for future per-tool trust scoring of historical
 * tool results loaded from persisted session history. Tool results in the active request
 * loop are never filtered (to preserve LLM tool-call/result contracts); historical messages
 * with role {@code "tool"} are currently wrapped as {@link HistoryMessagePart} (which applies
 * time-based decay trust) rather than {@code ToolResultPart}. Per-tool trust scoring for
 * historical tool results is planned for a future iteration.
 */
public record ToolResultPart(String toolName, String toolCallId, String content, double trust) implements ContextPart {
    public ToolResultPart {
        if (trust < 0.0 || trust > 1.0) {
            throw new IllegalArgumentException("trust must be in [0.0, 1.0], got: " + trust);
        }
    }

    @Override
    public String provenance() { return "tool_result:" + toolName; }

    @Override
    public String category() { return "tool_result"; }
}
