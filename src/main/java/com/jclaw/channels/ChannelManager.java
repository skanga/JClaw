package com.jclaw.channels;

import com.jclaw.bus.MessageBus;
import com.jclaw.config.Config;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages multiple communication channels
 * Handles lifecycle (start/stop) and coordination
 */
public class ChannelManager {
    private static final Logger log = LoggerFactory.getLogger(ChannelManager.class);

    private final Config config;
    private final MessageBus messageBus;
    private final ConcurrentHashMap<String, Channel> channels;

    public ChannelManager(Config config, MessageBus messageBus) {
        this.config = config;
        this.messageBus = messageBus;
        this.channels = new ConcurrentHashMap<>();
    }

    /**
     * Initialize channels based on configuration
     */
    public void initializeChannels() {
        if (config.channels() == null) {
            log.info("No channels configured");
            return;
        }

        // Initialize Telegram if enabled
        if (config.channels().telegram() != null && config.channels().telegram().enabled()) {
            try {
                TelegramChannel telegram = new TelegramChannel(
                    config.channels().telegram(),
                    messageBus
                );
                channels.put("telegram", telegram);
                log.info("Telegram channel initialized");
            } catch (Exception e) {
                log.error("Failed to initialize Telegram channel", e);
            }
        }

        // Initialize Discord if enabled
        if (config.channels().discord() != null && config.channels().discord().enabled()) {
            try {
                DiscordChannel discord = new DiscordChannel(
                    config.channels().discord(),
                    messageBus
                );
                channels.put("discord", discord);
                log.info("Discord channel initialized");
            } catch (Exception e) {
                log.error("Failed to initialize Discord channel", e);
            }
        }

        // Future: Slack, WhatsApp, etc.
    }

    /**
     * Start all initialized channels
     */
    public void startAll() {
        channels.forEach((name, channel) -> {
            try {
                channel.start();
                log.info("Started channel: {}", name);
            } catch (Exception e) {
                log.error("Failed to start channel: {}", name, e);
            }
        });
    }

    /**
     * Stop all running channels
     */
    public void stopAll() {
        channels.forEach((name, channel) -> {
            try {
                channel.stop();
                log.info("Stopped channel: {}", name);
            } catch (Exception e) {
                log.error("Error stopping channel: {}", name, e);
            }
        });
    }

    /**
     * Get a specific channel by name
     */
    public Channel getChannel(String name) {
        return channels.get(name);
    }

    /**
     * Get all active channels
     */
    public List<Channel> getAllChannels() {
        return new ArrayList<>(channels.values());
    }

    /**
     * Get running channels count
     */
    public int getRunningCount() {
        return (int) channels.values().stream()
            .filter(Channel::isRunning)
            .count();
    }
}
