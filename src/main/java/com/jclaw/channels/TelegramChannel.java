package com.jclaw.channels;

import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessagePublishException;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import com.jclaw.util.HttpClientSupport;
import com.jclaw.util.OkHttpClients;
import com.jclaw.util.JsonMappers;
import com.jclaw.util.TextUtils;
import com.jclaw.util.RequestIds;
import com.jclaw.voice.GroqTranscriber;
import okhttp3.OkHttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.methods.ActionType;
import org.telegram.telegrambots.meta.api.methods.GetFile;
import org.telegram.telegrambots.meta.api.methods.send.SendChatAction;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.photo.PhotoSize;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.client.okhttp.OkHttpTelegramClient;
import org.telegram.telegrambots.longpolling.BotSession;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.longpolling.interfaces.LongPollingUpdateConsumer;
import org.telegram.telegrambots.meta.generics.TelegramClient;

import java.io.File;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.Proxy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.time.Duration;

/**
 * Telegram bot channel integration
 */
public class TelegramChannel extends AbstractChannel implements TranscriberAwareChannel {
    private static final Logger log = LoggerFactory.getLogger(TelegramChannel.class);

    private final String botToken;
    private TelegramBotWrapper bot;
    private final TelegramBotsLongPollingApplication botsApplication;
    private final OkHttpClient httpClient;
    private final Map<String, Integer> placeholders = new ConcurrentHashMap<>(); // chatId -> messageId
    private volatile GroqTranscriber transcriber;
    private volatile BotSession botSession;

    /**
     * Inner class that handles Telegram library integration
     */
    class TelegramBotWrapper implements LongPollingUpdateConsumer {
        private final TelegramClient client;
        private final OkHttpClient httpClient;

        TelegramBotWrapper(String token, OkHttpClient httpClient) {
            this.client = new OkHttpTelegramClient(httpClient, token);
            this.httpClient = httpClient;
        }

        @Override
        public void consume(List<Update> updates) {
            for (Update update : updates) {
                if (update != null) {
                    TelegramChannel.this.handleUpdate(update);
                }
            }
        }

        public OkHttpClient getHttpClient() {
            return httpClient;
        }

        public String getFileUrl(GetFile getFile) throws TelegramApiException {
            org.telegram.telegrambots.meta.api.objects.File file = client.execute(getFile);
            if (file == null) {
                throw new TelegramApiException("Telegram getFile request returned null");
            }
            return "https://api.telegram.org/file/bot" + botToken + "/" + file.getFilePath();
        }

        public Message sendMessage(SendMessage message) throws TelegramApiException {
            return client.execute(message);
        }

        public void sendChatAction(SendChatAction chatAction) throws TelegramApiException {
            client.execute(chatAction);
        }

        public void sendPhoto(SendPhoto photo) throws TelegramApiException {
            client.execute(photo);
        }

        public void sendDocument(SendDocument document) throws TelegramApiException {
            client.execute(document);
        }

        public void editMessage(EditMessageText edit) throws TelegramApiException {
            client.execute(edit);
        }
    }

    public TelegramChannel(Config.TelegramConfig config, MessageBus messageBus) {
        super(messageBus, config.allowFrom());
        this.botToken = config.token();
        this.httpClient = createHttpClient(config.proxy());
        this.botsApplication = new TelegramBotsLongPollingApplication(
            JsonMappers::json,
            () -> this.httpClient
        );
        this.bot = new TelegramBotWrapper(config.token(), this.httpClient);
    }

    void setBotForTests(TelegramBotWrapper bot) {
        this.bot = bot;
    }

    void setBotForTests(Object bot) {
        if (bot instanceof TelegramBotWrapper typedBot) {
            this.bot = typedBot;
            return;
        }
        if (bot == null) {
            this.bot = null;
            return;
        }
        throw new IllegalArgumentException("Unsupported bot type for tests: " + bot.getClass());
    }

    void putPlaceholderForTest(String chatId, Integer messageId) {
        placeholders.put(chatId, messageId);
    }

    Object buildInlineKeyboardForTest(Object payload) {
        return buildInlineKeyboard(payload);
    }

    String transcribeAudioContentForTest(String localPath, String mediaLabel) {
        return transcribeAudioContent(localPath, mediaLabel);
    }

    void handleUpdateForTest(Update update) {
        handleUpdate(update);
    }

