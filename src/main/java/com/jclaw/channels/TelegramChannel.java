package com.jclaw.channels;

import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.bots.TelegramLongPollingBot;
import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Telegram bot channel integration
 */
public class TelegramChannel extends TelegramLongPollingBot implements Channel {
    private static final Logger log = LoggerFactory.getLogger(TelegramChannel.class);

    private final String botToken;
    private final String botUsername;
    private final MessageBus messageBus;
    private final List<String> allowFrom;
    private final ExecutorService executor;
    private volatile boolean running;

    public TelegramChannel(Config.TelegramConfig config, MessageBus messageBus) {
        this.botToken = config.token();
        this.botUsername = config.token().substring(0, config.token().indexOf(':')); // Extract bot ID
        this.messageBus = messageBus;
        this.allowFrom = config.allowFrom();
        this.executor = Executors.newSingleThreadExecutor();
        this.running = false;
    }

    @Override
    public String getBotToken() {
        return botToken;
    }

    @Override
    public String getBotUsername() {
        return botUsername;
    }

    @Override
    public String getName() {
        return "telegram";
    }

    @Override
    public void onUpdateReceived(Update update) {
        if (!update.hasMessage() || !update.getMessage().hasText()) {
            return;
        }

        Message message = update.getMessage();
        String userIdStr = String.valueOf(message.getFrom().getId());
        String username = message.getFrom().getUserName();

        // Check allowlist
        if (allowFrom != null && !allowFrom.isEmpty()) {
            boolean allowed = allowFrom.contains(userIdStr) ||
                             (username != null && allowFrom.contains(username));
            if (!allowed) {
                log.debug("Message from {} rejected by allowlist", userIdStr);
                return;
            }
        }

        String chatId = String.valueOf(message.getChatId());
        String content = message.getText();

        // Publish to message bus
        InboundMessage inbound = new InboundMessage(
            "telegram",
            userIdStr,
            chatId,
            content,
            null,
            "telegram:" + chatId,
            null
        );

        messageBus.publishInbound(inbound);
    }

    public void start() throws TelegramApiException {
        if (running) {
            return;
        }

        TelegramBotsApi botsApi = new TelegramBotsApi(DefaultBotSession.class);
        botsApi.registerBot(this);
        running = true;

        // Start outbound message processor
        executor.submit(this::processOutboundMessages);

        log.info("Telegram bot started");
    }

    public void stop() {
        running = false;
        executor.shutdownNow();
        log.info("Telegram bot stopped");
    }

    private void processOutboundMessages() {
        while (running) {
            try {
                OutboundMessage msg = messageBus.subscribeOutbound(1, java.util.concurrent.TimeUnit.SECONDS);
                if (msg != null && "telegram".equals(msg.channel())) {
                    sendResponse(msg);
                }
            } catch (Exception e) {
                log.error("Error processing outbound message", e);
            }
        }
    }

    private void sendResponse(OutboundMessage msg) {
        try {
            SendMessage sendMessage = new SendMessage();
            sendMessage.setChatId(msg.chatId());
            sendMessage.setText(msg.content());
            sendMessage.enableMarkdown(true);

            execute(sendMessage);
        } catch (TelegramApiException e) {
            log.error("Failed to send Telegram message", e);
        }
    }

    public boolean isRunning() {
        return running;
    }
}
