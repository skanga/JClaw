package com.jclaw.channels;

import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.MessagePublishException;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import com.jclaw.voice.GroqTranscriber;
import com.slack.api.bolt.App;
import com.slack.api.bolt.AppConfig;
import com.slack.api.Slack;
import com.slack.api.bolt.socket_mode.SocketModeApp;
import com.slack.api.methods.SlackApiException;
import com.slack.api.methods.response.auth.AuthTestResponse;
import com.slack.api.methods.response.users.UsersInfoResponse;
import com.slack.api.model.File;
import com.slack.api.model.User;
import com.slack.api.model.event.MessageEvent;
import com.slack.api.model.event.AppMentionEvent;
import com.slack.api.app_backend.slash_commands.payload.SlashCommandPayload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.jclaw.util.RequestIds;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Slack channel integration using Socket Mode
 */
public class SlackChannel extends AbstractChannel implements TranscriberAwareChannel {
    private static final Logger log = LoggerFactory.getLogger(SlackChannel.class);
    private static final long PENDING_STATE_TTL_MILLIS = 300_000; // 5 minutes
    private static final int MAX_PENDING_STATES = 2_000;

    private final String botToken;
    private final String appToken;
    private Slack slack;
    private final App app;
    private SocketModeApp socketModeApp;
    private String botUserId;
    final Map<String, MessageRef> pendingAcks = new ConcurrentHashMap<>();
    final Map<String, MessageResponder> pendingResponses = new ConcurrentHashMap<>();
    final Map<String, Long> pendingStateCreatedAt = new ConcurrentHashMap<>();
    final Map<String, String> userIdToUsername = new ConcurrentHashMap<>();
    private volatile GroqTranscriber transcriber;

    /**
     * Reference to a Slack message for reaction tracking
     */
    record MessageRef(String channel, String timestamp) {
    }

    @FunctionalInterface
    interface MessageResponder {
        void respond(String content) throws Exception;
    }

    public SlackChannel(Config.SlackConfig config, MessageBus messageBus) {
        super(messageBus, config.allowFrom());
        this.botToken = config.botToken();
        this.appToken = config.appToken();
        AppConfig appConfig = AppConfig.builder().singleTeamBotToken(config.botToken()).build();
        this.app = new App(appConfig);
        this.slack = Slack.getInstance();

        // Handle regular messages
        this.app.event(MessageEvent.class, (payload, ctx) -> {
            MessageEvent event = payload.getEvent();
            handleMessage(event, text -> ctx.say(text));
            return ctx.ack();
        });

        // Handle @bot mentions (matches Go behavior)
        this.app.event(AppMentionEvent.class, (payload, ctx) -> {
            AppMentionEvent event = payload.getEvent();
            handleAppMention(event, text -> ctx.say(text));
            return ctx.ack();
        });

        // Handle slash commands (matches Go behavior)
        this.app.command("/jclaw", (req, ctx) -> {
            handleSlashCommand(req.getPayload(), null);
            return ctx.ack();
        });
    }

    void setSlackClientForTests(Slack slack) {
        this.slack = slack;
    }

    void putCachedUsernameForTest(String userId, String username) {
        userIdToUsername.put(userId, username);
    }

    @Override
    public String getName() {
        return "slack";
    }

    @Override
    public void setTranscriber(GroqTranscriber transcriber) {
        this.transcriber = transcriber;
    }

    @Override
    public void start() throws Exception {
        if (running) {
            log.warn("Slack bot already running");
            return;
        }

        // Auth test to get bot user ID
        try {
            AuthTestResponse authTest = slack.methods(botToken).authTest(req -> req);
            if (!authTest.isOk()) {
                throw new Exception("Slack auth test failed: " + authTest.getError());
            }
            botUserId = authTest.getUserId();
            log.info("Slack bot authenticated as user ID: {}", botUserId);
        } catch (SlackApiException | IOException e) {
            throw new Exception("Failed to authenticate with Slack", e);
        }

        // Create and start Socket Mode app
        socketModeApp = new SocketModeApp(appToken, app);
        socketModeApp.startAsync();
        running = true;

        log.info("Slack Socket Mode client started");
    }

