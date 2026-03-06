package com.jclaw.bus;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Message bus for inter-channel communication
 * Provides pub/sub functionality for inbound and outbound messages
 */
public class MessageBus {
    public static final int DEFAULT_QUEUE_CAPACITY = 100;
    private static final long PUBLISH_TIMEOUT_MS = 200L;
    private static final InboundMessage CLOSED_INBOUND = new InboundMessage(
        "__jclaw_bus_closed__",
        "__jclaw_closed__",
        "__jclaw_closed__",
        "",
        null,
        "__jclaw_closed__",
        null,
        "__jclaw_closed__"
    );
    private static final OutboundMessage CLOSED_OUTBOUND = new OutboundMessage(
        "__jclaw_bus_closed__",
        "__jclaw_closed__",
        "",
        null,
        "__jclaw_closed__"
    );
    private final long publishTimeoutMs;
    private final int inboundCapacity;
    private final int outboundCapacity;

    private final BlockingQueue<InboundMessage> inbound;
    private final BlockingQueue<OutboundMessage> outbound;
    private final ConcurrentHashMap<String, MessageHandler> handlers;
    private final AtomicLong droppedInbound = new AtomicLong();
    private final AtomicLong droppedOutbound = new AtomicLong();
    private final Object lifecycleLock = new Object();
    private volatile boolean closed;

    public MessageBus() {
        this(DEFAULT_QUEUE_CAPACITY, DEFAULT_QUEUE_CAPACITY, PUBLISH_TIMEOUT_MS);
    }

    public MessageBus(int queueCapacity) {
        this(queueCapacity, queueCapacity);
    }

    public MessageBus(int inboundCapacity, int outboundCapacity) {
        this(inboundCapacity, outboundCapacity, PUBLISH_TIMEOUT_MS);
    }

    public MessageBus(int inboundCapacity, int outboundCapacity, long publishTimeoutMs) {
        if (inboundCapacity <= 0 || outboundCapacity <= 0) {
            throw new IllegalArgumentException("Queue capacities must be positive");
        }
        if (publishTimeoutMs <= 0) {
            throw new IllegalArgumentException("Publish timeout must be positive");
        }

        this.inbound = new LinkedBlockingQueue<>(inboundCapacity);
        this.outbound = new LinkedBlockingQueue<>(outboundCapacity);
        this.inboundCapacity = inboundCapacity;
        this.outboundCapacity = outboundCapacity;
        this.handlers = new ConcurrentHashMap<>();
        this.publishTimeoutMs = publishTimeoutMs;
    }

    public int inboundCapacity() {
        return inboundCapacity;
    }

    public int outboundCapacity() {
        return outboundCapacity;
    }

    /**
     * Publish an inbound message from a channel to the agent
     */
    public boolean publishInbound(InboundMessage message) {
        return publish(inbound, message, droppedInbound).published();
    }

    public void publishInboundOrThrow(InboundMessage message) {
        PublishResult result = publish(inbound, message, droppedInbound);
        if (!result.published()) {
            // Throw only on explicit failures so call sites can distinguish dropped/full/closed cases.
            throw new MessagePublishException(
                "inbound",
                result.reason(),
                result.message(),
                result.cause()
            );
        }
    }

    /**
     * Consume an inbound message (blocking with timeout)
     * @return Message or null if timeout
     */
    public InboundMessage consumeInbound(long timeout, TimeUnit unit) throws InterruptedException {
        return consume(inbound, timeout, unit, CLOSED_INBOUND);
    }

    /**
     * Publish an outbound message from the agent to a channel
     */
    public boolean publishOutbound(OutboundMessage message) {
        return publish(outbound, message, droppedOutbound).published();
    }

    public void publishOutboundOrThrow(OutboundMessage message) {
        PublishResult result = publish(outbound, message, droppedOutbound);
        if (!result.published()) {
            throw new MessagePublishException(
                "outbound",
                result.reason(),
                result.message(),
                result.cause()
            );
        }
    }

    /**
     * Subscribe to outbound messages (blocking with timeout)
     * @return Message or null if timeout
     */
    public OutboundMessage subscribeOutbound(long timeout, TimeUnit unit) throws InterruptedException {
        return consume(outbound, timeout, unit, CLOSED_OUTBOUND);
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
        synchronized (lifecycleLock) {
            if (closed) {
                return;
            }
            closed = true;
            inbound.clear();
            outbound.clear();
        }
        // Insert sentinel messages so blocked consumers eventually unblock and exit cleanly.
        enqueueCloseMarker(inbound, CLOSED_INBOUND, droppedInbound);
        enqueueCloseMarker(outbound, CLOSED_OUTBOUND, droppedOutbound);
    }

    public boolean isClosed() {
        return closed;
    }

    private <T> void enqueueCloseMarker(
        BlockingQueue<T> queue,
        T marker,
        AtomicLong droppedCounter
    ) {
        try {
            if (!queue.offer(marker, publishTimeoutMs, TimeUnit.MILLISECONDS)) {
                droppedCounter.incrementAndGet();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            droppedCounter.incrementAndGet();
        }
    }

    public long droppedInboundCount() {
        return droppedInbound.get();
    }

    public long droppedOutboundCount() {
        return droppedOutbound.get();
    }

    public int inboundQueueDepth() {
        return inbound.size();
    }

    public int outboundQueueDepth() {
        return outbound.size();
    }

    public int inboundQueueCapacity() {
        return inboundCapacity;
    }

    public int outboundQueueCapacity() {
        return outboundCapacity;
    }

    private <T> PublishResult publish(BlockingQueue<T> queue, T message, AtomicLong dropCounter) {
        if (message == null) {
            return PublishResult.rejected(PublishFailureReason.INVALID_MESSAGE, "message is null");
        }

        synchronized (lifecycleLock) {
            if (closed) {
                return PublishResult.rejected(PublishFailureReason.BUS_CLOSED, "message bus is closed");
            }
        }

        try {
            boolean published = queue.offer(message, publishTimeoutMs, TimeUnit.MILLISECONDS);
            if (!published) {
                dropCounter.incrementAndGet();
                // Queue backpressure is treated as a signal failure, not a hard exception.
                return PublishResult.rejected(PublishFailureReason.QUEUE_FULL, "message queue full");
            }
            return PublishResult.accepted();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            dropCounter.incrementAndGet();
            return PublishResult.rejected(
                PublishFailureReason.INTERRUPTED,
                "message publish interrupted",
                e
            );
        }
    }

    private record PublishResult(boolean published, PublishFailureReason reason, String message, Throwable cause) {
        static PublishResult accepted() {
            return new PublishResult(true, null, null, null);
        }

        static PublishResult rejected(PublishFailureReason reason, String message) {
            return new PublishResult(false, reason, message, null);
        }

        static PublishResult rejected(PublishFailureReason reason, String message, Throwable cause) {
            return new PublishResult(false, reason, message, cause);
        }
    }

    private <T> T consume(BlockingQueue<T> queue, long timeout, TimeUnit unit, T closedMarker) throws InterruptedException {
        if (closed) {
            return null;
        }
        T message = queue.poll(timeout, unit);
        if (closed) {
            return null;
        }
        if (message == null) {
            return null;
        }
        if (message == closedMarker) {
            return null;
        }
        return message;
    }
}
