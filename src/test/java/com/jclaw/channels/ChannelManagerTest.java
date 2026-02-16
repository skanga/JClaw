package com.jclaw.channels;

import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import com.jclaw.runtime.ExecutionContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChannelManagerTest {
    private static class StubChannel implements Channel {
        private final String name;
        private final boolean failOnStart;
        private boolean running;
        private int sendCount;
        private OutboundMessage lastMessage;

        private StubChannel(String name) {
            this(name, false);
        }

        private StubChannel(String name, boolean failOnStart) {
            this.name = name;
            this.failOnStart = failOnStart;
            this.running = false;
            this.sendCount = 0;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public void start() throws Exception {
            if (failOnStart) {
                throw new Exception("boom");
            }
            running = true;
        }

        @Override
        public void stop() {
            running = false;
        }

        @Override
        public void send(OutboundMessage message) {
            sendCount++;
            lastMessage = message;
        }

        @Override
        public boolean isRunning() {
            return running;
        }
    }

    @Test
    void testChannelManagerCreation() {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();

        ChannelManager manager = new ChannelManager(config, bus);
        assertNotNull(manager);
    }

    @Test
    void testInitializeChannelsWithNoConfig() {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();

        ChannelManager manager = new ChannelManager(config, bus);
        manager.initializeChannels();

        assertEquals(0, manager.getAllChannels().size());
    }

    @Test
    void testGetRunningCount() {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();

        ChannelManager manager = new ChannelManager(config, bus);
        manager.initializeChannels();

        assertEquals(0, manager.getRunningCount());
    }

    @Test
    void testStopAllSafety() {
        // Should not throw even with no channels
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();

        ChannelManager manager = new ChannelManager(config, bus);
        manager.stopAll(); // Should not throw

        assertTrue(true);
    }

    @Test
    void testDispatchOutboundRoutesToRegisteredChannel() {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();
        ChannelManager manager = new ChannelManager(config, bus);
        StubChannel stub = new StubChannel("telegram");
        manager.registerChannel("telegram", stub);

        OutboundMessage message = new OutboundMessage("telegram", "chat-1", "hello", null);
        boolean dispatched = manager.dispatchOutbound(message);

        assertTrue(dispatched);
        assertEquals(1, stub.sendCount);
        assertEquals(message, stub.lastMessage);
    }

    @Test
    void testDispatchOutboundUnknownChannelReturnsFalse() {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();
        ChannelManager manager = new ChannelManager(config, bus);

        boolean dispatched = manager.dispatchOutbound(new OutboundMessage("unknown", "chat-1", "hello", null));

        assertFalse(dispatched);
    }

    @Test
    void testInitializeChannelsFailsWhenEnabledChannelMisconfigured() {
        Config config = new Config(
            ConfigLoader.createDefault().agents(),
            new Config.ChannelsConfig(
                new Config.TelegramConfig(true, null, null, null),
                null,
                null,
                null
            ),
            null,
            ConfigLoader.createDefault().gateway(),
            null,
            null,
            null
        );

        MessageBus bus = new MessageBus();
        ChannelManager manager = new ChannelManager(config, bus);

        IllegalStateException error = assertThrows(IllegalStateException.class, manager::initializeChannels);
        assertTrue(error.getMessage().contains("telegram"));
    }

    @Test
    void testStartAllFailsWhenChannelStartThrows() {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();
        ChannelManager manager = new ChannelManager(config, bus);
        manager.registerChannel("discord", new StubChannel("discord", true));

        IllegalStateException error = assertThrows(IllegalStateException.class, manager::startAll);
        assertTrue(error.getMessage().contains("discord"));
    }

    @Test
    void testStartAllHonorsCancelledContext() {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();
        ChannelManager manager = new ChannelManager(config, bus);
        StubChannel stub = new StubChannel("telegram");
        manager.registerChannel("telegram", stub);

        ExecutionContext context = ExecutionContext.cancellable();
        context.cancel("startup cancelled");

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> manager.startAll(context));
        assertTrue(error.getMessage().contains("startup cancelled"));
        assertFalse(stub.isRunning());
    }
}