    @Override
    public void stop() {
        if (!running) {
            return;
        }

        running = false;
        pendingResponses.clear();
        pendingAcks.clear();
        pendingStateCreatedAt.clear();

        if (socketModeApp != null) {
            try {
                socketModeApp.stop();
            } catch (Exception e) {
                log.error("Error disconnecting Slack socket", e);
            }
        }

        log.info("Slack bot stopped");
    }

    /**
     * Handle incoming Slack message event
     */
    void handleMessage(MessageEvent event, MessageResponder responder) {
        String chatId = null;
        try {
            if (event == null) {
                return;
            }

            // Ignore bot messages and unsupported subtypes.
            String subtype = event.getSubtype();
            if (event.getBotId() != null
                || (subtype != null && !subtype.isBlank() && !"file_share".equals(subtype))) {
                return;
            }

            // Ignore our own messages
            String userId = event.getUser();
            if (userId == null) {
                log.debug("Ignoring Slack message with missing user");
                return;
            }
            if (botUserId != null && botUserId.equals(userId)) {
                return;
            }
            String username = getUserName(userId);

            // Check allowlist using base class method
            if (!isAllowed(userId, username)) {
                return;
            }

            String channelId = event.getChannel();
            String content = event.getText() == null ? "" : event.getText();
            String timestamp = event.getTs();

            // Add eyes reaction to acknowledge message
            addReaction(channelId, timestamp, "eyes");

            // Build metadata
            Map<String, Object> metadata = new HashMap<>();
            if (event.getThreadTs() != null) {
                metadata.put("thread_ts", event.getThreadTs());
            }

            // Handle attached files (including audio transcription parity with Go).
            List<File> files = event.getFiles();
            if (files != null && !files.isEmpty()) {
                List<Map<String, String>> fileMetadata = new ArrayList<>();
                List<String> localMediaPaths = new ArrayList<>();

                for (File file : files) {
                    Map<String, String> fileInfo = new HashMap<>();
                    fileInfo.put("id", file.getId());
                    fileInfo.put("name", file.getName());
                    fileInfo.put("mimetype", file.getMimetype());
                    fileInfo.put("url", file.getUrlPrivateDownload() != null
                        ? file.getUrlPrivateDownload()
                        : file.getUrlPrivate());
                    fileMetadata.add(fileInfo);

                    String localPath = downloadSlackFile(file);
                    if (localPath != null && !localPath.isBlank()) {
                        localMediaPaths.add(localPath);
                    }

                    if (isAudioFile(file)) {
                content = ChannelAttachmentUtils.appendContentLine(content, transcribeSlackAudio(localPath, file.getName()));
                    } else {
                        content = ChannelAttachmentUtils.appendContentLine(
                            content,
                            "[file: " + fallbackFileName(file.getName()) + "]"
                        );
                    }
                }

                metadata.put("files", fileMetadata);
                if (!localMediaPaths.isEmpty()) {
                    metadata.put("local_media_paths", localMediaPaths);
                }
            }

            if (content.isBlank()) {
                return;
            }

            // Determine chat ID (support threads)
            chatId = channelId;
            if (event.getThreadTs() != null) {
                chatId = channelId + "/" + event.getThreadTs();
            }

            // Publish to message bus
        InboundMessage inbound = new InboundMessage(
            "slack",
            userId,
            channelId,
            content,
            metadata.isEmpty() ? null : metadata,
            "slack:" + chatId,
            null,
            RequestIds.newId()
        );

            String notificationChatId = chatId;
            MessageResponder notificationResponder = responder;
            try {
                messageBus.publishInboundOrThrow(inbound);
            } catch (MessagePublishException e) {
                InboundQueuePolicy.notifyInboundQueueRejected(
                    log,
                    "slack",
                    notificationChatId,
                    InboundQueuePolicy.BUSY_MESSAGE,
                    () -> notifyInboundPublishRejected(
                        notificationChatId,
                        notificationResponder,
                        InboundQueuePolicy.BUSY_MESSAGE
                    )
                );
                return;
            }

            // Track message for completion reaction
            trackPendingState(chatId, new MessageRef(channelId, timestamp), responder);
        } catch (Exception e) {
            if (chatId != null) {
                cleanupPendingState(chatId);
            }
            log.error("Error handling Slack message", e);
        }
    }

