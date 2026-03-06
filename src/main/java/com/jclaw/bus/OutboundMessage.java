package com.jclaw.bus;

import java.util.Map;

/**
 * Message from the agent to a channel (Telegram, Discord, etc.)
 */
public record OutboundMessage(
    String channel,
    String chatId,
    String content,
    Map<String, Object> metadata,
    String requestId
) {
    public OutboundMessage(String channel, String chatId, String content, Map<String, Object> metadata) {
        this(channel, chatId, content, metadata, null);
    }
}
