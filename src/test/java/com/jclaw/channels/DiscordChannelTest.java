package com.jclaw.channels;

import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import com.jclaw.voice.GroqTranscriber;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DiscordChannelTest {

    @Test
    void testAudioAttachmentDetectionByContentType() {
        Config.DiscordConfig config = new Config.DiscordConfig(true, "token", List.of());
        DiscordChannel channel = new DiscordChannel(config, new MessageBus());

        Message.Attachment audio = mock(Message.Attachment.class);
        when(audio.getContentType()).thenReturn("audio/mpeg");
        when(audio.getFileName()).thenReturn("file.ogg");
        assertTrue(channel.isAudioAttachment(audio));

        Message.Attachment mp3 = mock(Message.Attachment.class);
        when(mp3.getContentType()).thenReturn("text/plain");
        when(mp3.getFileName()).thenReturn("voice.MP3");
        assertTrue(channel.isAudioAttachment(mp3));

        Message.Attachment none = mock(Message.Attachment.class);
        when(none.getContentType()).thenReturn("text/plain");
        when(none.getFileName()).thenReturn("doc.txt");
        assertFalse(channel.isAudioAttachment(none));
    }

    @Test
    void testAudioAttachmentDetectionRejectsNonAudioContent() {
        Config.DiscordConfig config = new Config.DiscordConfig(true, "token", List.of());
        DiscordChannel channel = new DiscordChannel(config, new MessageBus());

        Message.Attachment text = mock(Message.Attachment.class);
        when(text.getContentType()).thenReturn("text/plain");
        when(text.getFileName()).thenReturn("note.txt");
        assertFalse(channel.isAudioAttachment(text));
    }

    @Test
    void testExtensionFromFilenameAndAttachmentDownload() {
        Config.DiscordConfig config = new Config.DiscordConfig(true, "token", List.of());
        DiscordChannel channel = new DiscordChannel(config, new MessageBus());

        assertEquals("mp3", channel.extensionFromFilename("song.mp3", "bin"));
        assertEquals("bin", channel.extensionFromFilename("song", "bin"));
        assertEquals("bin", channel.extensionFromFilename(null, "bin"));

        Message.Attachment missing = mock(Message.Attachment.class);
        when(missing.getUrl()).thenReturn("");
        when(missing.getFileName()).thenReturn("song.mp3");
        assertNull(channel.downloadAttachmentToTemp(missing));
    }

    @Test
    void testTranscriptionMethodBehavior() throws IOException {
        Config.DiscordConfig config = new Config.DiscordConfig(true, "token", List.of());
        DiscordChannel channel = new DiscordChannel(config, new MessageBus());

        assertEquals("[audio: clip.wav]", channel.transcribeDiscordAudio(null, "clip.wav"));
        assertEquals("[audio: clip.wav]", channel.transcribeDiscordAudio("  ", "clip.wav"));

        GroqTranscriber unavailable = mock(GroqTranscriber.class);
        when(unavailable.isAvailable()).thenReturn(false);
        channel.setTranscriber(unavailable);
        assertEquals("[audio: clip.wav]", channel.transcribeDiscordAudio("C:\\does_not_exist", "clip.wav"));

        GroqTranscriber transcriber = mock(GroqTranscriber.class);
        when(transcriber.isAvailable()).thenReturn(true);
        when(transcriber.transcribe("local-audio-file"))
            .thenReturn(new GroqTranscriber.TranscriptionResult("hello", "en", 1.0));
        channel.setTranscriber(transcriber);
        assertEquals("[audio transcription: hello]", channel.transcribeDiscordAudio("local-audio-file", "clip.wav"));

        when(transcriber.transcribe("local-bad-file"))
            .thenThrow(new IllegalStateException("bad"));
        assertEquals("[audio: clip.wav (transcription failed)]", channel.transcribeDiscordAudio("local-bad-file", "clip.wav"));
    }

    @Test
    void testAppendLineAndContentHelpers() {
        Config.DiscordConfig config = new Config.DiscordConfig(true, "token", List.of());
        DiscordChannel channel = new DiscordChannel(config, new MessageBus());

        StringBuilder base = new StringBuilder();
        channel.appendLine(base, "first");
        channel.appendLine(base, "second");
        assertEquals("first\nsecond", base.toString());

        assertEquals("tail", channel.appendContent("", "tail"));
        assertEquals("head\ntail", channel.appendContent("head", "tail"));

        StringBuilder blankLineBuilder = new StringBuilder("first");
        channel.appendLine(blankLineBuilder, "");
        channel.appendLine(blankLineBuilder, " ");
        channel.appendLine(blankLineBuilder, null);
        assertEquals("first", blankLineBuilder.toString());
    }

    @Test
    void testAsBooleanAndToStringHelpers() {
        Config.DiscordConfig config = new Config.DiscordConfig(true, "token", List.of());
        DiscordChannel channel = new DiscordChannel(config, new MessageBus());

        assertTrue(channel.asBoolean(Boolean.TRUE));
        assertFalse(channel.asBoolean(Boolean.FALSE));
        assertTrue(channel.asBoolean("true"));
        assertFalse(channel.asBoolean("not-a-boolean"));
        assertEquals("abc", channel.asString("abc"));
        assertNull(channel.asString(null));
    }

    @Test
    void testSendIsIgnoredWhenChannelNotRunning() {
        Config.DiscordConfig config = new Config.DiscordConfig(true, "token", List.of());
        DiscordChannel channel = new DiscordChannel(config, new MessageBus());

        OutboundMessage notRunning = new OutboundMessage("discord", "chat-1", "hello", null);
        assertDoesNotThrow(() -> channel.send(notRunning));
    }

    @Test
    void testBuildEmbedIncludesKnownFields() {
        Config.DiscordConfig config = new Config.DiscordConfig(true, "token", List.of());
        DiscordChannel channel = new DiscordChannel(config, new MessageBus());

        List<Map<String, Object>> fields = new ArrayList<>();
        fields.add(Map.of(
            "name", "Language",
            "value", "en",
            "inline", true
        ));
        fields.add(Map.of(
            "name", "Ignored",
            "value", "bad inline",
            "inline", "not-boolean"
        ));

        MessageEmbed embed = channel.buildEmbed(Map.of(
            "title", "Hello",
            "description", "World",
            "url", "https://example.com",
            "color", "#00ff00",
            "footer", "footer-text",
            "image", "https://example.com/image.png",
            "thumbnail", "https://example.com/thumb.png",
            "fields", fields
        ));

        assertEquals("Hello", embed.getTitle());
        assertEquals("World", embed.getDescription());
        assertEquals("https://example.com", embed.getUrl());
        assertEquals("footer-text", embed.getFooter().getText());
        assertEquals(2, embed.getFields().size());
        assertEquals("Language", embed.getFields().get(0).getName());
        assertEquals("en", embed.getFields().get(0).getValue());
    }

    @Test
    void testSendWithMalformedMetadataIsIgnored() {
        Config.DiscordConfig config = new Config.DiscordConfig(true, "token", List.of());
        DiscordChannel channel = new DiscordChannel(config, new MessageBus());
        setRunning(channel, true);

        OutboundMessage malformedEmbed = new OutboundMessage(
            "discord",
            "chat-1",
            "Payload",
            Map.of("embed", "not-a-map")
        );
        assertDoesNotThrow(() -> channel.send(malformedEmbed));

        OutboundMessage malformedAttachment = new OutboundMessage(
            "discord",
            "chat-2",
            "Payload",
            Map.of("file_path", 42)
        );
        assertDoesNotThrow(() -> channel.send(malformedAttachment));
    }

    @Test
    void testSendWithMissingDiscordChannelIsIgnored() {
        Config.DiscordConfig config = new Config.DiscordConfig(true, "token", List.of());
        DiscordChannel channel = new DiscordChannel(config, new MessageBus());
        setRunning(channel, true);
        setJda(channel, mock(JDA.class));

        OutboundMessage outbound = new OutboundMessage("discord", "missing-chat", "Payload", null);
        assertDoesNotThrow(() -> channel.send(outbound));
    }

    @Test
    void testSendSkipsMissingFilePathForFileMetadata() {
        Config.DiscordConfig config = new Config.DiscordConfig(true, "token", List.of());
        DiscordChannel channel = new DiscordChannel(config, new MessageBus());
        JDA jda = mock(JDA.class);
        MessageChannel messageChannel = mock(MessageChannel.class);
        when(jda.getChannelById(MessageChannel.class, "chat-1")).thenReturn(messageChannel);
        setRunning(channel, true);
        setJda(channel, jda);

        OutboundMessage outbound = new OutboundMessage(
            "discord",
            "chat-1",
            "Payload",
            Map.of("file_path", "/tmp/missing_file.bin")
        );
        assertDoesNotThrow(() -> channel.send(outbound));
        verifyNoInteractions(messageChannel);
    }

    @Test
    void testSendWithInvalidEmbedColorLogsAndSkips() {
        Config.DiscordConfig config = new Config.DiscordConfig(true, "token", List.of());
        DiscordChannel channel = new DiscordChannel(config, new MessageBus());
        JDA jda = mock(JDA.class);
        MessageChannel messageChannel = mock(MessageChannel.class);
        when(jda.getChannelById(MessageChannel.class, "chat-1")).thenReturn(messageChannel);
        setRunning(channel, true);
        setJda(channel, jda);

        OutboundMessage outbound = new OutboundMessage(
            "discord",
            "chat-1",
            "Payload",
            Map.of("embed", Map.of("color", "not-a-color", "title", "Oops"))
        );
        assertDoesNotThrow(() -> channel.send(outbound));
        verifyNoInteractions(messageChannel);
    }

    @Test
    void testSendSkipsWhenRunningButJdaMissing() {
        Config.DiscordConfig config = new Config.DiscordConfig(true, "token", List.of());
        DiscordChannel channel = new DiscordChannel(config, new MessageBus());
        setRunning(channel, true);

        OutboundMessage outbound = new OutboundMessage("discord", "chat-1", "Payload", null);
        assertDoesNotThrow(() -> channel.send(outbound));
    }

    @Test
    void testIsRunningRequiresConnectedJdaStatus() {
        Config.DiscordConfig config = new Config.DiscordConfig(true, "token", List.of());
        DiscordChannel channel = new DiscordChannel(config, new MessageBus());
        JDA jda = mock(JDA.class);
        setRunning(channel, true);
        setJda(channel, jda);

        when(jda.getStatus()).thenReturn(JDA.Status.CONNECTED);
        assertTrue(channel.isRunning());

        when(jda.getStatus()).thenReturn(JDA.Status.DISCONNECTED);
        assertFalse(channel.isRunning());
    }

    private static void setRunning(DiscordChannel channel, boolean running) {
        channel.running = running;
    }

    private static void setJda(DiscordChannel channel, JDA jda) {
        try {
            var field = DiscordChannel.class.getDeclaredField("jda");
            field.setAccessible(true);
            field.set(channel, jda);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