    private void handleAppMention(AppMentionEvent event, MessageResponder responder) {
        String chatId = null;
        try {
            if (event == null) {
                return;
            }
            String userId = event.getUser();
            if (userId == null) {
                log.debug("Ignoring Slack app mention with missing user");
                return;
            }
            String channelId = event.getChannel();
            String text = event.getText();
            String threadTs = event.getThreadTs();
            String timestamp = event.getTs();

            // Skip bot's own messages
            if (botUserId != null && botUserId.equals(userId)) {
                return;
            }

            // Check allowlist
            if (!isAllowed(userId, null)) {
                log.debug("App mention rejected by allowlist: userId={}", userId);
                return;
            }

            // Build chat ID (matches Go: channelID/threadTS or channelID/messageTS)
            chatId = threadTs != null && !threadTs.isBlank()
                ? channelId + "/" + threadTs
                : channelId + "/" + timestamp;

            // Add eyes reaction to acknowledge (matches Go)
            try {
                slack.methods(botToken).reactionsAdd(req -> req
                    .channel(channelId)
                    .timestamp(timestamp)
                    .name("eyes"));
            } catch (Exception e) {
                log.debug("Failed to add eyes reaction to app mention", e);
            }

            // Publish to message bus
            InboundMessage inbound = new InboundMessage(
                "slack",
                userId,
                channelId,
                text,
                null,
                "slack:" + chatId,
                null,
                RequestIds.newId()
            );

            String notificationChatId = chatId;
            MessageResponder notificationResponder = responder;
            try {
                messageBus.publishInboundOrThrow(inbound);
            } catch (MessagePublishException e) {
                InboundQueuePolicy.notifyInboundQueueRejected(
                    log,
                    "slack",
                    notificationChatId,
                    InboundQueuePolicy.BUSY_MESSAGE,
                    () -> notifyInboundPublishRejected(
                        notificationChatId,
                        notificationResponder,
                        InboundQueuePolicy.BUSY_MESSAGE
                    )
                );
                return;
            }

            trackPendingState(chatId, new MessageRef(channelId, timestamp), responder);
            log.debug("App mention handled: userId={}, chatId={}", userId, chatId);
        } catch (Exception e) {
            if (chatId != null) {
                cleanupPendingState(chatId);
            }
            log.error("Error handling Slack app mention", e);
        }
    }

    void handleSlashCommand(SlashCommandPayload payload, MessageResponder responder) {
        String chatId = null;
        try {
            String userId = payload.getUserId();
            if (userId == null) {
                log.debug("Ignoring Slack slash command with missing user");
                return;
            }
            String channelId = payload.getChannelId();
            String text = payload.getText();
            String command = payload.getCommand();

            // Check allowlist
            if (!isAllowed(userId, null)) {
                log.debug("Slash command rejected by allowlist: userId={}", userId);
                return;
            }

            // Use "help" if no text provided (matches Go)
            if (text == null || text.isBlank()) {
                text = "help";
            }

            chatId = channelId;
            if (responder == null) {
                String responseChannel = chatId;
                responder = content -> sendSlashResponse(responseChannel, content);
            }

            // Publish to message bus with command metadata
            var metadata = new HashMap<String, Object>();
            metadata.put("is_command", "true");
            metadata.put("command", command);
            metadata.put("trigger_id", payload.getTriggerId());

            InboundMessage inbound = new InboundMessage(
                "slack",
                userId,
                channelId,
                text,
                metadata,
                "slack:" + chatId,
                null,
                RequestIds.newId()
            );

            String notificationChatId = chatId;
            MessageResponder notificationResponder = responder;
            try {
                messageBus.publishInboundOrThrow(inbound);
            } catch (MessagePublishException e) {
                InboundQueuePolicy.notifyInboundQueueRejected(
                    log,
                    "slack",
                    notificationChatId,
                    InboundQueuePolicy.BUSY_MESSAGE,
                    () -> notifyInboundPublishRejected(
                        notificationChatId,
                        notificationResponder,
                        InboundQueuePolicy.BUSY_MESSAGE
                    )
                );
                return;
            }

            // Track for response
            trackPendingState(chatId, null, responder);
            log.debug("Slash command handled: userId={}, command={}, text={}", userId, command, text);
        } catch (Exception e) {
            if (chatId != null) {
                cleanupPendingState(chatId);
            }
            log.error("Error handling Slack slash command", e);
        }
    }

