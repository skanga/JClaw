package com.jclaw.channels;

import com.jclaw.bus.MessageBus;
import com.jclaw.config.Config;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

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

        // Channel should be created successfully with allowlist
        assertNotNull(channel);
        assertEquals("whatsapp", channel.getName());
    }

    // Note: Integration tests with actual WhatsApp bridge WebSocket connection
    // would require a running mautrix-whatsapp bridge and are better suited
    // for manual testing
}
