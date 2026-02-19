package com.jclaw.channels;

import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import com.jclaw.util.JsonMappers;
import okhttp3.WebSocket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for WhatsAppChannel
 */
class WhatsAppChannelTest {
    private MessageBus messageBus;

    @BeforeEach
    void setUp() {
        messageBus = new MessageBus();
    }

    @AfterEach
    void tearDown() {
        // Clean up any resources
    }

    @Test
    void testChannelName() {
        Config.WhatsAppConfig config = new Config.WhatsAppConfig(
            true,
            "ws://localhost:8080/whatsapp",
            Collections.emptyList()
        );
        WhatsAppChannel channel = new WhatsAppChannel(config, messageBus);

        assertEquals("whatsapp", channel.getName());
    }

    @Test
    void testInitiallyNotRunning() {
        Config.WhatsAppConfig config = new Config.WhatsAppConfig(
            true,
            "ws://localhost:8080/whatsapp",
            Collections.emptyList()
        );
        WhatsAppChannel channel = new WhatsAppChannel(config, messageBus);

        assertFalse(channel.isRunning());
    }

    @Test
    void testAllowlistConfiguration() {
        Config.WhatsAppConfig config = new Config.WhatsAppConfig(
            true,
            "ws://localhost:8080/whatsapp",
            Arrays.asList("1234567890", "0987654321")
        );
        WhatsAppChannel channel = new WhatsAppChannel(config, messageBus);

        assertNotNull(channel);
        assertEquals("whatsapp", channel.getName());
    }

    @Test
    void testHandleInboundMessagePublishesAllowedMessage() throws InterruptedException {
        Config.WhatsAppConfig config = new Config.WhatsAppConfig(
            true,
            "ws://localhost:8080/whatsapp",
            Arrays.asList("123456")
        );
        WhatsAppChannel channel = new WhatsAppChannel(config, messageBus);

        String json = """
            {
              "type": "message",
              "from": "123456@s.whatsapp.net",
              "from_name": "alice",
              "chat": "chat-1",
              "content": "hi",
              "media": ["https://example.com/a", "https://example.com/b"]
            }
            """;

        channel.handleInboundMessage(json);

        InboundMessage inbound = messageBus.consumeInbound(1, TimeUnit.MILLISECONDS);
        assertNotNull(inbound);
        assertEquals("whatsapp", inbound.channel());
        assertEquals("123456@s.whatsapp.net", inbound.senderId());
        assertEquals("chat-1", inbound.chatId());
        assertEquals("hi", inbound.content());
        assertNotNull(inbound.metadata());
        Object mediaUrls = inbound.metadata().get("media_urls");
        assertInstanceOf(List.class, mediaUrls);
        assertEquals(2, ((List<?>) mediaUrls).size());
    }

    @Test
    void testHandleInboundMessageSkipsNonMessageType() throws InterruptedException {
        Config.WhatsAppConfig config = new Config.WhatsAppConfig(
            true,
            "ws://localhost:8080/whatsapp",
            Arrays.asList("123456")
        );
        WhatsAppChannel channel = new WhatsAppChannel(config, messageBus);

        String json = """
            {
              "type": "ack",
              "from": "123456@s.whatsapp.net",
              "content": "ignored"
            }
            """;

        channel.handleInboundMessage(json);

        var inbound = messageBus.consumeInbound(50, TimeUnit.MILLISECONDS);
        assertNull(inbound);
    }

    @Test
    void testHandleInboundMessageIgnoresInvalidJson() throws InterruptedException {
        WhatsAppChannel channel = new WhatsAppChannel(
            new Config.WhatsAppConfig(true, "ws://localhost:8080/whatsapp", Arrays.asList("123456")),
            messageBus
        );

        assertDoesNotThrow(() -> channel.handleInboundMessage("{not valid json"));
        assertNull(messageBus.consumeInbound(100, TimeUnit.MILLISECONDS));
    }