    void sendSlashResponse(String chatId, String content) {
        if (chatId == null || chatId.isBlank()) {
            return;
        }

        try {
            slack.methods(botToken).chatPostMessage(req -> req
                .channel(chatId)
                .text(content));
        } catch (Exception e) {
            log.error("Failed to send Slack slash command response to {}", chatId, e);
        }
    }

    void cleanupPendingState(String chatId) {
        pendingAcks.remove(chatId);
        pendingResponses.remove(chatId);
        pendingStateCreatedAt.remove(chatId);
    }

    void trackPendingState(String chatId, MessageRef ackRef, MessageResponder responder) {
        if (chatId == null || chatId.isBlank()) {
            return;
        }

        if (ackRef != null) {
            pendingAcks.put(chatId, ackRef);
        } else {
            pendingAcks.remove(chatId);
        }

        if (responder != null) {
            pendingResponses.put(chatId, responder);
        } else {
            pendingResponses.remove(chatId);
        }
        pendingStateCreatedAt.put(chatId, System.currentTimeMillis());
        prunePendingState();
    }

    void sendResponse(OutboundMessage msg) {
        String chatId = msg == null ? null : msg.chatId();
        if (chatId == null || chatId.isBlank()) {
            return;
        }

        MessageRef ref;
        try {
            boolean replied = false;
            MessageResponder responder = pendingResponses.remove(chatId);
            if (responder != null) {
                try {
                    responder.respond(msg.content());
                    replied = true;
                } catch (Exception e) {
                    log.debug("Failed to send Slack response via ctx.say, using API fallback", e);
                }
            }

            if (!replied) {
                sendViaWebApi(msg);
            }

            ref = pendingAcks.remove(chatId);
            if (ref != null) {
                addReaction(ref.channel, ref.timestamp, "white_check_mark");
            }
        } catch (Exception e) {
            log.error("Error handling Slack message", e);
        } finally {
            cleanupPendingState(chatId);
        }
    }

    void prunePendingState() {
        prunePendingState(System.currentTimeMillis());
    }

    void prunePendingState(long now) {
        long cutoff = now - PENDING_STATE_TTL_MILLIS;
        for (Map.Entry<String, Long> entry : new ArrayList<>(pendingStateCreatedAt.entrySet())) {
            if (entry.getValue() < cutoff) {
                cleanupPendingState(entry.getKey());
            }
        }

        int pendingSize = pendingStateCreatedAt.size();
        if (pendingSize > MAX_PENDING_STATES) {
            int toEvict = pendingSize - MAX_PENDING_STATES;
            List<Map.Entry<String, Long>> sorted = new ArrayList<>(pendingStateCreatedAt.entrySet());
            sorted.sort(Comparator.comparingLong(Map.Entry::getValue));
            for (int i = 0; i < toEvict && i < sorted.size(); i++) {
                cleanupPendingState(sorted.get(i).getKey());
            }
        }
    }

    @Override
    public void send(OutboundMessage msg) {
        if (msg == null || !"slack".equals(msg.channel())) {
            return;
        }
        if (!running) {
            log.warn("Ignoring outbound Slack message while channel is not running");
            return;
        }
        sendResponse(msg);
    }

