package com.jclaw.channels;

import com.jclaw.bus.MessageBus;
import com.jclaw.config.Config;
import com.jclaw.voice.GroqTranscriber;
import org.mockito.invocation.Invocation;
import org.junit.jupiter.api.Test;
import okhttp3.OkHttpClient;
import org.telegram.telegrambots.meta.api.objects.Document;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.photo.PhotoSize;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.concurrent.TimeUnit;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TelegramChannelTest {

    private static OkHttpClient getTelegramClient(Config.TelegramConfig config) throws Exception {
        TelegramChannel channel = new TelegramChannel(config, new MessageBus());
        return channel.getHttpClientForTests();
    }

    private static void assertProxyTarget(Config.TelegramConfig config, Proxy.Type expectedType, int expectedPort) throws Exception {
        OkHttpClient client = getTelegramClient(config);
        Proxy proxy = client.proxy();
        assertNotNull(proxy);
        assertEquals(expectedType, proxy.type());

        assertEquals("127.0.0.1", ((InetSocketAddress) proxy.address()).getHostString());
        assertEquals(expectedPort, ((InetSocketAddress) proxy.address()).getPort());
    }

    @Test
    void testConfiguredProxyIsAppliedToTelegramHttpClient() throws Exception {
        Config.TelegramConfig config = new Config.TelegramConfig(
            true,
            "123456:ABCDEF",
            "http://127.0.0.1:7890",
            List.of()
        );
        assertProxyTarget(config, Proxy.Type.HTTP, 7890);
    }

    @Test
    void testConfiguredProxyWithoutPortUsesDefaultPortByScheme() throws Exception {
        Config.TelegramConfig config = new Config.TelegramConfig(
            true,
            "123456:ABCDEF",
            "127.0.0.1",
            List.of()
        );
        assertProxyTarget(config, Proxy.Type.HTTP, 80);
    }

    @Test
    void testSocks5hProxyIsMappedToSocksType() throws Exception {
        Config.TelegramConfig config = new Config.TelegramConfig(
            true,
            "123456:ABCDEF",
            "socks5h://127.0.0.1:1085",
            List.of()
        );
        assertProxyTarget(config, Proxy.Type.SOCKS, 1085);
    }

    @Test
    void testUnsupportedTelegramProxySchemeIsRejected() {
        Config.TelegramConfig config = new Config.TelegramConfig(
            true,
            "123456:ABCDEF",
            "unsupported://127.0.0.1:8080",
            List.of()
        );

        assertThrows(IllegalArgumentException.class, () -> new TelegramChannel(config, new MessageBus()));
    }

    @Test
    void testProxyWithoutHostIsRejected() {
        Config.TelegramConfig config = new Config.TelegramConfig(
            true,
            "123456:ABCDEF",
            "http://:8080",
            List.of()
        );

        assertThrows(IllegalArgumentException.class, () -> new TelegramChannel(config, new MessageBus()));
    }

    @Test
    void testConfiguredProxyIsStrippedOfUnsupportedKeys() {
        Map<String, String> cases = Map.of(
            "http://127.0.0.1:7890?foo=bar",
            "7890",
            "socks://127.0.0.1",
            "1080"
        );
        cases.forEach((proxy, expected) -> {
            Config.TelegramConfig config = new Config.TelegramConfig(
                true,
                "123456:ABCDEF",
                proxy,
                List.of()
            );
            Proxy.Type expectedType = proxy.startsWith("socks") ? Proxy.Type.SOCKS : Proxy.Type.HTTP;
            try {
                assertProxyTarget(config, expectedType, Integer.parseInt(expected));
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
    }

    @Test
    void testHttpsAndSocksProxiesDefaultToExpectedPorts() throws Exception {
        Config.TelegramConfig https = new Config.TelegramConfig(
            true,
            "123456:ABCDEF",
            "https://127.0.0.1",
            List.of()
        );
        assertProxyTarget(https, Proxy.Type.HTTP, 443);

        Config.TelegramConfig socks = new Config.TelegramConfig(
            true,
            "123456:ABCDEF",
            "socks4://127.0.0.1",
            List.of()
        );
        assertProxyTarget(socks, Proxy.Type.SOCKS, 1080);
    }

    @Test
    void testInlineKeyboardBuilderParsesTextOnlyRowsAndSkipsInvalidButtons() throws Exception {
        TelegramChannel channel = new TelegramChannel(
            new Config.TelegramConfig(true, "123", "", List.of()),
            new MessageBus()
        );

        var payload = List.of(
            List.of(Map.of("text", "Good", "callback_data", "cb1")),
            List.of(Map.of("not", "button"))
        );

        Object result = invokeBuildInlineKeyboard(channel, payload);
        assertNotNull(result);
        assertTrue(result instanceof InlineKeyboardMarkup);
        assertEquals(1, ((InlineKeyboardMarkup) result).getKeyboard().size());
    }

    @Test
    void testTranscribeAudioContentHelperHandlesAvailableAndUnavailableTranscriber() throws Exception {
        TelegramChannel channel = new TelegramChannel(
            new Config.TelegramConfig(true, "123", "", List.of()),
            new MessageBus()
        );

        assertNull(invokeTranscribeAudioContent(channel, "local-voice", "voice"));

        GroqTranscriber unavailable = mock(GroqTranscriber.class);
        when(unavailable.isAvailable()).thenReturn(false);
        channel.setTranscriber(unavailable);
        assertNull(invokeTranscribeAudioContent(channel, "local-voice", "voice"));

        GroqTranscriber available = mock(GroqTranscriber.class);
        when(available.isAvailable()).thenReturn(true);
        when(available.transcribe("local-voice"))
            .thenReturn(new GroqTranscriber.TranscriptionResult("talk", "en", 1.0));
        channel.setTranscriber(available);
        assertEquals("[voice transcription: talk]", invokeTranscribeAudioContent(channel, "local-voice", "voice"));

        when(available.transcribe("bad-voice")).thenThrow(new IllegalStateException("down"));
        assertEquals("[voice (transcription failed)]", invokeTranscribeAudioContent(channel, "bad-voice", "voice"));

        when(available.transcribe("empty-voice"))
            .thenReturn(new GroqTranscriber.TranscriptionResult("  ", "en", 1.0));
        assertEquals("[voice]", invokeTranscribeAudioContent(channel, "empty-voice", "voice"));
    }

    @Test
    void testHandleUpdatePublishesTextMessageToInboundBus() throws Exception {
        MessageBus bus = new MessageBus();
        TelegramChannel channel = new TelegramChannel(
            new Config.TelegramConfig(true, "123", "", List.of()),
            bus
        );
        setBotForTests(channel);

        Update update = createTextUpdate("42", "alice", 100L, "hello");
        invokeHandleUpdate(channel, update);

        var inbound = bus.consumeInbound(1, TimeUnit.SECONDS);
        assertNotNull(inbound);
        assertEquals("telegram", inbound.channel());
        assertEquals("42", inbound.senderId());
        assertEquals("100", inbound.chatId());
        assertEquals("hello", inbound.content());
    }

    @Test
    void testHandleUpdateSkipsUpdateWithoutMessage() throws Exception {
        MessageBus bus = new MessageBus();
        TelegramChannel channel = new TelegramChannel(
            new Config.TelegramConfig(true, "123", "", List.of()),
            bus
        );

        Update update = mock(Update.class);
        when(update.hasMessage()).thenReturn(false);

        invokeHandleUpdate(channel, update);
        assertNull(bus.consumeInbound(100, TimeUnit.MILLISECONDS));
    }

    @Test
    void testHandleUpdateSkipsWhenMessageHasNoProcessableContent() throws Exception {
        MessageBus bus = new MessageBus();
        TelegramChannel channel = new TelegramChannel(
            new Config.TelegramConfig(true, "123", "", List.of()),
            bus
        );
        setBotForTests(channel);

        Update update = mock(Update.class);
        Message message = mock(Message.class);
        User user = mock(User.class);

        when(update.hasMessage()).thenReturn(true);
        when(update.getMessage()).thenReturn(message);
        when(message.getFrom()).thenReturn(user);
        when(user.getId()).thenReturn(55L);
        when(user.getUserName()).thenReturn("alice");
        when(message.getChatId()).thenReturn(100L);
        when(message.hasText()).thenReturn(false);
        when(message.hasPhoto()).thenReturn(false);
        when(message.hasDocument()).thenReturn(false);
        when(message.hasVoice()).thenReturn(false);
        when(message.hasVideo()).thenReturn(false);
        when(message.hasAudio()).thenReturn(false);

        invokeHandleUpdate(channel, update);

        assertNull(bus.consumeInbound(100, TimeUnit.MILLISECONDS));
    }

    @Test
    void testHandleUpdatePublishesPhotoMessageContent() throws Exception {
        MessageBus bus = new MessageBus();
        TelegramChannel channel = new TelegramChannel(
            new Config.TelegramConfig(true, "123", "", List.of()),
            bus
        );
        Object botClient = setBotForTests(channel);

        Update update = createMediaUpdate(
            "42",
            "alice",
            100L,
            false,
            true,
            false,
            false,
            false,
            false
        );
        PhotoSize photo = mock(PhotoSize.class);
        when(photo.getFileId()).thenReturn("photo-id");
        when(photo.getFileSize()).thenReturn(321);
        when(update.getMessage().getPhoto()).thenReturn(List.of(photo));

        invokeHandleUpdate(channel, update);

        var inbound = bus.consumeInbound(1, TimeUnit.SECONDS);
        assertNotNull(inbound);
        assertEquals("[Photo]", inbound.content());
        assertEquals("telegram", inbound.channel());
        assertEquals("42", inbound.senderId());
        assertEquals("100", inbound.chatId());
        assertNull(inbound.metadata());
        assertTrue(countInvocations(botClient, "sendMessage") >= 1);
        assertNull(bus.consumeInbound(100, TimeUnit.MILLISECONDS));
    }

    @Test
    void testHandleUpdatePublishesDocumentContentWithCaption() throws Exception {
        MessageBus bus = new MessageBus();
        TelegramChannel channel = new TelegramChannel(
            new Config.TelegramConfig(true, "123", "", List.of()),
            bus
        );
        setBotForTests(channel);

        Update update = createMediaUpdate(
            "44",
            "alice",
            202L,
            false,
            false,
            true,
            false,
            false,
            false
        );
        Document document = mock(Document.class);
        when(document.getFileId()).thenReturn("doc-id");
        when(document.getFileName()).thenReturn("report.pdf");
        when(update.getMessage().getDocument()).thenReturn(document);
        when(update.getMessage().getCaption()).thenReturn("notes");

        invokeHandleUpdate(channel, update);

        var inbound = bus.consumeInbound(1, TimeUnit.SECONDS);
        assertNotNull(inbound);
        assertEquals("notes [File: report.pdf]", inbound.content());
        assertNull(inbound.metadata());
    }

    @Test
    void testHandleUpdateUsesPlaceholderEditWhenBusyAndPlaceholderAvailable() throws Exception {
        MessageBus bus = new MessageBus(1);
        assertTrue(bus.publishInbound(new com.jclaw.bus.InboundMessage(
            "telegram", "seed", "99", "seed", null, "telegram:99", null
        )));

        TelegramChannel channel = new TelegramChannel(
            new Config.TelegramConfig(true, "123", "", List.of()),
            bus
        );
        Object botClient = setBotForTests(channel);
        setPlaceholder(channel, "99", 77);

        Update update = createTextUpdate("11", "alice", 99L, "full");
        invokeHandleUpdate(channel, update);

        assertTrue(countInvocations(botClient, "editMessage") >= 1);
        var inbound = bus.consumeInbound(200, TimeUnit.MILLISECONDS);
        assertNotNull(inbound);
        assertEquals("seed", inbound.senderId());
        assertNull(bus.consumeInbound(100, TimeUnit.MILLISECONDS));
    }

    @Test
    void testHandleUpdateNotifiesBusyWhenInboundQueueIsFull() throws Exception {
        MessageBus bus = new MessageBus(1);
        assertTrue(bus.publishInbound(new com.jclaw.bus.InboundMessage(
            "telegram", "seed", "seed", "seed", null, "telegram:seed", null
        )));
        TelegramChannel channel = new TelegramChannel(
            new Config.TelegramConfig(true, "123", "", List.of()),
            bus
        );
        Object botClient = setBotForTests(channel);

        Update update = createTextUpdate("7", "bob", 101L, "full");
        invokeHandleUpdate(channel, update);

        assertTrue(countInvocations(botClient, "sendMessage") >= 1);
        var inbound = bus.consumeInbound(200, TimeUnit.MILLISECONDS);
        assertNotNull(inbound);
        assertEquals("seed", inbound.senderId());
        assertNull(bus.consumeInbound(100, TimeUnit.MILLISECONDS));
    }

    private static Object invokeBuildInlineKeyboard(TelegramChannel channel, Object keyboardPayload) throws Exception {
        Method method = TelegramChannel.class.getDeclaredMethod("buildInlineKeyboard", Object.class);
        method.setAccessible(true);
        return method.invoke(channel, keyboardPayload);
    }

    private static String invokeTranscribeAudioContent(TelegramChannel channel, String path, String label) throws Exception {
        Method method = TelegramChannel.class.getDeclaredMethod("transcribeAudioContent", String.class, String.class);
        method.setAccessible(true);
        return (String) method.invoke(channel, path, label);
    }

    private static void invokeHandleUpdate(TelegramChannel channel, Update update) throws Exception {
        Method method = TelegramChannel.class.getDeclaredMethod("handleUpdate", Update.class);
        method.setAccessible(true);
        method.invoke(channel, update);
    }

    private static Update createTextUpdate(String senderId, String username, long chatId, String content) {
        Update update = mock(Update.class);
        Message message = mock(Message.class);
        User user = mock(User.class);

        when(update.hasMessage()).thenReturn(true);
        when(update.getMessage()).thenReturn(message);

        when(message.getFrom()).thenReturn(user);
        when(user.getId()).thenReturn(Long.parseLong(senderId));
        when(user.getUserName()).thenReturn(username);

        when(message.getChatId()).thenReturn(chatId);
        when(message.hasText()).thenReturn(true);
        when(message.getText()).thenReturn(content);

        when(message.hasPhoto()).thenReturn(false);
        when(message.hasDocument()).thenReturn(false);
        when(message.hasVoice()).thenReturn(false);
        when(message.hasVideo()).thenReturn(false);
        when(message.hasAudio()).thenReturn(false);

        return update;
    }

    private static Update createMediaUpdate(
        String senderId,
        String username,
        long chatId,
        boolean hasText,
        boolean hasPhoto,
        boolean hasDocument,
        boolean hasVoice,
        boolean hasVideo,
        boolean hasAudio
    ) {
        Update update = mock(Update.class);
        Message message = mock(Message.class);
        User user = mock(User.class);

        when(update.hasMessage()).thenReturn(true);
        when(update.getMessage()).thenReturn(message);
        when(message.getFrom()).thenReturn(user);
        when(user.getId()).thenReturn(Long.parseLong(senderId));
        when(user.getUserName()).thenReturn(username);
        when(message.getChatId()).thenReturn(chatId);

        when(message.hasText()).thenReturn(hasText);
        when(message.getText()).thenReturn(hasText ? "text" : "");
        when(message.hasPhoto()).thenReturn(hasPhoto);
        when(message.hasDocument()).thenReturn(hasDocument);
        when(message.hasVoice()).thenReturn(hasVoice);
        when(message.hasVideo()).thenReturn(hasVideo);
        when(message.hasAudio()).thenReturn(hasAudio);
        when(message.getDocument()).thenReturn(null);
        when(message.getVoice()).thenReturn(null);
        when(message.getVideo()).thenReturn(null);
        when(message.getAudio()).thenReturn(null);
        when(message.getCaption()).thenReturn("");
        return update;
    }

    private static Object setBotForTests(TelegramChannel channel) throws Exception {
        Class<?> wrapperType = Class.forName("com.jclaw.channels.TelegramChannel$TelegramBotWrapper");
        Object botWrapper = mock(wrapperType);

        Field botField = TelegramChannel.class.getDeclaredField("bot");
        botField.setAccessible(true);
        botField.set(channel, botWrapper);

        return botWrapper;
    }

    private static void setPlaceholder(TelegramChannel channel, String chatId, int messageId) throws Exception {
        Field placeholdersField = TelegramChannel.class.getDeclaredField("placeholders");
        placeholdersField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, Integer> placeholders = (Map<String, Integer>) placeholdersField.get(channel);
        placeholders.put(chatId, messageId);
    }

    private static long countInvocations(Object target, String methodName) {
        return org.mockito.Mockito.mockingDetails(target).getInvocations().stream()
            .filter((Invocation invocation) -> invocation.getMethod().getName().equals(methodName))
            .count();
    }
}
