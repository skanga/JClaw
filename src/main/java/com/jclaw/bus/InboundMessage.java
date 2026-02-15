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
    List<String> media,
    String sessionKey,
    Map<String, String> metadata
) {}
