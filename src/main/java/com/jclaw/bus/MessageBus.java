package com.jclaw.bus;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Message bus for inter-channel communication
 * Provides pub/sub functionality for inbound and outbound messages
 */
public class MessageBus {
    private final BlockingQueue<InboundMessage> inbound;
    private final BlockingQueue<OutboundMessage> outbound;
    private final ConcurrentHashMap<String, MessageHandler> handlers;

    public MessageBus() {
        this.inbound = new LinkedBlockingQueue<>(100);
        this.outbound = new LinkedBlockingQueue<>(100);
        this.handlers = new ConcurrentHashMap<>();
    }

    /**
     * Publish an inbound message from a channel to the agent
     */
    public void publishInbound(InboundMessage message) {
        try {
            inbound.put(message);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Failed to publish inbound message", e);
        }
    }

    /**
     * Consume an inbound message (blocking with timeout)
     * @return Message or null if timeout
     */
    public InboundMessage consumeInbound(long timeout, TimeUnit unit) throws InterruptedException {
        return inbound.poll(timeout, unit);
    }

    /**
     * Publish an outbound message from the agent to a channel
     */
    public void publishOutbound(OutboundMessage message) {
        try {
            outbound.put(message);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Failed to publish outbound message", e);
        }
    }

    /**
     * Subscribe to outbound messages (blocking with timeout)
     * @return Message or null if timeout
     */
    public OutboundMessage subscribeOutbound(long timeout, TimeUnit unit) throws InterruptedException {
        return outbound.poll(timeout, unit);
    }

    /**
     * Register a handler for a specific channel
     */
    public void registerHandler(String channel, MessageHandler handler) {
        handlers.put(channel, handler);
    }

    /**
     * Get the handler for a specific channel
     */
    public MessageHandler getHandler(String channel) {
        return handlers.get(channel);
    }

    /**
     * Close the message bus (drain queues)
     */
    public void close() {
        inbound.clear();
        outbound.clear();
    }
}
