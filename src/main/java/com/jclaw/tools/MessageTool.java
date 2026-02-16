package com.jclaw.tools;

import java.util.Map;

/**
 * Send message to a target channel/chat.
 */
public class MessageTool implements Tool, ContextualTool {

    @FunctionalInterface
    public interface SendCallback {
        void send(String channel, String chatId, String content) throws Exception;
    }

    private volatile SendCallback callback;
    private final ThreadLocal<String> defaultChannel = ThreadLocal.withInitial(() -> "");
    private final ThreadLocal<String> defaultChatId = ThreadLocal.withInitial(() -> "");
    private final ThreadLocal<Boolean> sentInRound = ThreadLocal.withInitial(() -> false);

    @Override
    public String name() {
        return "message";
    }

    @Override
    public String description() {
        return "Send a message to user on a channel/chat. Useful for explicit user notifications.";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of(
                "content", Map.of(
                    "type", "string",
                    "description", "Message content to send"
                ),
                "channel", Map.of(
                    "type", "string",
                    "description", "Optional target channel"
                ),
                "chat_id", Map.of(
                    "type", "string",
                    "description", "Optional target chat id"
                )
            ),
            "required", new String[]{"content"}
        );
    }

    @Override
    public void setContext(String channel, String chatId) {
        defaultChannel.set(channel == null ? "" : channel);
        defaultChatId.set(chatId == null ? "" : chatId);
        sentInRound.set(false);
    }

    public void setSendCallback(SendCallback callback) {
        this.callback = callback;
    }

    public boolean hasSentInRound() {
        return sentInRound.get();
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        String content = asString(args.get("content"));
        if (!hasText(content)) {
            return ToolResult.error("content is required");
        }

        String channel = asString(args.get("channel"));
        String chatId = asString(args.get("chat_id"));
        if (!hasText(channel)) {
            channel = defaultChannel.get();
        }
        if (!hasText(chatId)) {
            chatId = defaultChatId.get();
        }

        if (!hasText(channel) || !hasText(chatId)) {
            return ToolResult.error("No target channel/chat specified");
        }

        if (callback == null) {
            return ToolResult.error("Message sending not configured");
        }

        try {
            callback.send(channel, chatId, content);
            sentInRound.set(true);
            return ToolResult.silent("Message sent to " + channel + ":" + chatId);
        } catch (Exception e) {
            return ToolResult.error("sending message: " + e.getMessage(), e);
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString();
    }
}