    @Test
    void testParseMediaUrlsFromArrayAndText() throws Exception {
        WhatsAppChannel channel = new WhatsAppChannel(
            new Config.WhatsAppConfig(true, "ws://localhost:8080/whatsapp", Arrays.asList("x")),
            messageBus
        );

        var mapper = JsonMappers.json();
        var arrayNode = mapper.readTree("{\"media\":[\"a\",\"b\"]}");
        var listFromArray = channel.parseMediaUrls(arrayNode);
        assertEquals(Arrays.asList("a", "b"), listFromArray);

        var textNode = mapper.readTree("{\"media\":\"single\"}");
        var listFromText = channel.parseMediaUrls(textNode);
        assertEquals(List.of("single"), listFromText);
    }

    @Test
    void testParseMediaUrlsFromNonTextOrArrayReturnsEmpty() throws Exception {
        WhatsAppChannel channel = new WhatsAppChannel(
            new Config.WhatsAppConfig(true, "ws://localhost:8080/whatsapp", Arrays.asList("x")),
            messageBus
        );

        var mapper = JsonMappers.json();
        var objectNode = mapper.readTree("{\"media\":{\"url\":\"single\"}}");
        var listFromObject = channel.parseMediaUrls(objectNode);
        assertTrue(listFromObject.isEmpty());
    }

    @Test
    void testHandleInboundMessageQueueFullNotifiesSocket() throws Exception {
        MessageBus limitedBus = new MessageBus(1);
        WhatsAppChannel channel = new WhatsAppChannel(
            new Config.WhatsAppConfig(true, "ws://localhost:8080/whatsapp", List.of("123456")),
            limitedBus
        );
        setRunning(channel, true);

        limitedBus.publishInboundOrThrow(
            new InboundMessage("whatsapp", "123456@s.whatsapp.net", "chat-1", "seed", null, "whatsapp:chat-1", null)
        );

        WebSocket socket = mock(WebSocket.class);
        when(socket.send(anyString())).thenReturn(true);
        setWebSocket(channel, socket);

        String json = """
            {
              "type": "message",
              "from": "123456@s.whatsapp.net",
              "from_name": "alice",
              "chat": "chat-1",
              "content": "late",
              "media": []
            }
            """;
        channel.handleInboundMessage(json);

        verify(socket, times(1)).send(anyString());
    }

    @Test
    void testHandleInboundMessageSkipsNotificationWhenQueueFullAndSocketMissing() throws InterruptedException {
        MessageBus limitedBus = new MessageBus(1);
        WhatsAppChannel channel = new WhatsAppChannel(
            new Config.WhatsAppConfig(true, "ws://localhost:8080/whatsapp", List.of("123456")),
            limitedBus
        );
        setRunning(channel, true);

        limitedBus.publishInboundOrThrow(
            new InboundMessage("whatsapp", "123456@s.whatsapp.net", "chat-1", "seed", null, "whatsapp:chat-1", null)
        );
        setWebSocket(channel, null);

        String json = """
            {
              "type": "message",
              "from": "123456@s.whatsapp.net",
              "from_name": "alice",
              "chat": "chat-1",
              "content": "late",
              "media": []
            }
            """;
        assertDoesNotThrow(() -> channel.handleInboundMessage(json));
        assertNotNull(limitedBus.consumeInbound(100, TimeUnit.MILLISECONDS));
    }

    @Test
    void testHandleInboundMessageSkipsUnallowlistedSender() throws Exception {
        Config.WhatsAppConfig config = new Config.WhatsAppConfig(
            true,
            "ws://localhost:8080/whatsapp",
            Arrays.asList("123456")
        );
        WhatsAppChannel channel = new WhatsAppChannel(config, messageBus);

        String json = """
            {
              "type": "message",
              "from": "999999@s.whatsapp.net",
              "from_name": "intruder",
              "chat": "chat-1",
              "content": "secret",
              "media": ["https://example.com/a"]
            }
            """;

        channel.handleInboundMessage(json);

        assertNull(messageBus.consumeInbound(50, TimeUnit.MILLISECONDS));
    }

