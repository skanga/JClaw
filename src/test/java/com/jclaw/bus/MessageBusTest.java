package com.jclaw.bus;

import org.junit.jupiter.api.Test;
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
}
