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
 * Tests for SlackChannel
 */
class SlackChannelTest {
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
        Config.SlackConfig config = new Config.SlackConfig(
            true,
            "xoxb-test-token",
            "xapp-test-token",
            Collections.emptyList()
        );
        SlackChannel channel = new SlackChannel(config, messageBus);

        assertEquals("slack", channel.getName());
    }

    @Test
    void testInitiallyNotRunning() {
        Config.SlackConfig config = new Config.SlackConfig(
            true,
            "xoxb-test-token",
            "xapp-test-token",
            Collections.emptyList()
        );
        SlackChannel channel = new SlackChannel(config, messageBus);

        assertFalse(channel.isRunning());
    }

    @Test
    void testAllowlistConfiguration() {
        Config.SlackConfig config = new Config.SlackConfig(
            true,
            "xoxb-test-token",
            "xapp-test-token",
            Arrays.asList("U12345678", "U87654321")
        );
        SlackChannel channel = new SlackChannel(config, messageBus);

        // Channel should be created successfully with allowlist
        assertNotNull(channel);
        assertEquals("slack", channel.getName());
    }

    // Note: Integration tests with actual Slack Socket Mode connection
    // would require valid credentials and are better suited for manual testing
}
