package com.jclaw.bus;

import java.util.List;
import java.util.Map;

/**
 * Message from a channel (Telegram, Discord, etc.) to the agent
 */
public record InboundMessage(
    String channel,
    String senderId,
    String chatId,
    String content,
    Map<String, Object> metadata,
    String sessionKey,
    List<String> media,
    String requestId
) {
    public InboundMessage(
        String channel,
        String senderId,
        String chatId,
        String content,
        Map<String, Object> metadata,
        String sessionKey,
        List<String> media
    ) {
        this(channel, senderId, chatId, content, metadata, sessionKey, media, null);
    }
}
