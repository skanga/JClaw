package com.jclaw.channels;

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
     * Stop the channel
     */
    void stop();

    /**
     * Check if channel is running
     */
    boolean isRunning();
}
