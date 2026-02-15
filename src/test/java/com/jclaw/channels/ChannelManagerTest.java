package com.jclaw.channels;

import com.jclaw.bus.MessageBus;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChannelManagerTest {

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
}
