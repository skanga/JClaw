package com.jclaw.channels;

import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for AbstractChannel allowlist functionality
 */
class AbstractChannelTest {

    /**
     * Concrete test implementation of AbstractChannel
     */
    private static class TestChannel extends AbstractChannel {
        public TestChannel(MessageBus messageBus, List<String> allowFrom) {
            super(messageBus, allowFrom);
        }

        @Override
        public String getName() {
            return "test";
        }

        @Override
        public void start() {
            running = true;
        }

        @Override
        public void stop() {
            running = false;
        }

        @Override
        public void send(OutboundMessage message) {
            // no-op
        }

        // Expose protected method for testing
        public boolean testIsAllowed(String senderId, String username) {
            return isAllowed(senderId, username);
        }
    }

    @Test
    void emptyAllowlistAllowsEveryone() {
        MessageBus bus = new MessageBus();
        TestChannel channel = new TestChannel(bus, Collections.emptyList());

        assertTrue(channel.testIsAllowed("user123", "john"));
        assertTrue(channel.testIsAllowed("user456", "jane"));
        assertTrue(channel.testIsAllowed("unknown", null));
    }

    @Test
    void nullAllowlistAllowsEveryone() {
        MessageBus bus = new MessageBus();
        TestChannel channel = new TestChannel(bus, null);

        assertTrue(channel.testIsAllowed("user123", "john"));
        assertTrue(channel.testIsAllowed("user456", null));
    }

    @Test
    void allowlistWithUserIdMatches() {
        MessageBus bus = new MessageBus();
        List<String> allowFrom = Arrays.asList("user123", "user456");
        TestChannel channel = new TestChannel(bus, allowFrom);

        assertTrue(channel.testIsAllowed("user123", "john"));
        assertTrue(channel.testIsAllowed("user456", "jane"));
    }

    @Test
    void allowlistWithUserIdRejects() {
        MessageBus bus = new MessageBus();
        List<String> allowFrom = Arrays.asList("user123", "user456");
        TestChannel channel = new TestChannel(bus, allowFrom);

        assertFalse(channel.testIsAllowed("user789", "bob"));
        assertFalse(channel.testIsAllowed("unknown", null));
    }

    @Test
    void allowlistWithUsernameMatches() {
        MessageBus bus = new MessageBus();
        List<String> allowFrom = Arrays.asList("@john", "@jane");
        TestChannel channel = new TestChannel(bus, allowFrom);

        assertTrue(channel.testIsAllowed("user123", "john"));
        assertTrue(channel.testIsAllowed("user456", "jane"));
    }

    @Test
    void allowlistWithUsernameRejects() {
        MessageBus bus = new MessageBus();
        List<String> allowFrom = Arrays.asList("@john", "@jane");
        TestChannel channel = new TestChannel(bus, allowFrom);

        assertFalse(channel.testIsAllowed("user123", "@bob"));
        assertFalse(channel.testIsAllowed("user456", null));
    }

    @Test
    void allowlistWithMixedIdAndUsername() {
        MessageBus bus = new MessageBus();
        List<String> allowFrom = Arrays.asList("user123", "@jane");
        TestChannel channel = new TestChannel(bus, allowFrom);

        // User ID matches
        assertTrue(channel.testIsAllowed("user123", "john"));
        // Username matches
        assertTrue(channel.testIsAllowed("user456", "@jane"));
        // Neither matches
        assertFalse(channel.testIsAllowed("user789", "@bob"));
    }

    @Test
    void allowlistPrefersUserIdOverUsername() {
        MessageBus bus = new MessageBus();
        List<String> allowFrom = Collections.singletonList("user123");
        TestChannel channel = new TestChannel(bus, allowFrom);

        // User ID matches, even if username doesn't
        assertTrue(channel.testIsAllowed("user123", "@unknown"));
    }

    @Test
    void allowlistFallsBackToUsername() {
        MessageBus bus = new MessageBus();
        List<String> allowFrom = Collections.singletonList("@john");
        TestChannel channel = new TestChannel(bus, allowFrom);

        // User ID doesn't match, but username does
        assertTrue(channel.testIsAllowed("user999", "john"));
    }

    @Test
    void compoundSenderMatchesNumericAllowlist() {
        MessageBus bus = new MessageBus();
        List<String> allowFrom = Collections.singletonList("123456");
        TestChannel channel = new TestChannel(bus, allowFrom);

        assertTrue(channel.testIsAllowed("123456|alice", null));
    }

    @Test
    void compoundSenderMatchesUsernameAllowlist() {
        MessageBus bus = new MessageBus();
        List<String> allowFrom = Collections.singletonList("@alice");
        TestChannel channel = new TestChannel(bus, allowFrom);

        assertTrue(channel.testIsAllowed("123456|alice", null));
    }

    @Test
    void numericSenderMatchesLegacyCompoundAllowlist() {
        MessageBus bus = new MessageBus();
        List<String> allowFrom = Collections.singletonList("123456|alice");
        TestChannel channel = new TestChannel(bus, allowFrom);

        assertTrue(channel.testIsAllowed("123456", null));
    }

    @Test
    void nonMatchingCompoundSenderDenied() {
        MessageBus bus = new MessageBus();
        List<String> allowFrom = Collections.singletonList("123456");
        TestChannel channel = new TestChannel(bus, allowFrom);

        assertFalse(channel.testIsAllowed("654321|bob", null));
    }

    @Test
    void isRunningInitiallyFalse() {
        MessageBus bus = new MessageBus();
        TestChannel channel = new TestChannel(bus, null);

        assertFalse(channel.isRunning());
    }

    @Test
    void isRunningAfterStart() {
        MessageBus bus = new MessageBus();
        TestChannel channel = new TestChannel(bus, null);

        channel.start();
        assertTrue(channel.isRunning());
    }

    @Test
    void isRunningAfterStop() {
        MessageBus bus = new MessageBus();
        TestChannel channel = new TestChannel(bus, null);

        channel.start();
        assertTrue(channel.isRunning());

        channel.stop();
        assertFalse(channel.isRunning());
    }
}
