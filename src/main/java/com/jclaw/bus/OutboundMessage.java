package com.jclaw.bus;

/**
 * Message from the agent to a channel (Telegram, Discord, etc.)
 */
public record OutboundMessage(
    String channel,
    String chatId,
    String content
) {}
