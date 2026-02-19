package com.jclaw.channels;

import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import com.jclaw.runtime.ExecutionContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ChannelManagerTest {
    @Test
    void testInitializeChannelsNoConfiguredChannelsIsNoOp() {
        Config base = ConfigLoader.createDefault();
        Config config = base;

        ChannelManager manager = new ChannelManager(config, new MessageBus());
        assertDoesNotThrow(() -> manager.initializeChannels());
        assertEquals(0, manager.getRunningCount());
    }

    @Test
    void testInitializeChannelsRequiresEnabledChannelCredentials(@TempDir Path tempDir) {
        Config base = ConfigLoader.createDefault();
        Config config = base.withChannels(new Config.ChannelsConfig(
            new Config.TelegramConfig(true, "", null, null),
            null,
            null,
            null
        ));

        ChannelManager manager = new ChannelManager(config, new MessageBus());
        IllegalStateException error = assertThrows(IllegalStateException.class, manager::initializeChannels);
        assertTrue(error.getMessage().contains("telegram=token is required when channel is enabled"));

        assertTrue(Files.exists(tempDir));
    }

    @Test
    void testInitializeChannelsFailureDoesNotRegisterAnyChannel() {
        Config base = ConfigLoader.createDefault();
        Config config = base.withChannels(new Config.ChannelsConfig(
            new Config.TelegramConfig(true, "bot-token", null, null),
            new Config.DiscordConfig(true, "", null),
            null,
            null
        ));

        ChannelManager manager = new ChannelManager(config, new MessageBus());
        IllegalStateException error = assertThrows(IllegalStateException.class, manager::initializeChannels);

        assertTrue(error.getMessage().contains("discord=token is required when channel is enabled"));
        assertEquals(0, manager.getAllChannels().size());
    }

    @Test
    void testInitializeChannelsWithInvalidProxySurfacesMessage() throws Exception {
        Config base = ConfigLoader.createDefault();
        Config config = base.withChannels(new Config.ChannelsConfig(
            new Config.TelegramConfig(true, "bot-token", "unsupported://127.0.0.1:8080", null),
            null,
            null,
            null
        ));

        ChannelManager manager = new ChannelManager(config, new MessageBus());
        IllegalStateException error = withMutedChannelManagerLogs(() ->
            assertThrows(IllegalStateException.class, manager::initializeChannels)
        );
        assertTrue(error.getMessage().contains("telegram"));
    }

    @Test
    void testStartAndStopAllChannelLifecycle() {
        Config config = ConfigLoader.createDefault();
        ChannelManager manager = new ChannelManager(config, new MessageBus());
        CountingChannel channel = new CountingChannel(true);
        manager.registerChannel("test", channel);

        assertEquals(0, manager.getRunningCount());
        manager.startAll();
        assertEquals(1, manager.getRunningCount());
        assertEquals(1, channel.startCalls.get());

        manager.stopAll();
        assertEquals(0, manager.getRunningCount());
        assertEquals(1, channel.stopCalls.get());
    }

    @Test
    void testStartAllHonorsCancelledContext() {
        Config config = ConfigLoader.createDefault();
        ChannelManager manager = new ChannelManager(config, new MessageBus());
        manager.registerChannel("test", new ThrowingStartChannel());

        ExecutionContext context = ExecutionContext.cancellable();
        context.cancel("startup cancelled");

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> manager.startAll(context));
        assertTrue(error.getMessage().contains("startup cancelled"));
    }

    @Test
    void testDispatchOutboundRequiresKnownRunningChannel() throws Exception {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();
        ChannelManager manager = new ChannelManager(config, bus);

        withMutedChannelManagerLogs(() -> {
            assertFalse(manager.dispatchOutbound(null));
            assertFalse(manager.dispatchOutbound(new OutboundMessage("", "1", "x", null)));
            assertFalse(manager.dispatchOutbound(new OutboundMessage("unknown", "1", "x", null)));
            assertFalse(manager.dispatchOutbound(new OutboundMessage("cli", "1", "x", null)));

            FailedDispatchChannel failed = new FailedDispatchChannel();
            manager.registerChannel("failure", failed);
            OutboundMessage failedMessage = new OutboundMessage("failure", "1", "x", null);
            assertFalse(manager.dispatchOutbound(failedMessage));
            return null;
        });
    }

    @Test
    void testStartAllRollsBackStartedChannels() {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();
        ChannelManager manager = new ChannelManager(config, bus);

        CountingChannel good = new CountingChannel(false);
        manager.registerChannel("good", good);
        manager.registerChannel("bad", new ThrowingStartChannel());

        assertThrows(IllegalStateException.class, manager::startAll);

        assertEquals(0, manager.getRunningCount());
        assertEquals(good.stopCalls.get(), good.startCalls.get());
    }

    @Test
    void testDispatchOutboundSupportsRegisteredChannel() {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();
        ChannelManager manager = new ChannelManager(config, bus);
        CountingChannel channel = new CountingChannel(false);
        manager.registerChannel("count", channel);

        OutboundMessage message = new OutboundMessage("count", "1", "hello", null);
        assertTrue(manager.dispatchOutbound(message));
        assertEquals(1, channel.sendCalls.get());
    }

    @Test
    void testStopAllContinuesWhenChannelFails() throws Exception {
        Config config = ConfigLoader.createDefault();
        ChannelManager manager = new ChannelManager(config, new MessageBus());
        manager.registerChannel("ok", new CountingChannel(false));
        manager.registerChannel("bad", new FailingStopChannel());

        withMutedChannelManagerLogs(() -> {
            manager.stopAll();
            return null;
        });
    }

    @Test
    void testGetChannelReturnsRegisteredChannel() {
        Config config = ConfigLoader.createDefault();
        ChannelManager manager = new ChannelManager(config, new MessageBus());
        CountingChannel channel = new CountingChannel(false);
        manager.registerChannel("count", channel);

        assertSame(channel, manager.getChannel("count"));
        assertNull(manager.getChannel("missing"));
        assertThrows(NullPointerException.class, () -> manager.getChannel(null));
        assertEquals(1, manager.getAllChannels().size());
    }

    private static class CountingChannel implements Channel {
        private final boolean startAtConstruction;
        private final AtomicInteger startCalls = new AtomicInteger();
        private final AtomicInteger stopCalls = new AtomicInteger();
        private final AtomicInteger sendCalls = new AtomicInteger();
        private volatile boolean running = false;

        CountingChannel(boolean startAtConstruction) {
            this.startAtConstruction = startAtConstruction;
        }

        @Override
        public String getName() {
            return "count";
        }

        @Override
        public void start() {
            if (startAtConstruction) {
                running = true;
            }
            startCalls.incrementAndGet();
            running = true;
        }

        @Override
        public void stop() {
            stopCalls.incrementAndGet();
            running = false;
        }

        @Override
        public void send(OutboundMessage message) {
            sendCalls.incrementAndGet();
        }

        @Override
        public boolean isRunning() {
            return running;
        }
    }

    private static class FailedDispatchChannel extends CountingChannel {
        FailedDispatchChannel() {
            super(false);
        }

        @Override
        public void send(OutboundMessage message) {
            throw new RuntimeException("send failure");
        }
    }

    private static class ThrowingStartChannel extends CountingChannel {
        ThrowingStartChannel() {
            super(false);
        }

        @Override
        public void start() {
            throw new RuntimeException("start failure");
        }
    }

    private static class FailingStopChannel extends CountingChannel {
        FailingStopChannel() {
            super(false);
        }

        @Override
        public void stop() {
            throw new RuntimeException("stop failure");
        }

    }

    private static <T> T withMutedChannelManagerLogs(CheckedSupplier<T> supplier) throws Exception {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        PrintStream mutedOutput = new PrintStream(sink);
        System.setOut(mutedOutput);
        System.setErr(mutedOutput);

        try {
            return supplier.get();
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
            mutedOutput.close();
        }
    }

    @FunctionalInterface
    private interface CheckedSupplier<T> {
        T get() throws Exception;
    }
}
