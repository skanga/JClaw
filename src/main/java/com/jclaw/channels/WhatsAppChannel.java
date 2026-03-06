package com.jclaw.channels;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.core.JacksonException;
import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessagePublishException;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import com.jclaw.util.HttpClientSupport;
import com.jclaw.util.OkHttpClients;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import com.jclaw.util.JsonMappers;
import com.jclaw.util.RequestIds;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * WhatsApp channel integration via mautrix-whatsapp bridge
 */
public class WhatsAppChannel extends AbstractChannel {
    private static final Logger log = LoggerFactory.getLogger(WhatsAppChannel.class);
    private static final int MAX_RECONNECT_DELAY_SECONDS = 30;

    private final String bridgeUrl;
    private final OkHttpClient client;
    private final ObjectMapper objectMapper;
    private final ScheduledExecutorService scheduler;
    volatile WebSocket webSocket;
    private final AtomicInteger reconnectAttempts = new AtomicInteger(0);

    public WhatsAppChannel(Config.WhatsAppConfig config, MessageBus messageBus) {
        super(messageBus, config.allowFrom());
        this.bridgeUrl = config.bridgeUrl();
        this.client = HttpClientSupport.applyResponseLimits(
            OkHttpClients.pooledBuilder()
                .readTimeout(0, TimeUnit.MILLISECONDS),
            HttpClientSupport.DEFAULT_MAX_RESPONSE_BYTES,
            Duration.ofSeconds(30),
            null,
            null
        ).build();
        this.objectMapper = JsonMappers.json();
        this.scheduler = Executors.newSingleThreadScheduledExecutor();
    }

    @Override
    public String getName() {
        return "whatsapp";
    }

    @Override
    public void start() throws Exception {
        if (running) {
            log.warn("WhatsApp channel already running");
            return;
        }

        running = true;
        connectWebSocket();

        log.info("WhatsApp channel started");
    }

    @Override
    public void stop() {
        if (!running) {
            return;
        }

        running = false;
        scheduler.shutdownNow();
        reconnectAttempts.set(0);

        WebSocket activeSocket = webSocket;
        webSocket = null;
        if (activeSocket != null) {
            activeSocket.close(1000, "Shutting down");
        }

        log.info("WhatsApp channel stopped");
    }

