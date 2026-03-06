package com.jclaw.channels;

import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.util.TextUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CancellationException;
import org.slf4j.MDC;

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
        List<String> failures = new ArrayList<>();
        Map<String, Channel> initializedChannels = new LinkedHashMap<>();

        if (config.channels() == null) {
            log.info("No channels configured");
            return;
        }

        var channelsConfig = config.channels();
        initializeConfiguredChannel(
            "telegram",
            channelsConfig.telegram() != null && channelsConfig.telegram().enabled(),
            channelsConfig.telegram() != null && TextUtils.hasText(channelsConfig.telegram().token()),
            "telegram=token is required when channel is enabled",
            () -> new TelegramChannel(channelsConfig.telegram(), messageBus),
            failures,
            initializedChannels
        );

        initializeConfiguredChannel(
            "discord",
            channelsConfig.discord() != null && channelsConfig.discord().enabled(),
            channelsConfig.discord() != null && TextUtils.hasText(channelsConfig.discord().token()),
            "discord=token is required when channel is enabled",
            () -> new DiscordChannel(channelsConfig.discord(), messageBus),
            failures,
            initializedChannels
        );

        initializeConfiguredChannel(
            "slack",
            channelsConfig.slack() != null && channelsConfig.slack().enabled(),
            channelsConfig.slack() != null
                && TextUtils.hasText(channelsConfig.slack().botToken())
                && TextUtils.hasText(channelsConfig.slack().appToken()),
            "slack=bot_token and app_token are required when channel is enabled",
            () -> new SlackChannel(channelsConfig.slack(), messageBus),
            failures,
            initializedChannels
        );

        initializeConfiguredChannel(
            "whatsapp",
            channelsConfig.whatsapp() != null && channelsConfig.whatsapp().enabled(),
            channelsConfig.whatsapp() != null && TextUtils.hasText(channelsConfig.whatsapp().bridgeUrl()),
            "whatsapp=bridge_url is required when channel is enabled",
            () -> new WhatsAppChannel(channelsConfig.whatsapp(), messageBus),
            failures,
            initializedChannels
        );

        if (!failures.isEmpty()) {
            throw new IllegalStateException("Channel initialization failed: " + String.join("; ", failures));
        }
        channels.putAll(initializedChannels);
    }

    /**
     * Start all initialized channels
     */
    public void startAll() {
        startAll(ExecutionContext.none());
    }

    public void startAll(ExecutionContext context) {
        ExecutionContext lifecycleContext = context == null ? ExecutionContext.none() : context;
        List<String> startedChannels = new ArrayList<>();
        List<String> failures = new ArrayList<>();

        // Start each channel independently but keep global rollback behavior on first/any failure.
        channels.forEach((name, channel) -> {
            try {
                lifecycleContext.throwIfCancelled();
                channel.start(lifecycleContext);
                startedChannels.add(name);
                log.info("Started channel: {}", name);
            } catch (CancellationException e) {
                String detail = e.getMessage() == null || e.getMessage().isBlank()
                    ? "startup cancelled"
                    : e.getMessage();
                failures.add(name + "=" + detail);
            } catch (Exception e) {
                String detail = firstMeaningfulMessage(e);
                log.error("Failed to start channel {}: {}", name, detail);
                log.debug("Channel start failure details for {}", name, e);
                failures.add(name + "=" + detail);
            }
        });

        if (!failures.isEmpty()) {
            for (String name : startedChannels) {
                Channel startedChannel = channels.get(name);
                if (startedChannel == null) {
                    continue;
                }
                try {
                    startedChannel.stop(lifecycleContext);
                } catch (Exception e) {
                    log.error("Failed to rollback started channel {}: {}", name, e.getMessage());
                }
            }

            throw new IllegalStateException("Channel startup failed: " + String.join("; ", failures));
        }
    }

    /**
     * Stop all running channels
     */
    public void stopAll() {
        stopAll(ExecutionContext.none());
    }

    public void stopAll(ExecutionContext context) {
        ExecutionContext lifecycleContext = context == null ? ExecutionContext.none() : context;
        channels.forEach((name, channel) -> {
            try {
                channel.stop(lifecycleContext);
                log.info("Stopped channel: {}", name);
            } catch (Exception e) {
                log.error("Error stopping channel: {}", name, e);
            }
        });
    }

    /**
     * Dispatch outbound message to the target channel.
     */
    public boolean dispatchOutbound(OutboundMessage message) {
        if (message == null || message.channel() == null || message.channel().isBlank()) {
            return false;
        }

        Channel channel = channels.get(message.channel());
        if (channel == null) {
            log.warn("Unknown channel for outbound message: {}", message.channel());
            return false;
        }

        try {
            if (message.requestId() != null) {
                MDC.put("requestId", message.requestId());
            }
            channel.send(message);
            return true;
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("Failed to send outbound message to channel: {}", message.channel(), e);
            return false;
        } finally {
            MDC.remove("requestId");
        }
    }

    public boolean dispatchOutboundOrThrow(OutboundMessage message) {
        if (!dispatchOutbound(message)) {
            throw new IllegalStateException("No outbound dispatch target for channel: "
                + (message == null || message.channel() == null ? "<unknown>" : message.channel()));
        }
        return true;
    }

    /**
     * Register a channel instance under the provided name.
     * Useful for tests and runtime extensions.
     */
    public void registerChannel(String name, Channel channel) {
        if (name == null || name.isBlank() || channel == null) {
            return;
        }
        channels.put(name, channel);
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

    private void initializeChannel(
        String name,
        Supplier<Channel> factory,
        List<String> failures,
        Map<String, Channel> initializedChannels
    ) {
        try {
            Channel channel = factory.get();
            // Keep initialization failures out of channels map until object creation succeeds.
            initializedChannels.put(name, channel);
            log.info("{} channel initialized", capitalize(name));
        } catch (Exception e) {
            String detail = firstMeaningfulMessage(e);
            log.error("Failed to initialize {} channel: {}", capitalize(name), detail);
            log.debug("Channel initialization failure details for {}", capitalize(name), e);
            failures.add(name + "=" + detail);
        }
    }

    private static String firstMeaningfulMessage(Throwable throwable) {
        Throwable cursor = throwable;
        while (cursor != null) {
            String message = cursor.getMessage();
            if (message != null && !message.isBlank()) {
                return message;
            }
            cursor = cursor.getCause();
        }
        return throwable == null ? "unknown error" : throwable.getClass().getSimpleName();
    }

    private static String capitalize(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    private void initializeConfiguredChannel(
        String name,
        boolean enabled,
        boolean configured,
        String missingConfigMessage,
        Supplier<Channel> factory,
        List<String> failures,
        Map<String, Channel> initializedChannels
    ) {
        if (!enabled) {
            return;
        }
        if (!configured) {
            failures.add(missingConfigMessage);
            return;
        }
        initializeChannel(name, factory, failures, initializedChannels);
    }
}
