package com.jclaw.channels;

import com.jclaw.bus.OutboundMessage;
import com.jclaw.runtime.ExecutionContext;

/**
 * Interface for all communication channels
 */
public interface Channel {
    /**
     * Get the channel name (e.g., "telegram", "discord", "cli")
     */
    String getName();

    /**
     * Start the channel
     */
    void start() throws Exception;

    /**
     * Start the channel with cooperative cancellation/deadline context.
     */
    default void start(ExecutionContext context) throws Exception {
        if (context != null) {
            context.throwIfCancelled();
        }
        start();
    }

    /**
     * Stop the channel
     */
    void stop();

    /**
     * Stop the channel with cooperative cancellation/deadline context.
     */
    default void stop(ExecutionContext context) {
        stop();
    }

    /**
     * Send an outbound message to this channel
     */
    void send(OutboundMessage message) throws Exception;

    /**
     * Check if channel is running
     */
    boolean isRunning();
}