    @Test
    void testHandleInboundMessageAcceptsSenderWithoutAtSymbolForAllowlist() throws InterruptedException {
        Config.WhatsAppConfig config = new Config.WhatsAppConfig(
            true,
            "ws://localhost:8080/whatsapp",
            Arrays.asList("123456")
        );
        WhatsAppChannel channel = new WhatsAppChannel(config, messageBus);

        String json = """
            {
              "type": "message",
              "from": "123456",
              "from_name": "alice",
              "chat": "chat-1",
              "content": "hello",
              "media": []
            }
            """;

        channel.handleInboundMessage(json);

        InboundMessage inbound = messageBus.consumeInbound(1, TimeUnit.MILLISECONDS);
        assertNotNull(inbound);
        assertEquals("123456", inbound.senderId());
        assertEquals("chat-1", inbound.chatId());
        assertEquals("hello", inbound.content());
    }

    @Test
    void testSendWithoutSocketLogsAndReturns() {
        WhatsAppChannel channel = new WhatsAppChannel(
            new Config.WhatsAppConfig(true, "ws://localhost:8080/whatsapp", Arrays.asList("x")),
            messageBus
        );
        setRunning(channel, true);

        OutboundMessage outbound = new OutboundMessage("whatsapp", "chat-1", "hello", null);

        assertDoesNotThrow(() -> channel.send(outbound));
    }

    @Test
    void testSendReturnsFalseFromSocketSendIsHandled() {
        WhatsAppChannel channel = new WhatsAppChannel(
            new Config.WhatsAppConfig(true, "ws://localhost:8080/whatsapp", Arrays.asList("x")),
            messageBus
        );
        setRunning(channel, true);

        WebSocket socket = mock(WebSocket.class);
        when(socket.send(anyString())).thenReturn(false);
        setWebSocket(channel, socket);

        OutboundMessage outbound = new OutboundMessage("whatsapp", "chat-1", "hello", null);
        assertDoesNotThrow(() -> channel.send(outbound));
        verify(socket, times(1)).send(anyString());
    }

    @Test
    void testSendClearsClosedSocketReferenceBeforeDispatching() {
        WhatsAppChannel channel = new WhatsAppChannel(
            new Config.WhatsAppConfig(true, "ws://localhost:8080/whatsapp", Arrays.asList("x")),
            messageBus
        );
        setRunning(channel, true);

        WebSocket socket = mock(WebSocket.class);
        when(socket.send(anyString())).thenReturn(true);
        setWebSocket(channel, socket);

        OutboundMessage outbound = new OutboundMessage("whatsapp", "chat-1", "hello", null);
        channel.send(outbound);

        channel.clearWebSocket(socket);
        channel.send(outbound);

        verify(socket, times(1)).send(anyString());
    }

    @Test
    void testClearWebSocketOnlyClearsMatchingSocket() {
        WhatsAppChannel channel = new WhatsAppChannel(
            new Config.WhatsAppConfig(true, "ws://localhost:8080/whatsapp", Arrays.asList("x")),
            messageBus
        );

        WebSocket first = mock(WebSocket.class);
        WebSocket second = mock(WebSocket.class);
        setWebSocket(channel, first);

        channel.clearWebSocket(second);
        assertNotNull(channel.webSocket);

        channel.clearWebSocket(first);
        assertNull(channel.webSocket);

        setWebSocket(channel, first);
        channel.clearWebSocket(second);
        assertSame(first, channel.webSocket);
    }

    @Test
    void testStopClosesSocketAndStopsRunning() {
        WhatsAppChannel channel = new WhatsAppChannel(
            new Config.WhatsAppConfig(true, "ws://localhost:8080/whatsapp", Arrays.asList("x")),
            messageBus
        );
        setRunning(channel, true);

        WebSocket socket = mock(WebSocket.class);
        when(socket.send(anyString())).thenReturn(true);
        setWebSocket(channel, socket);

        channel.stop();

        assertFalse(channel.isRunning());
        verify(socket, times(1)).close(1000, "Shutting down");
    }

    // Note: Integration tests with actual WhatsApp bridge WebSocket connection
    // would require a running mautrix-whatsapp bridge and are better suited
    // for manual testing

    private static void setRunning(WhatsAppChannel channel, boolean running) {
        channel.running = running;
    }

    private static void setWebSocket(WhatsAppChannel channel, WebSocket socket) {
        channel.webSocket = socket;
    }
}
