package com.jclaw;

import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.channels.Channel;
import com.jclaw.channels.ChannelManager;
import com.jclaw.channels.TranscriberAwareChannel;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import com.jclaw.voice.GroqTranscriber;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class MainVoiceTranscriberWiringTest {

    @Test
    void testCreateGroqTranscriberReturnsNullWithoutApiKey() throws Exception {
        Config config = ConfigLoader.createDefault();
        Method method = Main.class.getDeclaredMethod("createGroqTranscriber", Config.class);
        method.setAccessible(true);

        Object transcriber = method.invoke(null, config);
        assertNull(transcriber);
    }

    @Test
    void testAttachVoiceTranscriberAttachesToSupportedChannels() throws Exception {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();
        ChannelManager manager = new ChannelManager(config, bus);

        StubTranscriberChannel telegram = new StubTranscriberChannel("telegram");
        StubTranscriberChannel discord = new StubTranscriberChannel("discord");
        StubTranscriberChannel slack = new StubTranscriberChannel("slack");

        manager.registerChannel("telegram", telegram);
        manager.registerChannel("discord", discord);
        manager.registerChannel("slack", slack);
        manager.registerChannel("whatsapp", new StubPlainChannel("whatsapp"));

        GroqTranscriber transcriber = new GroqTranscriber("test-key");
        Method method = Main.class.getDeclaredMethod("attachVoiceTranscriber", ChannelManager.class, GroqTranscriber.class);
        method.setAccessible(true);
        method.invoke(null, manager, transcriber);

        assertSame(transcriber, telegram.transcriber);
        assertSame(transcriber, discord.transcriber);
        assertSame(transcriber, slack.transcriber);

        bus.close();
    }

    private static class StubTranscriberChannel implements Channel, TranscriberAwareChannel {
        private final String name;
        private GroqTranscriber transcriber;

        private StubTranscriberChannel(String name) {
            this.name = name;
        }

        @Override
        public void setTranscriber(GroqTranscriber transcriber) {
            this.transcriber = transcriber;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public void start() {
        }

        @Override
        public void stop() {
        }

        @Override
        public void send(OutboundMessage message) {
        }

        @Override
        public boolean isRunning() {
            return false;
        }
    }

    private static class StubPlainChannel implements Channel {
        private final String name;

        private StubPlainChannel(String name) {
            this.name = name;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public void start() {
        }

        @Override
        public void stop() {
        }

        @Override
        public void send(OutboundMessage message) {
        }

        @Override
        public boolean isRunning() {
            return false;
        }
    }
}
