package com.jclaw.channels;

import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import com.jclaw.voice.GroqTranscriber;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.bots.TelegramLongPollingBot;
import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.meta.api.methods.ActionType;
import org.telegram.telegrambots.meta.api.methods.GetFile;
import org.telegram.telegrambots.meta.api.methods.send.SendChatAction;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.PhotoSize;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Telegram bot channel integration
 */
public class TelegramChannel extends AbstractChannel implements TranscriberAwareChannel {
    private static final Logger log = LoggerFactory.getLogger(TelegramChannel.class);

    private final String botToken;
    private final String botUsername;
    private final TelegramBotWrapper bot;
    private final Map<String, Integer> placeholders = new ConcurrentHashMap<>(); // chatId -> messageId
    private volatile GroqTranscriber transcriber;

    /**
     * Inner class that handles Telegram library integration
     */
    private class TelegramBotWrapper extends TelegramLongPollingBot {
        TelegramBotWrapper(String token) {
            super(token);
        }

        @Override
        public String getBotUsername() {
            return botUsername;
        }

        @Override
        public void onUpdateReceived(Update update) {
            TelegramChannel.this.handleUpdate(update);
        }

        public String execute(GetFile getFile) throws TelegramApiException {
            org.telegram.telegrambots.meta.api.objects.File file = super.execute(getFile);
            return "https://api.telegram.org/file/bot" + botToken + "/" + file.getFilePath();
        }

        public void sendMessage(SendMessage message) throws TelegramApiException {
            super.execute(message);
        }

        public void sendPhoto(SendPhoto photo) throws TelegramApiException {
            super.execute(photo);
        }

        public void sendDocument(SendDocument document) throws TelegramApiException {
            super.execute(document);
        }

        public Message sendMessage(String chatId, String text) throws TelegramApiException {
            SendMessage msg = new SendMessage();
            msg.setChatId(chatId);
            msg.setText(text);
            return super.execute(msg);
        }

        public void editMessage(EditMessageText edit) throws TelegramApiException {
            super.execute(edit);
        }
    }

    public TelegramChannel(Config.TelegramConfig config, MessageBus messageBus) {
        super(messageBus, config.allowFrom());
        this.botToken = config.token();
        this.botUsername = config.token().substring(0, config.token().indexOf(':')); // Extract bot ID
        this.bot = new TelegramBotWrapper(config.token());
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
            SendChatAction chatAction = new SendChatAction();
            chatAction.setChatId(chatId);
            chatAction.setAction(ActionType.TYPING);
            bot.execute(chatAction);
        } catch (TelegramApiException e) {
            log.debug("Failed to send typing indicator", e);
        }

        // Send "Thinking..." placeholder message (matches Go behavior)
        try {
            SendMessage placeholder = new SendMessage();
            placeholder.setChatId(chatId);
            placeholder.setText("Thinking... 💭");
            Message sentPlaceholder = bot.execute(placeholder);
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
            null
        );

        messageBus.publishInbound(inbound);
    }

    /**
     * Get file URL from Telegram
     */
    private String getFileUrl(String fileId) {
        try {
            GetFile getFile = new GetFile();
            getFile.setFileId(fileId);
            return bot.execute(getFile);
        } catch (TelegramApiException e) {
            log.error("Failed to get file URL", e);
            return null;
        }
    }

    @Override
    public void start() throws TelegramApiException {
        if (running) {
            return;
        }

        TelegramBotsApi botsApi = new TelegramBotsApi(DefaultBotSession.class);
        botsApi.registerBot(bot);
        running = true;

        log.info("Telegram bot started");
    }

    @Override
    public void stop() {
        running = false;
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
                    EditMessageText editMessage = new EditMessageText();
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
                    SendPhoto photo = new SendPhoto();
                    photo.setChatId(msg.chatId());
                    photo.setPhoto(new InputFile(new File(mediaPath)));
                    if (msg.content() != null && !msg.content().isEmpty()) {
                        photo.setCaption(msg.content());
                    }
                    bot.sendPhoto(photo);
                    return;
                } else if ("document".equals(mediaType) && mediaPath != null) {
                    SendDocument document = new SendDocument();
                    document.setChatId(msg.chatId());
                    document.setDocument(new InputFile(new File(mediaPath)));
                    if (msg.content() != null && !msg.content().isEmpty()) {
                        document.setCaption(msg.content());
                    }
                    bot.sendDocument(document);
                    return;
                }
            }

            // Send text message
            SendMessage sendMessage = new SendMessage();
            sendMessage.setChatId(msg.chatId());
            sendMessage.setText(msg.content());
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

        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        for (Object rowObj : keyboardData) {
            if (!(rowObj instanceof List<?> row)) {
                continue;
            }
            List<InlineKeyboardButton> buttons = new ArrayList<>();
            for (Object buttonObj : row) {
                if (!(buttonObj instanceof Map<?, ?> buttonData)) {
                    continue;
                }
                String text = asString(buttonData.get("text"));
                if (text == null) {
                    continue;
                }

                InlineKeyboardButton button = new InlineKeyboardButton();
                button.setText(text);

                String callbackData = asString(buttonData.get("callback_data"));
                String url = asString(buttonData.get("url"));
                if (callbackData != null) {
                    button.setCallbackData(callbackData);
                } else if (url != null) {
                    button.setUrl(url);
                }

                buttons.add(button);
            }
            if (!buttons.isEmpty()) {
                rows.add(buttons);
            }
        }

        if (rows.isEmpty()) {
            return null;
        }

        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        markup.setKeyboard(rows);
        return markup;
    }

    private String asString(Object value) {
        return value != null ? value.toString() : null;
    }

    private String transcribeAudioContent(String localPath, String mediaLabel) {
        GroqTranscriber current = this.transcriber;
        if (current == null || !current.isAvailable()) {
            return null;
        }

        try {
            GroqTranscriber.TranscriptionResult result = current.transcribe(localPath);
            String text = result.text();
            if (text == null || text.isBlank()) {
                return "[" + mediaLabel + "]";
            }
            return "[" + mediaLabel + " transcription: " + text + "]";
        } catch (Exception e) {
            String detail = e.getMessage() != null && !e.getMessage().isBlank()
                ? e.getMessage()
                : e.getClass().getSimpleName();
            log.error("{} transcription failed: {}", mediaLabel, detail);
            log.debug("{} transcription failure details", mediaLabel, e);
            return "[" + mediaLabel + " (transcription failed)]";
        }
    }
}
