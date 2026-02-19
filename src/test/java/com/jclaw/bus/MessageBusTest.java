package com.jclaw.bus;

import org.junit.jupiter.api.Test;
import com.jclaw.bus.MessagePublishException;
import com.jclaw.bus.PublishFailureReason;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class MessageBusTest {
    @Test
    void testMessageBusCreation() {
        MessageBus bus = new MessageBus();
        assertNotNull(bus);
    }

    @Test
    void testPublishAndConsumeInbound() throws Exception {
        MessageBus bus = new MessageBus();

        InboundMessage msg = new InboundMessage(
            "telegram",
            "user123",
            "chat456",
            "Hello!",
            null,
            "session1",
            null
        );

        bus.publishInbound(msg);
        InboundMessage received = bus.consumeInbound(1, TimeUnit.SECONDS);

        assertNotNull(received);
        assertEquals("telegram", received.channel());
        assertEquals("Hello!", received.content());
    }

    @Test
    void testPublishAndConsumeOutbound() throws Exception {
        MessageBus bus = new MessageBus();

        OutboundMessage msg = new OutboundMessage("telegram", "chat456", "Response!", null);

        bus.publishOutbound(msg);
        OutboundMessage received = bus.subscribeOutbound(1, TimeUnit.SECONDS);

        assertNotNull(received);
        assertEquals("telegram", received.channel());
        assertEquals("Response!", received.content());
    }

    @Test
    void testRegisterHandler() {
        MessageBus bus = new MessageBus();

        MessageHandler handler = msg -> {
            System.out.println("Handled: " + msg.content());
        };

        bus.registerHandler("telegram", handler);
        MessageHandler retrieved = bus.getHandler("telegram");

        assertNotNull(retrieved);
        assertEquals(handler, retrieved);
    }

    @Test
    void testPublishInboundDropsWhenFull() {
        MessageBus bus = new MessageBus(1, 10);

        InboundMessage first = new InboundMessage("telegram", "user1", "chat1", "first", null, "session1", null);
        InboundMessage second = new InboundMessage("telegram", "user2", "chat2", "second", null, "session2", null);

        assertTrue(bus.publishInbound(first));
        assertFalse(bus.publishInbound(second));
        assertEquals(1L, bus.droppedInboundCount());
    }

    @Test
    void testPublishOutboundDropsWhenFull() {
        MessageBus bus = new MessageBus(10, 1);

        OutboundMessage first = new OutboundMessage("telegram", "chat1", "first", null);
        OutboundMessage second = new OutboundMessage("telegram", "chat2", "second", null);

        assertTrue(bus.publishOutbound(first));
        assertFalse(bus.publishOutbound(second));
        assertEquals(1L, bus.droppedOutboundCount());
    }

    @Test
    void testPublishInboundThrowsWhenFull() {
        MessageBus bus = new MessageBus(1, 10);

        InboundMessage first = new InboundMessage("telegram", "user1", "chat1", "first", null, "session1", null);
        InboundMessage second = new InboundMessage("telegram", "user2", "chat2", "second", null, "session2", null);

        bus.publishInbound(first);
        MessagePublishException error = assertThrows(MessagePublishException.class, () -> bus.publishInboundOrThrow(second));
        assertEquals(PublishFailureReason.QUEUE_FULL, error.reason());
        assertEquals("inbound", error.direction());
        assertEquals(1L, bus.droppedInboundCount());
    }

    @Test
    void testPublishOutboundThrowsWhenFull() {
        MessageBus bus = new MessageBus(10, 1);

        OutboundMessage first = new OutboundMessage("telegram", "chat1", "first", null);
        OutboundMessage second = new OutboundMessage("telegram", "chat2", "second", null);

        bus.publishOutbound(first);
        MessagePublishException error = assertThrows(MessagePublishException.class, () -> bus.publishOutboundOrThrow(second));
        assertEquals(PublishFailureReason.QUEUE_FULL, error.reason());
        assertEquals("outbound", error.direction());
        assertEquals(1L, bus.droppedOutboundCount());
    }

    @Test
    void testClosePreventsPublishing() {
        MessageBus bus = new MessageBus();

        bus.close();

        InboundMessage inbound = new InboundMessage("telegram", "user1", "chat1", "content", null, "session1", null);
        OutboundMessage outbound = new OutboundMessage("telegram", "chat1", "reply", null);

        assertFalse(bus.publishInbound(inbound));
        assertFalse(bus.publishOutbound(outbound));
    }

    @Test
    void testCloseMarksBusClosed() {
        MessageBus bus = new MessageBus();

        assertFalse(bus.isClosed());
        bus.close();
        assertTrue(bus.isClosed());
    }

    @Test
    void testConsumeReturnsNullAfterClose() throws Exception {
        MessageBus bus = new MessageBus();

        bus.close();

        assertNull(bus.consumeInbound(1, TimeUnit.SECONDS));
        assertNull(bus.subscribeOutbound(1, TimeUnit.SECONDS));
    }
}