    /**
     * Connect to WhatsApp bridge via WebSocket
     */
    private void connectWebSocket() {
        if (!running) {
            return;
        }

        Request request = new Request.Builder()
            .url(bridgeUrl)
            .build();

        webSocket = client.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(@NotNull WebSocket webSocket, @NotNull Response response) {
                log.info("WhatsApp WebSocket connected");
                reconnectAttempts.set(0);
            }

            @Override
            public void onMessage(@NotNull WebSocket webSocket, @NotNull String text) {
                handleInboundMessage(text);
            }

            @Override
            public void onFailure(@NotNull WebSocket webSocket, @NotNull Throwable t, @Nullable Response response) {
                log.error("WhatsApp WebSocket error", t);
                clearWebSocket(webSocket);
                if (running) {
                    scheduleReconnect();
                }
            }

            @Override
            public void onClosed(@NotNull WebSocket webSocket, int code, @NotNull String reason) {
                log.info("WhatsApp WebSocket closed: {} - {}", code, reason);
                clearWebSocket(webSocket);
                if (running) {
                    scheduleReconnect();
                }
            }
        });
    }

    void clearWebSocket(WebSocket candidate) {
        if (candidate == null) {
            return;
        }
        if (webSocket == candidate) {
            webSocket = null;
        }
    }

    /**
     * Schedule reconnection with exponential backoff
     */
    private void scheduleReconnect() {
        int attempt = reconnectAttempts.incrementAndGet();
        int delaySeconds = Math.min((int) Math.pow(2, attempt - 1), MAX_RECONNECT_DELAY_SECONDS);

        log.info("Scheduling WhatsApp reconnect in {} seconds (attempt {})", delaySeconds, attempt);

        scheduler.schedule(this::connectWebSocket, delaySeconds, TimeUnit.SECONDS);
    }

    /**
     * Handle incoming WhatsApp message
     */
    void handleInboundMessage(String json) {
        try {
            JsonNode msg = objectMapper.readTree(json);

            // Check message type
            String type = msg.path("type").asText();
            if (!"message".equals(type)) {
                return;
            }

            String from = msg.path("from").asText();  // "1234567890@s.whatsapp.net"
            String fromName = msg.path("from_name").asText(null);
            String chatId = msg.path("chat").asText();
            String content = msg.path("content").asText();

            // Extract phone number for allowlist check
            String phoneNumber = from.contains("@") ? from.split("@")[0] : from;

            // Check allowlist using base class method
            if (!isAllowed(phoneNumber, fromName)) {
                return;
            }

            // Parse media URLs if present
            List<String> mediaUrls = parseMediaUrls(msg);

            // Build metadata
            Map<String, Object> metadata = new HashMap<>();
            if (!mediaUrls.isEmpty()) {
                metadata.put("media_urls", mediaUrls);
            }

            // Publish to message bus
        InboundMessage inbound = new InboundMessage(
            "whatsapp",
            from,
            chatId,
            content,
            metadata.isEmpty() ? null : metadata,
            "whatsapp:" + chatId,
            null,
            RequestIds.newId()
        );

            try {
                messageBus.publishInboundOrThrow(inbound);
            } catch (MessagePublishException e) {
                if (InboundQueuePolicy.shouldRejectOrPublish(e)) {
                    InboundQueuePolicy.notifyInboundQueueRejected(
                        log,
                        "whatsapp",
                        chatId,
                        InboundQueuePolicy.BUSY_MESSAGE,
                        () -> notifyInboundPublishRejected(
                            chatId,
                            InboundQueuePolicy.formatBusyMessage(null)
                        )
                    );
                }
            }
        } catch (JacksonException e) {
            log.warn("Ignoring malformed WhatsApp message payload");
        } catch (Exception e) {
            log.error("Error handling WhatsApp message", e);
        }
    }

    private void notifyInboundPublishRejected(String chatId, String message) {
        WebSocket socket = webSocket;
        if (socket == null || chatId == null) {
            return;
        }

        try {
            ObjectNode payload = objectMapper.createObjectNode();
            payload.put("type", "message");
            payload.put("to", chatId);
            payload.put("content", InboundQueuePolicy.formatBusyMessage(message));
            String json = objectMapper.writeValueAsString(payload);
            socket.send(json);
        } catch (Exception e) {
            log.error("Failed to notify WhatsApp user about queue saturation", e);
        }
    }

    /**
     * Parse media URLs from message
     */
    List<String> parseMediaUrls(JsonNode msg) {
        List<String> urls = new ArrayList<>();
        JsonNode mediaNode = msg.path("media");

        if (mediaNode.isArray()) {
            for (JsonNode urlNode : mediaNode) {
                if (urlNode.isTextual()) {
                    urls.add(urlNode.asText());
                }
            }
        } else if (mediaNode.isTextual()) {
            urls.add(mediaNode.asText());
        }

        return urls;
    }

    /**
     * Send a response message to WhatsApp
     */
    @Override
    public void send(OutboundMessage msg) {
        if (msg == null || !"whatsapp".equals(msg.channel())) {
            return;
        }
        if (!running) {
            log.warn("Ignoring outbound WhatsApp message while channel is not running");
            return;
        }

        try {
            WebSocket socket = webSocket;
            if (socket == null) {
                log.warn("WhatsApp WebSocket is not available");
                return;
            }
            if (socket != webSocket) {
                log.warn("WhatsApp WebSocket changed during dispatch; skipping send");
                return;
            }

            ObjectNode payload = objectMapper.createObjectNode();
            payload.put("type", "message");
            payload.put("to", msg.chatId());
            payload.put("content", msg.content());

            String json = objectMapper.writeValueAsString(payload);
            if (!socket.send(json)) {
                log.warn("WhatsApp socket send returned false; message may not have been sent");
            }

        } catch (Exception e) {
            log.error("Failed to send WhatsApp message", e);
        }
    }
}
