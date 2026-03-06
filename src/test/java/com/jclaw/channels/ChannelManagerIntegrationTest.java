package com.jclaw.channels;

import com.jclaw.bus.MessagePublishException;
import com.jclaw.bus.PublishFailureReason;
import com.jclaw.bus.OutboundMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.Level;
import org.slf4j.MDC;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ChannelManagerIntegrationTest {

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted(); // reset for other tests
    }

    @Test
    void dispatchOutboundRestoresInterruptFlagAndUsesRequestIdMdc() {
        ChannelManager manager = new ChannelManager(com.jclaw.config.Config.createDefault(), new com.jclaw.bus.MessageBus());
        InterruptingChannel channel = new InterruptingChannel();
        manager.registerChannel("alpha", channel);

        OutboundMessage outbound = new OutboundMessage("alpha", "chat", "body", null, "req-1");

        Level original = silenceLogger("com.jclaw.channels.ChannelManager");
        boolean success;
        try {
            success = manager.dispatchOutbound(outbound);
        } finally {
            restoreLogger("com.jclaw.channels.ChannelManager", original);
        }

        assertFalse(success, "Dispatch should fail when channel throws");
        assertTrue(Thread.currentThread().isInterrupted(), "Interrupt flag should be restored");
        assertEquals("req-1", channel.capturedRequestId.get());
    }

    @Test
    void inboundQueuePolicyNotifiesResponderAndFormatsMessage() {
        AtomicInteger calls = new AtomicInteger();
        InboundQueuePolicy.notifyInboundQueueRejected(null, "discord", "user-1", "", calls::incrementAndGet);

        assertEquals(1, calls.get());
        assertEquals(InboundQueuePolicy.BUSY_MESSAGE, InboundQueuePolicy.formatBusyMessage(""));
        assertTrue(InboundQueuePolicy.shouldRejectOrPublish(
            new MessagePublishException("inbound", PublishFailureReason.QUEUE_FULL, "full")
        ));
        assertFalse(InboundQueuePolicy.shouldRejectOrPublish(new RuntimeException("other")));
    }

    private static final class InterruptingChannel implements Channel {
        private final AtomicBoolean started = new AtomicBoolean();
        private final AtomicBoolean stopped = new AtomicBoolean();
        private final AtomicReference<String> capturedRequestId = new AtomicReference<>();

        @Override
        public String getName() {
            return "alpha";
        }

        @Override
        public void start() {
            started.set(true);
        }

        @Override
        public void stop() {
            stopped.set(true);
        }

        @Override
        public void send(OutboundMessage message) throws Exception {
            capturedRequestId.set(MDC.get("requestId"));
            throw new InterruptedException("interrupt during send");
        }

        @Override
        public boolean isRunning() {
            return started.get() && !stopped.get();
        }
    }

    private static Level silenceLogger(String name) {
        Logger logger = (Logger) LoggerFactory.getLogger(name);
        Level original = logger.getLevel();
        logger.setLevel(Level.OFF);
        return original;
    }

    private static void restoreLogger(String name, Level original) {
        Logger logger = (Logger) LoggerFactory.getLogger(name);
        logger.setLevel(original);
    }
}
