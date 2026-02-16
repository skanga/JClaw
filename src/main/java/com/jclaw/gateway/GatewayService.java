package com.jclaw.gateway;

import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessageBus;
import com.jclaw.config.Config;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.websocket.WsConfig;
import io.javalin.websocket.WsContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * HTTP Gateway Service for REST API access
 * Provides endpoints for agent interaction and system management
 */
public class GatewayService {
    private static final Logger log = LoggerFactory.getLogger(GatewayService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Config config;
    private final MessageBus messageBus;
    private final ConcurrentHashMap<String, WsContext> wsConnections;
    private Javalin app;
    private volatile boolean running;

    public GatewayService(Config config, MessageBus messageBus) {
        this.config = config;
        this.messageBus = messageBus;
        this.wsConnections = new ConcurrentHashMap<>();
        this.running = false;
    }

    /**
     * Start the gateway service
     */
    public void start() {
        if (running) {
            log.warn("Gateway already running");
            return;
        }

        String host = config.gateway() != null ? config.gateway().host() : "0.0.0.0";
        int port = config.gateway() != null ? config.gateway().port() : 8080;

        app = Javalin.create(cfg -> {
            cfg.showJavalinBanner = false;
        });

        // Health check
        app.get("/health", ctx -> {
            ctx.json(Map.of(
                "status", "ok",
                "service", "jclaw",
                "version", "1.0.0-dev"
            ));
        });

        // Agent message endpoint
        app.post("/agent/message", this::handleAgentMessage);

        // Agent status
        app.get("/agent/status", ctx -> {
            ctx.json(Map.of(
                "status", "running",
                "messageBus", "connected"
            ));
        });

        // Version info
        app.get("/version", ctx -> {
            ctx.json(Map.of(
                "version", "1.0.0-dev",
                "java", System.getProperty("java.version")
            ));
        });

        // WebSocket endpoint
        app.ws("/ws", this::configureWebSocket);

        app.start(host, port);
        running = true;

        log.info("Gateway service started on {}:{}", host, port);
    }

    /**
     * Configure WebSocket endpoint
     */
    private void configureWebSocket(WsConfig ws) {
        ws.onConnect(ctx -> {
            String sessionId = ctx.sessionId();
            wsConnections.put(sessionId, ctx);
            log.info("WebSocket connected: {}", sessionId);

            // Send welcome message
            ctx.send(MAPPER.writeValueAsString(Map.of(
                "type", "welcome",
                "sessionId", sessionId,
                "message", "Connected to JClaw Gateway"
            )));
        });

        ws.onMessage(ctx -> {
            try {
                String message = ctx.message();
                Map<String, Object> data = MAPPER.readValue(
                    message,
                        new TypeReference<>() {
                        }
                );

                String type = (String) data.get("type");
                if ("message".equals(type)) {
                    handleWebSocketMessage(ctx, data);
                } else if ("ping".equals(type)) {
                    ctx.send(MAPPER.writeValueAsString(Map.of("type", "pong")));
                }
            } catch (Exception e) {
                log.error("Error processing WebSocket message", e);
                ctx.send(MAPPER.writeValueAsString(Map.of(
                    "type", "error",
                    "message", e.getMessage()
                )));
            }
        });

        ws.onClose(ctx -> {
            String sessionId = ctx.sessionId();
            wsConnections.remove(sessionId);
            log.info("WebSocket disconnected: {}", sessionId);
        });

        ws.onError(ctx -> {
            log.error("WebSocket error: {}", ctx.error() != null ? ctx.error().getMessage() : "unknown");
        });
    }

    /**
     * Handle WebSocket message - publishes to message bus
     */
    private void handleWebSocketMessage(WsContext ctx, Map<String, Object> data) {
        try {
            String userMessage = (String) data.get("message");
            String sessionKey = (String) data.getOrDefault("session", "ws:" + ctx.sessionId());

            if (userMessage == null || userMessage.isEmpty()) {
                ctx.send(MAPPER.writeValueAsString(Map.of(
                    "type", "error",
                    "message", "message is required"
                )));
                return;
            }

            // Store WebSocket context for response routing
            String sessionId = ctx.sessionId();
            wsConnections.put(sessionId, ctx);

            // Publish to message bus - will be processed by inbound loop in Main
            InboundMessage inbound = new InboundMessage(
                "websocket",     // channel
                sessionId,       // senderId
                sessionId,       // chatId
                userMessage,     // content
                null,            // metadata
                sessionKey,      // sessionKey
                null             // media
            );
            messageBus.publishInbound(inbound);

            log.info("Published WebSocket message to bus: session={}, length={}", sessionKey, userMessage.length());

        } catch (Exception e) {
            log.error("Error handling WebSocket message", e);
            try {
                ctx.send(MAPPER.writeValueAsString(Map.of(
                    "type", "error",
                    "message", e.getMessage()
                )));
            } catch (Exception ex) {
                log.error("Failed to send error response", ex);
            }
        }
    }

    /**
     * Broadcast a message to all connected WebSocket clients
     */
    public void broadcast(String message) {
        try {
            String jsonMessage = MAPPER.writeValueAsString(Map.of(
                "type", "broadcast",
                "message", message
            ));

            wsConnections.values().forEach(ctx -> {
                if (ctx.session.isOpen()) {
                    ctx.send(jsonMessage);
                }
            });
        } catch (Exception e) {
            log.error("Error broadcasting message", e);
        }
    }

    /**
     * Send a message to a specific WebSocket session
     */
    public void sendToSession(String sessionId, String message) {
        WsContext ctx = wsConnections.get(sessionId);
        if (ctx != null && ctx.session.isOpen()) {
            try {
                ctx.send(MAPPER.writeValueAsString(Map.of(
                    "type", "response",
                    "message", message,
                    "session", sessionId
                )));
                log.debug("Sent response to WebSocket session: {}", sessionId);
            } catch (Exception e) {
                log.error("Error sending message to session: {}", sessionId, e);
            }
        } else {
            log.warn("Cannot send to session {} - connection not found or closed", sessionId);
        }
    }

    /**
     * Stop the gateway service
     */
    public void stop() {
        if (!running) {
            return;
        }

        if (app != null) {
            app.stop();
        }

        running = false;
        log.info("Gateway service stopped");
    }

    /**
     * Handle agent message endpoint - publishes to message bus
     * Note: HTTP is synchronous but bus is async, so this returns immediately
     * For synchronous responses, clients should use WebSocket
     */
    private void handleAgentMessage(Context ctx) {
        try {
            Map<String, Object> body = MAPPER.readValue(
                ctx.body(),
                    new TypeReference<>() {
                    }
            );

            String message = (String) body.get("message");
            String session = (String) body.getOrDefault("session", "http:default");

            if (message == null || message.isEmpty()) {
                ctx.status(400).json(Map.of("error", "message is required"));
                return;
            }

            // Publish to message bus - will be processed by inbound loop in Main
            InboundMessage inbound = new InboundMessage(
                "http",      // channel
                session,     // senderId
                session,     // chatId
                message,     // content
                null,        // metadata
                session,     // sessionKey
                null         // media
            );
            messageBus.publishInbound(inbound);

            log.info("Published HTTP message to bus: session={}, length={}", session, message.length());

            // Return accepted status - actual processing happens async
            ctx.status(202).json(Map.of(
                "status", "accepted",
                "session", session,
                "message", "Message queued for processing"
            ));

        } catch (Exception e) {
            log.error("Error processing agent message", e);
            ctx.status(500).json(Map.of("error", e.getMessage()));
        }
    }

    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return app != null ? app.port() : 0;
    }
}
