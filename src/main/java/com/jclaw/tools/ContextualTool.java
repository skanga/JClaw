package com.jclaw.tools;

/**
 * Tool interface for tools that require per-request channel/chat context.
 */
public interface ContextualTool {
    void setContext(String channel, String chatId);
}
