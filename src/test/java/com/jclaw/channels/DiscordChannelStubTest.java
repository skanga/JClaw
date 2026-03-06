package com.jclaw.channels;

import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DiscordChannelStubTest {

    @Test
    void sendReturnsWhenNotRunning() {
        DiscordChannel channel = new DiscordChannel(new Config.DiscordConfig(true, "token", null), new MessageBus());
        MessageChannel messageChannel = mock(MessageChannel.class);
        MessageCreateAction action = mock(MessageCreateAction.class);
        when(messageChannel.sendMessage(anyString())).thenReturn(action);
        channel.setJdaForTests(mockConnectedJda(messageChannel));

        channel.send(new OutboundMessage("discord", "chat", "hi", null, null));

        verifyNoInteractions(messageChannel);
    }

    @Test
    void sendReturnsWhenJdaMissing() {
        DiscordChannel channel = new DiscordChannel(new Config.DiscordConfig(true, "token", null), new MessageBus());
        channel.running = true;

        channel.send(new OutboundMessage("discord", "chat", "hi", null, null));

        assertFalse(channel.isRunning()); // running flag unchanged but method should not throw
    }

    @Test
    void sendWarnsWhenChannelMissing() {
        DiscordChannel channel = new DiscordChannel(new Config.DiscordConfig(true, "token", null), new MessageBus());
        JDA jda = mock(JDA.class);
        when(jda.getStatus()).thenReturn(JDA.Status.CONNECTED);
        when(jda.getChannelById(any(), anyString())).thenReturn(null);
        channel.setJdaForTests(jda);
        channel.running = true;

        channel.send(new OutboundMessage("discord", "chat", "hi", null, null));

        verify(jda, times(1)).getChannelById(any(), anyString());
    }

    @Test
    void sendSkipsInvalidEmbedPayload() {
        DiscordChannel channel = new DiscordChannel(new Config.DiscordConfig(true, "token", null), new MessageBus());
        MessageChannel messageChannel = mock(MessageChannel.class);
        MessageCreateAction action = mock(MessageCreateAction.class);
        when(messageChannel.sendMessage(anyString())).thenReturn(action);
        channel.setJdaForTests(mockConnectedJda(messageChannel));
        channel.running = true;

        channel.send(new OutboundMessage("discord", "chat", "hi", Map.of("embed", "oops"), null));

        verify(messageChannel, never()).sendMessage(anyString());
    }

    @Test
    void sendPlainMessageCallsChannel() {
        DiscordChannel channel = new DiscordChannel(new Config.DiscordConfig(true, "token", null), new MessageBus());
        MessageChannel messageChannel = mock(MessageChannel.class);
        MessageCreateAction action = mock(MessageCreateAction.class);
        when(messageChannel.sendMessage("hello")).thenReturn(action);
        doNothing().when(action).queue();
        channel.setJdaForTests(mockConnectedJda(messageChannel));
        channel.running = true;

        channel.send(new OutboundMessage("discord", "chat", "hello", null, null));

        verify(messageChannel, times(1)).sendMessage("hello");
    }

    private JDA mockConnectedJda(MessageChannel channel) {
        JDA jda = mock(JDA.class);
        when(jda.getStatus()).thenReturn(JDA.Status.CONNECTED);
        when(jda.getChannelById(eq(MessageChannel.class), anyString())).thenReturn(channel);
        return jda;
    }
}
