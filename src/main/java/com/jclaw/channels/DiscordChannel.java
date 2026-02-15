package com.jclaw.channels;

import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Discord bot channel integration
 */
public class DiscordChannel extends ListenerAdapter implements Channel {
    private static final Logger log = LoggerFactory.getLogger(DiscordChannel.class);

    private final String token;
    private final MessageBus messageBus;
    private final List<String> allowFrom;
    private final ExecutorService executor;
    private JDA jda;
    private volatile boolean running;

    public DiscordChannel(Config.DiscordConfig config, MessageBus messageBus) {
        this.token = config.token();
        this.messageBus = messageBus;
        this.allowFrom = config.allowFrom();
        this.executor = Executors.newSingleThreadExecutor();
        this.running = false;
    }

    @Override
    public String getName() {
        return "discord";
    }

    @Override
    public void start() throws Exception {
        if (running) {
            log.warn("Discord bot already running");
            return;
        }

        jda = JDABuilder.createDefault(token)
            .addEventListeners(this)
            .build();

        jda.awaitReady(); // Wait until fully connected
        running = true;

        // Start outbound message processor
        executor.submit(this::processOutboundMessages);

        log.info("Discord bot started: {}", jda.getSelfUser().getName());
    }

    @Override
    public void stop() {
        if (!running) {
            return;
        }

        running = false;
        executor.shutdownNow();

        if (jda != null) {
            jda.shutdown();
        }

        log.info("Discord bot stopped");
    }

    @Override
    public boolean isRunning() {
        return running && jda != null && jda.getStatus() == JDA.Status.CONNECTED;
    }

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        // Ignore bot messages
        if (event.getAuthor().isBot()) {
            return;
        }

        Message message = event.getMessage();
        String userIdStr = event.getAuthor().getId();
        String username = event.getAuthor().getName();

        // Check allowlist
        if (allowFrom != null && !allowFrom.isEmpty()) {
            boolean allowed = allowFrom.contains(userIdStr) ||
                             allowFrom.contains(username);
            if (!allowed) {
                log.debug("Message from {} rejected by allowlist", userIdStr);
                return;
            }
        }

        String channelId = event.getChannel().getId();
        String content = message.getContentRaw();

        // Publish to message bus
        InboundMessage inbound = new InboundMessage(
            "discord",
            userIdStr,
            channelId,
            content,
            null,
            "discord:" + channelId,
            null
        );

        messageBus.publishInbound(inbound);
    }

    private void processOutboundMessages() {
        while (running) {
            try {
                OutboundMessage msg = messageBus.subscribeOutbound(1, java.util.concurrent.TimeUnit.SECONDS);
                if (msg != null && "discord".equals(msg.channel())) {
                    sendResponse(msg);
                }
            } catch (Exception e) {
                log.error("Error processing outbound message", e);
            }
        }
    }

    private void sendResponse(OutboundMessage msg) {
        try {
            MessageChannel channel = jda.getChannelById(MessageChannel.class, msg.chatId());
            if (channel != null) {
                channel.sendMessage(msg.content()).queue();
            } else {
                log.warn("Discord channel not found: {}", msg.chatId());
            }
        } catch (Exception e) {
            log.error("Failed to send Discord message", e);
        }
    }
}