    void sendViaWebApi(OutboundMessage msg) throws SlackApiException, IOException {
        String channelId = msg.chatId();
        String threadTs = null;

        // Extract thread timestamp if chatId contains it
        if (channelId.contains("/")) {
            String[] parts = channelId.split("/", 2);
            channelId = parts[0];
            threadTs = parts[1];
        }

        // Send message
        final String finalChannelId = channelId;
        final String finalThreadTs = threadTs;
        slack.methods(botToken).chatPostMessage(req -> {
            req.channel(finalChannelId).text(msg.content());
            if (finalThreadTs != null) {
                req.threadTs(finalThreadTs);
            }
            return req;
        });
    }

    String downloadSlackFile(File file) {
        if (file == null) {
            return null;
        }
        String downloadUrl = file.getUrlPrivateDownload();
        if (downloadUrl == null || downloadUrl.isBlank()) {
            downloadUrl = file.getUrlPrivate();
        }
        if (downloadUrl == null || downloadUrl.isBlank()) {
            log.error("Slack file missing download URL: {}", file.getId());
            return null;
        }

        String extension = ChannelAttachmentUtils.extensionFromFilename(file.getName(), "bin");
        return MediaDownloader.downloadToTemp(
            downloadUrl,
            extension,
            Map.of("Authorization", "Bearer " + botToken)
        );
    }

    boolean isAudioFile(File file) {
        if (file == null) {
            return false;
        }
        String mimetype = file.getMimetype();
        if (mimetype != null && mimetype.toLowerCase(Locale.ROOT).startsWith("audio/")) {
            return true;
        }
        return ChannelAttachmentUtils.hasAudioExtension(file.getName());
    }

    String transcribeSlackAudio(String localPath, String fileName) {
        String label = fallbackFileName(fileName);
        return ChannelAttachmentUtils.transcribeAudio(
            transcriber,
            localPath,
            label,
            "[audio: %s]",
            "[voice transcription: %s]",
            "[audio: %s (transcription failed)]",
            (logLabel, error) -> {
                String detail = error.getMessage() != null && !error.getMessage().isBlank()
                    ? error.getMessage()
                    : error.getClass().getSimpleName();
                log.error("Slack audio transcription failed for {}: {}", logLabel, detail);
                log.debug("Slack audio transcription failure details for {}", logLabel, error);
            }
        );
    }

    private void notifyInboundPublishRejected(String chatId, MessageResponder responder, String message) {
        try {
            if (responder != null) {
                responder.respond(InboundQueuePolicy.formatBusyMessage(message));
            } else {
                sendViaWebApi(new OutboundMessage("slack", chatId, InboundQueuePolicy.formatBusyMessage(message), null, null));
            }
        } catch (Exception e) {
            log.debug("Failed to notify Slack about full inbound queue for chat {}", chatId, e);
        }
        cleanupPendingState(chatId);
    }

    String fallbackFileName(String fileName) {
        return (fileName == null || fileName.isBlank()) ? "audio" : fileName;
    }

    String extensionFromFilename(String fileName, String fallback) {
        return ChannelAttachmentUtils.extensionFromFilename(fileName, fallback);
    }

    /**
     * Get username for a user ID (with caching)
     */
    private String getUserName(String userId) {
        return userIdToUsername.computeIfAbsent(userId, id -> {
            try {
                UsersInfoResponse response = slack.methods(botToken).usersInfo(req ->
                    req.user(id)
                );
                if (response.isOk()) {
                    User user = response.getUser();
                    return user.getName() != null ? user.getName() : user.getRealName();
                }
            } catch (Exception e) {
                log.debug("Failed to get username for user {}", id, e);
            }
            return null;
        });
    }

    /**
     * Add a reaction to a message
     */
    private void addReaction(String channel, String timestamp, String emoji) {
        try {
            slack.methods(botToken).reactionsAdd(req -> req
                .channel(channel)
                .timestamp(timestamp)
                .name(emoji)
            );
        } catch (Exception e) {
            log.debug("Failed to add reaction {} to message", emoji, e);
        }
    }

}
