package com.jclaw.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.channels.ChannelManager;
import com.jclaw.cli.GatewayCommand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class GatewayCommandIntegrationTest {

    @Test
    void dispatchOutboundPersistsDeadLetterWithRequestId(@TempDir Path tempDir) throws Exception {
        OutboundMessage message = new OutboundMessage(
            "discord",
            "chat-123",
            "content body",
            null,
            "req-abc"
        );

        Path deadLetter = tempDir.resolve("dead/letter.jsonl");
        FailingChannelManager channels = new FailingChannelManager();

        invokeDispatchOutboundWithRetry(message, channels, deadLetter);

        assertTrue(Files.exists(deadLetter));
        String line = Files.readString(deadLetter).trim();
        assertFalse(line.isBlank());

        Map<?, ?> payload = new ObjectMapper().readValue(line, Map.class);
        assertEquals("discord", payload.get("channel"));
        assertEquals("chat-123", payload.get("chatId"));
        assertEquals("req-abc", payload.get("requestId"));
        assertEquals(3, payload.get("attempts"));
        assertEquals(3, channels.attempts.get());
    }

    private static void invokeDispatchOutboundWithRetry(OutboundMessage out, ChannelManager channels, Path deadLetter) throws Exception {
        Method method = GatewayCommand.class.getDeclaredMethod(
            "dispatchOutboundWithRetry",
            OutboundMessage.class,
            ChannelManager.class,
            Path.class
        );
        method.setAccessible(true);
        method.invoke(null, out, channels, deadLetter);
    }

    private static final class FailingChannelManager extends ChannelManager {
        private final AtomicInteger attempts = new AtomicInteger();

        private FailingChannelManager() {
            super(com.jclaw.config.Config.createDefault(), new com.jclaw.bus.MessageBus());
        }

        @Override
        public boolean dispatchOutboundOrThrow(OutboundMessage message) {
            attempts.incrementAndGet();
            throw new IllegalStateException("fail");
        }
    }
}
