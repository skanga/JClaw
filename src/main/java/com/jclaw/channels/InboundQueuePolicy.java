package com.jclaw.channels;

import com.jclaw.bus.MessagePublishException;
import org.slf4j.Logger;

public final class InboundQueuePolicy {
    public static final String BUSY_MESSAGE = "JClaw is currently busy. Please retry your message.";
    public static final String DISCORD_BUSY_MESSAGE = "JClaw is currently busy. Please try again in a moment.";

    private InboundQueuePolicy() {
    }

    public static boolean shouldRejectOrPublish(Throwable error) {
        return error instanceof MessagePublishException;
    }

    public static String formatBusyMessage(String override) {
        return (override == null || override.isBlank()) ? BUSY_MESSAGE : override;
    }

    public static void notifyInboundQueueRejected(
        Logger log,
        String channel,
        String chatId,
        String message,
        BusyResponder responder
    ) {
        String busyMessage = formatBusyMessage(message);
        if (chatId == null || chatId.isBlank() || responder == null) {
            return;
        }

        if (log != null && channel != null && !channel.isBlank()) {
            log.warn(
                "Dropping {} message due to full queue: chatId={}, message='{}'",
                channel,
                chatId,
                busyMessage
            );
        }

        try {
            responder.sendBusyNotice();
        } catch (Exception e) {
            if (log != null) {
                log.debug("Failed to notify {} users about queue saturation: {}", channel, busyMessage, e);
            }
        }
    }

    @FunctionalInterface
    public interface BusyResponder {
        void sendBusyNotice() throws Exception;
    }
}
