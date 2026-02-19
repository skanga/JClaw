package com.jclaw.channels;

import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessagePublishException;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import com.jclaw.voice.GroqTranscriber;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.utils.FileUpload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Color;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Discord bot channel integration
 */
public class DiscordChannel extends AbstractChannel implements TranscriberAwareChannel {
    private static final Logger log = LoggerFactory.getLogger(DiscordChannel.class);

    private final String token;
    private final DiscordListenerAdapter listenerAdapter;
    private JDA jda;
    private volatile GroqTranscriber transcriber;

    /**
     * Inner class that handles Discord library integration
     */
    private class DiscordListenerAdapter extends ListenerAdapter {
        @Override
        public void onMessageReceived(MessageReceivedEvent event) {
            DiscordChannel.this.handleMessageReceived(event);
        }
    }

    public DiscordChannel(Config.DiscordConfig config, MessageBus messageBus) {
        super(messageBus, config.allowFrom());
        this.token = config.token();
        this.listenerAdapter = new DiscordListenerAdapter();
    }

    @Override
    public String getName() {
        return "discord";
    }

    @Override
    public void setTranscriber(GroqTranscriber transcriber) {
        this.transcriber = transcriber;
    }

    @Override
    public void start() throws Exception {
        if (running) {
            log.warn("Discord bot already running");
            return;
        }

        jda = JDABuilder.createDefault(token)
            .addEventListeners(listenerAdapter)
            .build();

        jda.awaitReady(); // Wait until fully connected
        running = true;

        log.info("Discord bot started: {}", jda.getSelfUser().getName());
    }

    @Override
    public void stop() {
        if (!running) {
            return;
        }

        running = false;

        if (jda != null) {
            jda.shutdown();
        }

        log.info("Discord bot stopped");
    }

    @Override
    public boolean isRunning() {
        return running && jda != null && jda.getStatus() == JDA.Status.CONNECTED;
    }

    private void handleMessageReceived(MessageReceivedEvent event) {
        // Ignore bot messages
        if (event.getAuthor().isBot()) {
            return;
        }

        Message message = event.getMessage();
        String userIdStr = event.getAuthor().getId();
        String username = event.getAuthor().getName();

        // Check allowlist using base class method
        if (!isAllowed(userIdStr, username)) {
            return;
        }

        String channelId = event.getChannel().getId();
        String content = message.getContentRaw();

        // Build metadata for attachments and embeds
        Map<String, Object> metadata = new HashMap<>();

        // Handle attachments
        if (!message.getAttachments().isEmpty()) {
            List<Map<String, String>> attachments = message.getAttachments().stream()
                .map(att -> {
                    Map<String, String> attMap = new HashMap<>();
                    attMap.put("url", att.getUrl());
                    attMap.put("filename", att.getFileName());
                    attMap.put("type", att.getContentType() != null ? att.getContentType() : "unknown");
                    attMap.put("size", String.valueOf(att.getSize()));
                    return attMap;
                })
                .collect(Collectors.toList());
            metadata.put("attachments", attachments);

            List<String> localMediaPaths = new ArrayList<>();
            StringBuilder attachmentNotes = new StringBuilder();

            for (Message.Attachment attachment : message.getAttachments()) {
                if (isAudioAttachment(attachment)) {
                    String localPath = downloadAttachmentToTemp(attachment);
                    if (localPath != null) {
                        localMediaPaths.add(localPath);
                    }
                    appendLine(attachmentNotes, transcribeDiscordAudio(localPath, attachment.getFileName()));
                } else {
                    appendLine(attachmentNotes, "[attachment: " + attachment.getUrl() + "]");
                }
            }

            if (!localMediaPaths.isEmpty()) {
                metadata.put("local_media_paths", localMediaPaths);
            }

            if (attachmentNotes.length() > 0) {
                content = appendContent(content, attachmentNotes.toString());
            } else if (content.isEmpty()) {
                content = "[" + attachments.size() + " attachment(s)]";
            }
        }

        // Handle embeds
        if (!message.getEmbeds().isEmpty()) {
            List<Map<String, Object>> embeds = message.getEmbeds().stream()
                .map(embed -> {
                    Map<String, Object> embedMap = new HashMap<>();
                    if (embed.getTitle() != null) embedMap.put("title", embed.getTitle());
                    if (embed.getDescription() != null) embedMap.put("description", embed.getDescription());
                    if (embed.getUrl() != null) embedMap.put("url", embed.getUrl());
                    return embedMap;
                })
                .collect(Collectors.toList());
            metadata.put("embeds", embeds);
        }

        // Publish to message bus
        InboundMessage inbound = new InboundMessage(
            "discord",
            userIdStr,
            channelId,
            content,
            metadata.isEmpty() ? null : metadata,
            "discord:" + channelId,
            null
        );

        try {
            messageBus.publishInboundOrThrow(inbound);
        } catch (MessagePublishException e) {
            log.warn("Dropping Discord message due to full queue: chatId={}", channelId);
            sendMessageFailure(channelId);
            return;
        }
    }

