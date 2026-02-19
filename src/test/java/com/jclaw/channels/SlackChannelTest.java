package com.jclaw.channels;

import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import com.jclaw.voice.GroqTranscriber;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.slack.api.app_backend.slash_commands.payload.SlashCommandPayload;
import com.slack.api.methods.MethodsClient;
import com.slack.api.model.File;
import com.slack.api.model.event.MessageEvent;
import com.slack.api.methods.response.reactions.ReactionsAddResponse;
import com.slack.api.Slack;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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

        assertNotNull(channel);
        assertEquals("slack", channel.getName());
    }

    @Test
    void testAudioDetectionAndMetadataHelpers() {
        SlackChannel channel = new SlackChannel(
            new Config.SlackConfig(true, "xoxb", "xapp", Collections.emptyList()),
            messageBus
        );

        File audio = mock(File.class);
        when(audio.getMimetype()).thenReturn("audio/mp3");
        when(audio.getName()).thenReturn("audio.MP3");
        assertTrue(channel.isAudioFile(audio));

        File textFile = mock(File.class);
        when(textFile.getMimetype()).thenReturn("text/plain");
        when(textFile.getName()).thenReturn("note.mp3");
        assertTrue(channel.isAudioFile(textFile));

        assertEquals("clip", channel.fallbackFileName("clip"));
        assertEquals("audio", channel.fallbackFileName(""));
        assertEquals("bin", channel.extensionFromFilename("note", "bin"));
        assertEquals("dot", channel.extensionFromFilename(".dot", "bin"));

        assertEquals("hello", channel.appendContentLine("", "hello"));
        assertEquals("head\ntail", channel.appendContentLine("head", "tail"));
    }

    @Test
    void testHandleMessageWithMissingUserIsIgnored() {
        MessageBus mockBus = mock(MessageBus.class);
        SlackChannel channel = new SlackChannel(
            new Config.SlackConfig(true, "xoxb", "xapp", Collections.emptyList()),
            mockBus
        );
        MessageEvent event = mock(MessageEvent.class);
        when(event.getSubtype()).thenReturn(null);
        when(event.getBotId()).thenReturn(null);
        when(event.getUser()).thenReturn(null);
        when(event.getText()).thenReturn("hello");
        when(event.getChannel()).thenReturn("C1");
        when(event.getTs()).thenReturn("123");
        when(event.getFiles()).thenReturn(Collections.emptyList());
        when(event.getThreadTs()).thenReturn(null);

        channel.handleMessage(event, null);
        verify(mockBus, never()).publishInbound(any(InboundMessage.class));
    }

    @Test
    void testHandleMessageSkipsUnsupportedSubtype() throws Exception {
        SlackChannel channel = new SlackChannel(
            new Config.SlackConfig(true, "xoxb", "xapp", Collections.emptyList()),
            messageBus
        );
        MessageEvent event = mock(MessageEvent.class);
        when(event.getSubtype()).thenReturn("channel_joined");
        when(event.getBotId()).thenReturn(null);
        when(event.getUser()).thenReturn("U1");
        when(event.getChannel()).thenReturn("C1");
        when(event.getText()).thenReturn("hello");
        when(event.getTs()).thenReturn("123");
        when(event.getFiles()).thenReturn(Collections.emptyList());

        channel.handleMessage(event, null);
        assertNull(messageBus.consumeInbound(100, TimeUnit.MILLISECONDS));
    }

    @Test
    void testHandleMessageSkipsBotMessages() throws InterruptedException {
        SlackChannel channel = new SlackChannel(
            new Config.SlackConfig(true, "xoxb", "xapp", Collections.emptyList()),
            messageBus
        );

        MessageEvent event = mock(MessageEvent.class);
        when(event.getBotId()).thenReturn("B1");
        when(event.getSubtype()).thenReturn(null);
        when(event.getUser()).thenReturn("U1");
        when(event.getChannel()).thenReturn("C1");
        when(event.getText()).thenReturn("hello");
        when(event.getTs()).thenReturn("123");
        when(event.getFiles()).thenReturn(Collections.emptyList());

        channel.handleMessage(event, null);
        assertNull(messageBus.consumeInbound(100, TimeUnit.MILLISECONDS));
    }

    @Test
    void testHandleMessageWithTextAndNonAudioFileAddsFileMetadata() throws Exception {
        Config.SlackConfig config = new Config.SlackConfig(true, "xoxb", "xapp", Collections.emptyList());
        SlackChannel channel = new SlackChannel(config, messageBus);

        Slack slack = mock(Slack.class);
        MethodsClient methodsClient = mock(MethodsClient.class);
        when(slack.methods(any())).thenReturn(methodsClient);
        when(methodsClient.reactionsAdd(any(com.slack.api.methods.request.reactions.ReactionsAddRequest.class)))
            .thenReturn(mock(ReactionsAddResponse.class));
        setSlackClient(channel, slack);
        setUserName(channel, "U1", "alice");

        MessageEvent event = mock(MessageEvent.class);
        when(event.getSubtype()).thenReturn(null);
        when(event.getBotId()).thenReturn(null);
        when(event.getUser()).thenReturn("U1");
        when(event.getChannel()).thenReturn("C1");
        when(event.getText()).thenReturn("notes");
        when(event.getTs()).thenReturn("123");
        when(event.getThreadTs()).thenReturn(null);

        File file = mock(File.class);
        when(file.getId()).thenReturn("F2");
        when(file.getName()).thenReturn("report.txt");
        when(file.getMimetype()).thenReturn("text/plain");
        when(file.getUrlPrivateDownload()).thenReturn("");
        when(file.getUrlPrivate()).thenReturn("");

        when(event.getFiles()).thenReturn(Collections.singletonList(file));

        channel.handleMessage(event, null);

        InboundMessage inbound = messageBus.consumeInbound(500, TimeUnit.MILLISECONDS);
        assertNotNull(inbound);
        assertEquals("notes\n[file: report.txt]", inbound.content());
        assertEquals("C1", inbound.chatId());
        assertNotNull(inbound.metadata());
        assertTrue(inbound.metadata().containsKey("files"));
        assertFalse(channel.pendingResponses.containsKey("C1"));
    }

    @Test
    void testHandleMessageWithThreadedAudioFilePublishesChatThread() throws Exception {
        Config.SlackConfig config = new Config.SlackConfig(true, "xoxb", "xapp", Collections.emptyList());
        SlackChannel channel = new SlackChannel(config, messageBus);
        setUserName(channel, "U1", "alice");

        Slack slack = mock(Slack.class);
        MethodsClient methodsClient = mock(MethodsClient.class);
        when(slack.methods(any())).thenReturn(methodsClient);
        when(methodsClient.reactionsAdd(any(com.slack.api.methods.request.reactions.ReactionsAddRequest.class)))
            .thenReturn(mock(ReactionsAddResponse.class));
        setSlackClient(channel, slack);

        MessageEvent event = mock(MessageEvent.class);
        when(event.getSubtype()).thenReturn(null);
        when(event.getBotId()).thenReturn(null);
        when(event.getUser()).thenReturn("U1");
        when(event.getChannel()).thenReturn("C1");
        when(event.getText()).thenReturn("hello");
        when(event.getTs()).thenReturn("111");
        when(event.getThreadTs()).thenReturn("222");

        File audio = mock(File.class);
        when(audio.getId()).thenReturn("F1");
        when(audio.getName()).thenReturn("note.MP3");
        when(audio.getMimetype()).thenReturn("audio/mp3");
        when(audio.getUrlPrivateDownload()).thenReturn("");
        when(audio.getUrlPrivate()).thenReturn("");
        when(event.getFiles()).thenReturn(Collections.singletonList(audio));

        channel.handleMessage(event, null);

        InboundMessage inbound = messageBus.consumeInbound(500, TimeUnit.MILLISECONDS);
        assertNotNull(inbound);
        assertEquals("slack", inbound.channel());
        assertEquals("C1", inbound.chatId());
        assertEquals("hello\n[audio: note.MP3]", inbound.content());
        assertNotNull(inbound.metadata());
        assertEquals("222", inbound.metadata().get("thread_ts"));
        assertTrue(inbound.metadata().containsKey("files"));
        assertFalse(channel.pendingResponses.containsKey("C1/222"));
        assertTrue(channel.pendingAcks.containsKey("C1/222"));
    }

    @Test
    void testHandleSlashCommandDefaultsMissingTextAndPublishesMetadata() throws InterruptedException {
        Config.SlackConfig config = new Config.SlackConfig(true, "xoxb", "xapp", Collections.emptyList());
        SlackChannel channel = new SlackChannel(config, messageBus);

        SlashCommandPayload payload = mock(SlashCommandPayload.class);
        when(payload.getUserId()).thenReturn("U1");
        when(payload.getChannelId()).thenReturn("C1");
        when(payload.getText()).thenReturn("   ");
        when(payload.getCommand()).thenReturn("/jclaw");
        when(payload.getTriggerId()).thenReturn("t1");

        channel.handleSlashCommand(payload, null);

        InboundMessage inbound = messageBus.consumeInbound(1, TimeUnit.MILLISECONDS);
        assertNotNull(inbound);
        assertEquals("slack", inbound.channel());
        assertEquals("U1", inbound.senderId());
        assertEquals("C1", inbound.chatId());
        assertEquals("help", inbound.content());
        assertNotNull(inbound.metadata());
        assertEquals("true", inbound.metadata().get("is_command"));
        assertEquals("/jclaw", inbound.metadata().get("command"));
        assertEquals("t1", inbound.metadata().get("trigger_id"));
    }

    @Test
    void testHandleSlashCommandIsSkippedWhenNotAllowlisted() throws InterruptedException {
        SlackChannel channel = new SlackChannel(
            new Config.SlackConfig(true, "xoxb", "xapp", Arrays.asList("other")),
            messageBus
        );

        SlashCommandPayload payload = mock(SlashCommandPayload.class);
        when(payload.getUserId()).thenReturn("U1");
        when(payload.getChannelId()).thenReturn("C1");
        when(payload.getText()).thenReturn("help");
        when(payload.getCommand()).thenReturn("/jclaw");
        when(payload.getTriggerId()).thenReturn("t1");

        channel.handleSlashCommand(payload, null);

        InboundMessage inbound = messageBus.consumeInbound(1, TimeUnit.MILLISECONDS);
        assertNull(inbound);
    }

    @Test
    void testHandleSlashCommandSkipsWhenUserIdMissing() throws InterruptedException {
        SlackChannel channel = new SlackChannel(
            new Config.SlackConfig(true, "xoxb", "xapp", Collections.emptyList()),
            messageBus
        );

        SlashCommandPayload payload = mock(SlashCommandPayload.class);
        when(payload.getUserId()).thenReturn(null);
        when(payload.getChannelId()).thenReturn("C1");
        when(payload.getText()).thenReturn("help");
        when(payload.getCommand()).thenReturn("/jclaw");
        when(payload.getTriggerId()).thenReturn("t1");

        channel.handleSlashCommand(payload, null);
        assertNull(messageBus.consumeInbound(100, TimeUnit.MILLISECONDS));
    }

    @Test
    void testHandleMessageWithNullEventIsIgnored() throws InterruptedException {
        SlackChannel channel = new SlackChannel(
            new Config.SlackConfig(true, "xoxb", "xapp", Collections.emptyList()),
            messageBus
        );

        channel.handleMessage(null, null);
        assertNull(messageBus.consumeInbound(1, TimeUnit.MILLISECONDS));
    }

    @Test
    void testDownloadSlackFileWithNoDownloadUrlReturnsNull() {
        SlackChannel channel = new SlackChannel(
            new Config.SlackConfig(true, "xoxb", "xapp", Collections.emptyList()),
            messageBus
        );
        File file = mock(File.class);
        when(file.getUrlPrivateDownload()).thenReturn("");
        when(file.getUrlPrivate()).thenReturn("");
        when(file.getId()).thenReturn("F1");
        when(file.getName()).thenReturn("file.bin");

        assertNull(channel.downloadSlackFile(file));
    }

    @Test
    void testTranscribeSlackAudioBranches() throws IOException {
        SlackChannel channel = new SlackChannel(
            new Config.SlackConfig(true, "xoxb", "xapp", Collections.emptyList()),
            messageBus
        );

        assertEquals("[audio: clip.wav]", channel.transcribeSlackAudio(null, "clip.wav"));

        GroqTranscriber unavailable = mock(GroqTranscriber.class);
        when(unavailable.isAvailable()).thenReturn(false);
        setTranscriber(channel, unavailable);
        assertEquals("[audio: clip.wav]", channel.transcribeSlackAudio("local-audio", "clip.wav"));

        GroqTranscriber available = mock(GroqTranscriber.class);
        when(available.isAvailable()).thenReturn(true);
        when(available.transcribe("local-audio")).thenReturn(
            new GroqTranscriber.TranscriptionResult("spoken", "en", 1.0)
        );
        setTranscriber(channel, available);
        assertEquals("[voice transcription: spoken]", channel.transcribeSlackAudio("local-audio", "clip.wav"));

        when(available.transcribe("local-bad")).thenThrow(new IllegalStateException("down"));
        assertEquals("[audio: clip.wav (transcription failed)]", channel.transcribeSlackAudio("local-bad", "clip.wav"));
    }

    @Test
    void testPendingStatePruningRemovesExpiredEntries() {
        SlackChannel channel = new SlackChannel(
            new Config.SlackConfig(true, "xoxb", "xapp", Collections.emptyList()),
            messageBus
        );

        setPendingResponse(channel, "old", true);
        setPendingResponse(channel, "fresh", true);
        setPendingAck(channel, "old", "C1", "111");
        setPendingAck(channel, "fresh", "C1", "222");
        setPendingStateCreatedAt(channel, "old", 0L);
        setPendingStateCreatedAt(channel, "fresh", System.currentTimeMillis());

        channel.prunePendingState();

        assertFalse(channel.pendingResponses.containsKey("old"), "expired pending response should be pruned");
        assertTrue(channel.pendingResponses.containsKey("fresh"), "fresh pending response should remain");
        assertFalse(channel.pendingAcks.containsKey("old"), "expired pending ack should be pruned");
        assertTrue(channel.pendingAcks.containsKey("fresh"), "fresh pending ack should remain");
    }

    @Test
    void testSendWithMalformedMetadataIsIgnored() {
        SlackChannel channel = new SlackChannel(
            new Config.SlackConfig(true, "xoxb", "xapp", Collections.emptyList()),
            messageBus
        );
        setRunning(channel, true);
        setPendingResponse(channel, "chat-1", true);

        OutboundMessage malformed = new OutboundMessage(
            "slack",
            "chat-1",
            "hello",
            new HashMap<>(Map.of("embed", "not-a-map", "buttons", "bad"))
        );
        assertDoesNotThrow(() -> channel.send(malformed));
    }

    @Test
    void testHandleSlashCommandNotifiesResponderWhenInboundQueueIsFull() throws InterruptedException {
        MessageBus limitedBus = new MessageBus(1);
        assertTrue(
            limitedBus.publishInbound(new com.jclaw.bus.InboundMessage(
                "slack",
                "seed",
                "C1",
                "seed",
                null,
                "slack:C1",
                null
            ))
        );

        SlackChannel channel = new SlackChannel(
            new Config.SlackConfig(true, "xoxb", "xapp", Collections.emptyList()),
            limitedBus
        );
        AtomicReference<String> response = new AtomicReference<>();
        SlackChannel.MessageResponder responder = response::set;

        SlashCommandPayload payload = mock(SlashCommandPayload.class);
        when(payload.getUserId()).thenReturn("U1");
        when(payload.getChannelId()).thenReturn("C1");
        when(payload.getText()).thenReturn("hello");
        when(payload.getCommand()).thenReturn("/jclaw");
        when(payload.getTriggerId()).thenReturn("t1");

        channel.handleSlashCommand(payload, responder);

        assertEquals("JClaw is currently busy. Please retry your message.", response.get());
        var inbound = limitedBus.consumeInbound(100, TimeUnit.MILLISECONDS);
        assertNotNull(inbound);
        assertEquals("seed", inbound.senderId());
        assertNull(limitedBus.consumeInbound(50, TimeUnit.MILLISECONDS));
    }

    @Test
    void testSendUsesPendingResponseHandlerWhenAvailable() {
        SlackChannel channel = new SlackChannel(
            new Config.SlackConfig(true, "xoxb", "xapp", Collections.emptyList()),
            messageBus
        );
        setRunning(channel, true);

        AtomicReference<String> response = new AtomicReference<>();
        channel.pendingResponses.put("chat-1", response::set);

        channel.send(new OutboundMessage("slack", "chat-1", "hello", null));

        assertEquals("hello", response.get());
        assertFalse(channel.pendingResponses.containsKey("chat-1"));
    }

    private static void setTranscriber(SlackChannel channel, GroqTranscriber transcriber) {
        channel.setTranscriber(transcriber);
    }

    private static void setRunning(SlackChannel channel, boolean running) {
        channel.running = running;
    }

    private static void setPendingResponse(SlackChannel channel, String chatId, boolean markResponder) {
        InvocationHandler handler = (proxy, method, args) -> {
            if ("respond".equals(method.getName()) && markResponder) {
                return null;
            }
            return null;
        };
        SlackChannel.MessageResponder responder = (SlackChannel.MessageResponder) Proxy.newProxyInstance(
            SlackChannel.MessageResponder.class.getClassLoader(),
            new Class<?>[] { SlackChannel.MessageResponder.class },
            handler
        );
        channel.pendingResponses.put(chatId, responder);
    }

    private static void setPendingAck(SlackChannel channel, String chatId, String channelId, String timestamp) {
        channel.pendingAcks.put(chatId, new SlackChannel.MessageRef(channelId, timestamp));
    }

    private static void setPendingStateCreatedAt(SlackChannel channel, String chatId, long createdAt) {
        channel.pendingStateCreatedAt.put(chatId, createdAt);
    }

    private static void setSlackClient(SlackChannel channel, Slack slack) throws Exception {
        Field slackField = SlackChannel.class.getDeclaredField("slack");
        slackField.setAccessible(true);
        slackField.set(channel, slack);
    }

    private static void setUserName(SlackChannel channel, String userId, String username) throws Exception {
        Field cacheField = SlackChannel.class.getDeclaredField("userIdToUsername");
        cacheField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, String> cache = (Map<String, String>) cacheField.get(channel);
        cache.put(userId, username);
    }
}