    private static OkHttpClient createHttpClient(String proxyValue) {
        OkHttpClient.Builder builder = HttpClientSupport.applyResponseLimits(
            OkHttpClients.pooledBuilder(),
            HttpClientSupport.DEFAULT_MAX_RESPONSE_BYTES,
            Duration.ofSeconds(30),
            Duration.ofSeconds(60),
            Duration.ofSeconds(120)
        );
        configureProxy(builder, proxyValue);
        return builder.build();
    }

    private static void configureProxy(OkHttpClient.Builder builder, String proxyValue) {
        if (proxyValue == null || proxyValue.isBlank()) {
            return;
        }

        URI proxyUri = parseProxyUri(proxyValue);
        String host = proxyUri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Invalid Telegram proxy URL: " + proxyValue);
        }

        String scheme = proxyUri.getScheme() == null ? "http" : proxyUri.getScheme().toLowerCase(Locale.ROOT);
        int port = switch (scheme) {
            case "http" -> 80;
            case "https" -> 443;
            case "socks4", "socks", "socks5", "socks5h" -> 1080;
            default -> 0;
        };
        if (proxyUri.getPort() > 0) {
            port = proxyUri.getPort();
        }

        if (port <= 0) {
            throw new IllegalArgumentException("Invalid Telegram proxy URL: " + proxyValue);
        }

        Proxy.Type proxyType = switch (scheme) {
            case "http", "https" -> Proxy.Type.HTTP;
            case "socks4", "socks", "socks5", "socks5h" -> Proxy.Type.SOCKS;
            default -> throw new IllegalArgumentException("Unsupported Telegram proxy scheme: " + scheme);
        };

