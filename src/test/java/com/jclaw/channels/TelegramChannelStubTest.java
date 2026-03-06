package com.jclaw.channels;

import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.methods.send.SendChatAction;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;

import java.io.File;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TelegramChannelStubTest {

    @Test
    void sendNoOpWhenNotRunning() {
        Config.TelegramConfig cfg = new Config.TelegramConfig(true, "token", null, null);
        TelegramChannel channel = new TelegramChannel(cfg, new MessageBus());

        channel.send(new OutboundMessage("telegram", "chat", "hi", null, null));

        assertFalse(channel.isRunning());
    }

    @Test
    void sendEditsPlaceholderWhenPresent() {
        Config.TelegramConfig cfg = new Config.TelegramConfig(true, "token", null, null);
        TelegramChannel channel = new TelegramChannel(cfg, new MessageBus());
        NoOpBot bot = new NoOpBot(channel);
        channel.setBotForTests(bot);
        channel.running = true;
        channel.putPlaceholderForTest("123", 42);

        channel.send(new OutboundMessage("telegram", "123", "updated", null, null));

        assertNotNull(bot.lastEdit);
        assertEquals("updated", bot.lastEdit.getText());
    }

    @Test
    void sendDocumentWhenMetadataProvided() throws Exception {
        Config.TelegramConfig cfg = new Config.TelegramConfig(true, "token", null, null);
        TelegramChannel channel = new TelegramChannel(cfg, new MessageBus());
        NoOpBot bot = new NoOpBot(channel);
        channel.setBotForTests(bot);
        channel.running = true;

        File temp = File.createTempFile("tg-doc", ".bin");
        Map<String, Object> meta = Map.of("media_type", "document", "media_path", temp.getAbsolutePath());

        channel.send(new OutboundMessage("telegram", "123", "doc", meta, null));

        assertNotNull(bot.lastDocument);
        assertEquals("doc", bot.lastDocument.getCaption());
        assertNotNull(bot.lastDocument.getDocument().getNewMediaFile());
    }

    @Test
    void buildInlineKeyboardFiltersRows() {
        Config.TelegramConfig cfg = new Config.TelegramConfig(true, "token", null, null);
        TelegramChannel channel = new TelegramChannel(cfg, new MessageBus());

        List<List<Map<String, Object>>> keyboard = List.of(
            List.of(Map.of("text", "Yes", "callback_data", "y"), Map.of("text", "Visit", "url", "https://example.com")),
            List.of(Map.of("text", "Solo"))
        );

        InlineKeyboardMarkup markup = (InlineKeyboardMarkup) channel.buildInlineKeyboardForTest(keyboard);

        assertNotNull(markup);
        assertEquals(2, markup.getKeyboard().size());
    }

    static class NoOpBot extends TelegramChannel.TelegramBotWrapper {
        Message lastSent;
        EditMessageText lastEdit;
        SendDocument lastDocument;
        SendPhoto lastPhoto;
        SendChatAction lastAction;

        NoOpBot(TelegramChannel channel) {
            channel.super("token", channel.getHttpClientForTests());
        }

        @Override
        public Message sendMessage(SendMessage message) {
            this.lastSent = new Message();
            this.lastSent.setMessageId(100);
            return this.lastSent;
        }

        @Override
        public void sendChatAction(SendChatAction chatAction) {
            this.lastAction = chatAction;
        }

        @Override
        public void sendPhoto(SendPhoto photo) {
            this.lastPhoto = photo;
        }

        @Override
        public void sendDocument(SendDocument document) {
            this.lastDocument = document;
        }

        @Override
        public void editMessage(EditMessageText edit) {
            this.lastEdit = edit;
        }
    }
}