    private void sendMessageFailure(String channelId) {
        try {
            MessageChannel channel = jda.getChannelById(MessageChannel.class, channelId);
            if (channel == null) {
                return;
            }
            channel.sendMessage("JClaw is currently busy. Please try again in a moment.")
                .queue();
        } catch (Exception e) {
            log.debug("Failed to send Discord queue saturation notice", e);
        }
    }

    @Override
    public void send(OutboundMessage msg) {
        if (msg == null || !"discord".equals(msg.channel())) {
            return;
        }
        if (!running) {
            log.warn("Ignoring outbound Discord message while channel is not running");
            return;
        }
        if (jda == null) {
            log.debug("Ignoring outbound Discord message while JDA is not initialized");
            return;
        }
        sendResponse(msg);
    }

    private void sendResponse(OutboundMessage msg) {
        try {
            MessageChannel channel = jda.getChannelById(MessageChannel.class, msg.chatId());
            if (channel == null) {
                log.warn("Discord channel not found: {}", msg.chatId());
                return;
            }

            // Check for file attachments
            if (msg.metadata() != null && msg.metadata().containsKey("file_path")) {
                String filePath = asString(msg.metadata().get("file_path"));
                if (filePath == null || filePath.isBlank()) {
                    log.warn("Ignoring malformed Discord file attachment metadata");
                    return;
                }

                File file = new File(filePath);
                if (!file.exists() || !file.isFile()) {
                    log.warn("Ignoring malformed or missing Discord file attachment: {}", filePath);
                    return;
                }

                channel.sendFiles(FileUpload.fromData(file))
                    .setContent(msg.content() != null ? msg.content() : "")
                    .queue();
                return;
            }

            // Check for rich embed
            if (msg.metadata() != null && msg.metadata().containsKey("embed")) {
                Object embedPayload = msg.metadata().get("embed");
                if (!(embedPayload instanceof Map<?, ?> embedData)) {
                    log.warn("Ignoring embed payload that is not a map: {}", embedPayload == null ? "null" : embedPayload.getClass());
                    return;
                }

                MessageEmbed embed;
                try {
                    embed = buildEmbed(embedData);
                } catch (NumberFormatException e) {
                    log.warn("Ignoring outbound Discord embed payload due to invalid numeric field");
                    return;
                }

                if (msg.content() != null && !msg.content().isEmpty()) {
                    channel.sendMessage(msg.content())
                        .setEmbeds(embed)
                        .queue();
                } else {
                    channel.sendMessageEmbeds(embed).queue();
                }
                return;
            }

            // Check for buttons (JDA 6.x button API - simplified for now)
            if (msg.metadata() != null && msg.metadata().containsKey("buttons")) {
                log.warn("Button components in Discord require JDA 6.x component builders - feature temporarily disabled");
                // TODO: Implement JDA 6.x button components using new API
                // In JDA 6.x, components use a different creation mechanism
                // For now, send message without buttons
            }

            // Check for reactions to add
            if (msg.metadata() != null && msg.metadata().containsKey("react_to")) {
                String messageId = asString(msg.metadata().get("react_to"));
                String reaction = asString(msg.metadata().get("reaction"));
                if (messageId == null || reaction == null) {
                    log.warn("Ignoring malformed Discord reaction metadata");
                    return;
                }

                channel.retrieveMessageById(messageId).queue(
                    message -> message.addReaction(Emoji.fromUnicode(reaction)).queue(),
                    error -> log.error("Failed to add reaction", error)
                );
                return;
            }

            // Send plain text message
            channel.sendMessage(msg.content()).queue();

        } catch (Exception e) {
            log.error("Failed to send Discord message", e);
        }
    }