        builder.proxy(new Proxy(proxyType, new InetSocketAddress(host, port)));
    }

    private static URI parseProxyUri(String proxyValue) {
        String trimmed = proxyValue.strip();
        String candidate = trimmed.contains("://") ? trimmed : "http://" + trimmed;
        try {
            return new URI(candidate);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid Telegram proxy URL: " + proxyValue, e);
        }
    }

    @Override
    public String getName() {
        return "telegram";
    }

    @Override
    public void setTranscriber(GroqTranscriber transcriber) {
        this.transcriber = transcriber;
    }

    private void handleUpdate(Update update) {
        if (!update.hasMessage()) {
            return;
        }

        Message message = update.getMessage();
        String userIdStr = String.valueOf(message.getFrom().getId());
        String username = message.getFrom().getUserName();

        // Check allowlist using base class method
        if (!isAllowed(userIdStr, username)) {
            return;
        }

        String chatId = String.valueOf(message.getChatId());
        String content = null;
        String mediaUrl = null;
        String mediaType = null;
        String localMediaPath = null;

        // Handle text messages
        if (message.hasText()) {
            content = message.getText();
        }

        // Handle photos
        if (message.hasPhoto()) {
            List<PhotoSize> photos = message.getPhoto();
            PhotoSize largestPhoto = photos.stream()
                .max(Comparator.comparing(PhotoSize::getFileSize))
                .orElse(null);

            if (largestPhoto != null) {
                mediaUrl = getFileUrl(largestPhoto.getFileId());
                mediaType = "photo";
                if (message.getCaption() != null && !message.getCaption().isEmpty()) {
                    content = message.getCaption();
                } else {
                    content = "[Photo]";
                }
            }
        }

        // Handle documents/files
        if (message.hasDocument()) {
            mediaUrl = getFileUrl(message.getDocument().getFileId());
            mediaType = "document";
            String fileName = message.getDocument().getFileName();
            if (message.getCaption() != null && !message.getCaption().isEmpty()) {
                content = message.getCaption() + " [File: " + fileName + "]";
            } else {
                content = "[Document: " + fileName + "]";
            }
        }

        // Handle voice messages
        if (message.hasVoice()) {
            mediaUrl = getFileUrl(message.getVoice().getFileId());
            mediaType = "voice";
            content = "[voice]";

            if (mediaUrl != null) {
                localMediaPath = MediaDownloader.downloadToTemp(mediaUrl, "ogg");
                if (localMediaPath != null) {
                    String transcription = transcribeAudioContent(localMediaPath, "voice");
                    if (transcription != null) {
                        content = transcription;
                    }
                }
            }
        }

        // Handle video
        if (message.hasVideo()) {
            mediaUrl = getFileUrl(message.getVideo().getFileId());
            mediaType = "video";
            if (message.getCaption() != null && !message.getCaption().isEmpty()) {
                content = message.getCaption();
            } else {
                content = "[Video]";
            }
        }

        // Handle audio
        if (message.hasAudio()) {
            mediaUrl = getFileUrl(message.getAudio().getFileId());
            mediaType = "audio";
            String title = message.getAudio().getTitle();
            content = "[Audio: " + (title != null ? title : "untitled") + "]";
            if (mediaUrl != null) {
                localMediaPath = MediaDownloader.downloadToTemp(mediaUrl, "mp3");
            }
        }

        // Skip if no content
        if (content == null) {
            log.debug("Skipping message with no processable content");
            return;
        }

        // Send typing indicator (matches Go behavior)
        try {
            SendChatAction chatAction = new SendChatAction(chatId, ActionType.TYPING.toString());
            bot.sendChatAction(chatAction);
        } catch (TelegramApiException e) {
            log.debug("Failed to send typing indicator", e);
        }

        // Send "Thinking..." placeholder message (matches Go behavior)
        try {
            SendMessage placeholder = new SendMessage(chatId, "Thinking...");
            Message sentPlaceholder = bot.sendMessage(placeholder);
            if (sentPlaceholder != null) {
                placeholders.put(chatId, sentPlaceholder.getMessageId());
                log.debug("Sent thinking placeholder for chat {}", chatId);
            }
        } catch (TelegramApiException e) {
            log.debug("Failed to send thinking placeholder", e);
        }

        // Build metadata
        Map<String, Object> metadata = new HashMap<>();
        if (mediaUrl != null) {
            metadata.put("media_url", mediaUrl);
            metadata.put("media_type", mediaType);

            if (localMediaPath != null) {
                metadata.put("local_file_path", localMediaPath);
            }
        }

        // Publish to message bus
        InboundMessage inbound = new InboundMessage(
            "telegram",
            userIdStr,
            chatId,
            content,
            metadata.isEmpty() ? null : metadata,
            "telegram:" + chatId,
            null,
            RequestIds.newId()
        );

        try {
            messageBus.publishInboundOrThrow(inbound);
        } catch (MessagePublishException e) {
            InboundQueuePolicy.notifyInboundQueueRejected(
                log,
                "telegram",
                chatId,
                InboundQueuePolicy.BUSY_MESSAGE,
                () -> notifyInboundPublishFailure(chatId)
            );
        }
    }

    /**
     * Get file URL from Telegram
     */
    private String getFileUrl(String fileId) {
        try {
            GetFile getFile = new GetFile(fileId);
            return bot.getFileUrl(getFile);
        } catch (TelegramApiException e) {
            log.error("Failed to get file URL", e);
            return null;
        }
    }

    private void notifyInboundPublishFailure(String chatId) {
        notifyInboundPublishFailure(chatId, InboundQueuePolicy.BUSY_MESSAGE);
    }

    private void notifyInboundPublishFailure(String chatId, String message) {
        try {
            Integer placeholderId = placeholders.remove(chatId);
            String failureMessage = InboundQueuePolicy.formatBusyMessage(message);

            if (placeholderId != null) {
                EditMessageText editMessage = new EditMessageText(chatId);
                editMessage.setChatId(chatId);
                editMessage.setMessageId(placeholderId);
                editMessage.setText(failureMessage);
                bot.editMessage(editMessage);
                return;
            }

            SendMessage outboundMessage = new SendMessage(chatId, failureMessage);
            bot.sendMessage(outboundMessage);
        } catch (Exception e) {
            log.debug("Failed to notify Telegram user about queue saturation", e);
        }
    }

    @Override
    public void start() throws TelegramApiException {
        if (running) {
            return;
        }

        botSession = botsApplication.registerBot(botToken, bot);
        running = true;

        log.info("Telegram bot started");
    }

    @Override
    public void stop() {
        if (!running) {
            return;
        }

        try {
            botsApplication.unregisterBot(botToken);
        } catch (TelegramApiException e) {
            if (botSession != null) {
                botSession.stop();
            }
            log.warn("Failed to unregister Telegram bot", e);
        }

        running = false;
        botSession = null;
        log.info("Telegram bot stopped");
    }

    @Override
    public void send(OutboundMessage msg) {
        if (msg == null || !"telegram".equals(msg.channel())) {
            return;
        }
        if (!running) {
            log.warn("Ignoring outbound Telegram message while channel is not running");
            return;
        }
        sendResponse(msg);
    }

    private void sendResponse(OutboundMessage msg) {
        String chatId = msg.chatId();

        try {
            // Try to edit placeholder message first (matches Go behavior)
            Integer placeholderId = placeholders.remove(chatId);
            if (placeholderId != null) {
                try {
                    EditMessageText editMessage = new EditMessageText(chatId);
                    editMessage.setChatId(chatId);
                    editMessage.setMessageId(placeholderId);
                    editMessage.setText(msg.content());
                    editMessage.setParseMode("Markdown");
                    bot.editMessage(editMessage);
                    log.debug("Edited thinking placeholder {} in chat {}", placeholderId, chatId);
                    return; // Successfully edited, done
                } catch (TelegramApiException e) {
                    log.debug("Failed to edit placeholder, will send new message", e);
                    // Fall through to send new message
                }
            }

            // Check if message has media attachments
            if (msg.metadata() != null && msg.metadata().containsKey("media_type")) {
                String mediaType = (String) msg.metadata().get("media_type");
                String mediaPath = (String) msg.metadata().get("media_path");

                if ("photo".equals(mediaType) && mediaPath != null) {
                    SendPhoto photo = new SendPhoto(msg.chatId(), new InputFile(new File(mediaPath)));
                    if (msg.content() != null && !msg.content().isEmpty()) {
                        photo.setCaption(msg.content());
                    }
                    bot.sendPhoto(photo);
                    return;
                } else if ("document".equals(mediaType) && mediaPath != null) {
                    SendDocument document = new SendDocument(msg.chatId(), new InputFile(new File(mediaPath)));
                    if (msg.content() != null && !msg.content().isEmpty()) {
                        document.setCaption(msg.content());
                    }
                    bot.sendDocument(document);
                    return;
                }
            }

            // Send text message
            SendMessage sendMessage = new SendMessage(msg.chatId(), msg.content());
            sendMessage.setParseMode("Markdown");

            // Add inline keyboard if specified
            if (msg.metadata() != null && msg.metadata().containsKey("keyboard")) {
                InlineKeyboardMarkup keyboard = buildInlineKeyboard(msg.metadata().get("keyboard"));
                if (keyboard != null) {
                    sendMessage.setReplyMarkup(keyboard);
                }
            }

            bot.sendMessage(sendMessage);
        } catch (TelegramApiException e) {
            log.error("Failed to send Telegram message", e);
        }
    }

    /**
     * Build inline keyboard from metadata
     */
    private InlineKeyboardMarkup buildInlineKeyboard(Object keyboardPayload) {
        if (!(keyboardPayload instanceof List<?> keyboardData)) {
            return null;
        }

        List<InlineKeyboardRow> rows = new ArrayList<>();
        for (Object rowObj : keyboardData) {
            if (!(rowObj instanceof List<?> row)) {
                continue;
            }
            List<InlineKeyboardButton> buttons = new ArrayList<>();
            for (Object buttonObj : row) {
                if (!(buttonObj instanceof Map<?, ?> buttonData)) {
                    continue;
                }
                String text = TextUtils.asString(buttonData.get("text"));
                if (text == null) {
                    continue;
                }

                InlineKeyboardButton button = new InlineKeyboardButton(text);

                String callbackData = TextUtils.asString(buttonData.get("callback_data"));
                String url = TextUtils.asString(buttonData.get("url"));
                if (callbackData != null) {
                    button.setCallbackData(callbackData);
                } else if (url != null) {
                    button.setUrl(url);
                }

                buttons.add(button);
            }
            if (!buttons.isEmpty()) {
                rows.add(new InlineKeyboardRow(buttons));
            }
        }

        if (rows.isEmpty()) {
            return null;
        }

        return new InlineKeyboardMarkup(rows);
    }

    private String transcribeAudioContent(String localPath, String mediaLabel) {
        return ChannelAttachmentUtils.transcribeAudio(
            transcriber,
            localPath,
            mediaLabel,
            "[voice]",
            "[voice transcription: %s]",
            "[voice (transcription failed)]",
            (label, error) -> {
                String detail = error.getMessage() != null && !error.getMessage().isBlank()
                    ? error.getMessage()
                    : error.getClass().getSimpleName();
                log.error("{} transcription failed: {}", label, detail);
                log.debug("{} transcription failure details", label, error);
            }
        );
    }

    OkHttpClient getHttpClientForTests() {
        return bot.getHttpClient();
    }
}