    /**
     * Build a Discord embed from metadata
     */
    MessageEmbed buildEmbed(Map<?, ?> embedData) {
        EmbedBuilder builder = new EmbedBuilder();

        if (embedData.containsKey("title")) {
            String title = asString(embedData.get("title"));
            if (title != null) {
                builder.setTitle(title);
            }
        }
        if (embedData.containsKey("description")) {
            String description = asString(embedData.get("description"));
            if (description != null) {
                builder.setDescription(description);
            }
        }
        if (embedData.containsKey("url")) {
            String url = asString(embedData.get("url"));
            if (url != null) {
                builder.setUrl(url);
            }
        }
        if (embedData.containsKey("color")) {
            String colorStr = asString(embedData.get("color"));
            if (colorStr != null) {
                builder.setColor(Color.decode(colorStr));
            }
        }
        if (embedData.containsKey("footer")) {
            String footer = asString(embedData.get("footer"));
            if (footer != null) {
                builder.setFooter(footer);
            }
        }
        if (embedData.containsKey("image")) {
            String image = asString(embedData.get("image"));
            if (image != null) {
                builder.setImage(image);
            }
        }
        if (embedData.containsKey("thumbnail")) {
            String thumbnail = asString(embedData.get("thumbnail"));
            if (thumbnail != null) {
                builder.setThumbnail(thumbnail);
            }
        }
        if (embedData.containsKey("fields")) {
            Object fieldsValue = embedData.get("fields");
            if (fieldsValue instanceof List<?> fields) {
                for (Object item : fields) {
                    if (!(item instanceof Map<?, ?> field)) {
                        continue;
                    }
                    String name = asString(field.get("name"));
                    String value = asString(field.get("value"));
                    if (name == null || value == null) {
                        continue;
                    }

                    boolean inline = asBoolean(field.get("inline"));
                    builder.addField(name, value, inline);
                }
            }
        }

        return builder.build();
    }

    boolean asBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return Boolean.parseBoolean(asString(value));
    }

    String asString(Object value) {
        return value != null ? value.toString() : null;
    }

    void appendLine(StringBuilder builder, String line) {
        if (line == null || line.isBlank()) {
            return;
        }
        if (builder.length() > 0) {
            builder.append('\n');
        }
        builder.append(line);
    }

    String appendContent(String content, String suffix) {
        String base = content == null ? "" : content;
        if (base.isBlank()) {
            return suffix;
        }
        return base + "\n" + suffix;
    }

    boolean isAudioAttachment(Message.Attachment attachment) {
        if (attachment == null) {
            return false;
        }
        String contentType = attachment.getContentType();
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith("audio/")) {
            return true;
        }
        String filename = attachment.getFileName();
        return ChannelAttachmentUtils.hasAudioExtension(filename);
    }

    String downloadAttachmentToTemp(Message.Attachment attachment) {
        if (attachment == null || attachment.getUrl() == null || attachment.getUrl().isBlank()) {
            return null;
        }
        String extension = extensionFromFilename(attachment.getFileName(), "bin");
        return MediaDownloader.downloadToTemp(attachment.getUrl(), extension);
    }

    String transcribeDiscordAudio(String localPath, String fileName) {
        String label = fileName == null || fileName.isBlank() ? "audio" : fileName;
        if (localPath == null || localPath.isBlank()) {
            return "[audio: " + label + "]";
        }
        GroqTranscriber current = transcriber;
        if (current == null || !current.isAvailable()) {
            return "[audio: " + label + "]";
        }
        try {
            GroqTranscriber.TranscriptionResult result = current.transcribe(localPath);
            String text = result.text();
            if (text == null || text.isBlank()) {
                return "[audio: " + label + "]";
            }
            return "[audio transcription: " + text + "]";
        } catch (Exception e) {
            String detail = e.getMessage() != null && !e.getMessage().isBlank()
                ? e.getMessage()
                : e.getClass().getSimpleName();
            log.error("Discord audio transcription failed for {}: {}", label, detail);
            log.debug("Discord audio transcription failure details for {}", label, e);
            return "[audio: " + label + " (transcription failed)]";
        }
    }

    String extensionFromFilename(String fileName, String fallback) {
        return ChannelAttachmentUtils.extensionFromFilename(fileName, fallback);
    }

}
