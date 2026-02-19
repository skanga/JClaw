package com.jclaw.gateway;

import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessagePublishException;
import com.jclaw.bus.MessageBus;
import com.jclaw.config.Config;
import com.jclaw.util.JsonMappers;
import com.jclaw.version.VersionInfo;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.websocket.WsConfig;
import io.javalin.websocket.WsContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.List;

/**
 * HTTP Gateway Service for REST API access
 * Provides endpoints for agent interaction and system management
 */
public class GatewayService {
    private static final Logger log = LoggerFactory.getLogger(GatewayService.class);
    private static final ObjectMapper MAPPER = JsonMappers.json();
    private static final String AUTH_HEADER_NAME = "Authorization";
    private static final String AUTH_SCHEME = "Bearer";
    private static final int AUTH_SCHEME_LENGTH = AUTH_SCHEME.length();
    private static final int MAX_HEADER_VALUE_LENGTH = 4096;
    private static final String HEADER_NAME_TCHARS = "!#$%&'*+-.^_`|~";

    private final Config config;
    private final MessageBus messageBus;
    private final ConcurrentHashMap<String, WsContext> wsConnections;
    private final String requiredToken;
    private final String requiredTokenHeader;
    private final GatewayRateLimiter rateLimiter;
    private Javalin app;
    private volatile boolean running;
    private final Object lifecycleLock = new Object();

    public GatewayService(Config config, MessageBus messageBus) {
        this.config = config;
        this.messageBus = messageBus;
        this.wsConnections = new ConcurrentHashMap<>();
        this.running = false;

        Config.GatewayConfig gatewayConfig = config == null || config.gateway() == null
            ? new Config.GatewayConfig("0.0.0.0", 8080)
            : config.gateway();
        Config.GatewayAuth auth = gatewayConfig.auth();
        Config.GatewayRateLimit rateLimit = gatewayConfig.rateLimit();

        this.requiredToken = auth == null ? null : auth.token();
        this.requiredTokenHeader = auth == null || auth.requiredTokenHeader() == null || auth.requiredTokenHeader().isBlank()
            ? "X-API-Key"
            : auth.requiredTokenHeader();
        this.rateLimiter = new GatewayRateLimiter(
            rateLimit != null && rateLimit.enabled(),
            rateLimit == null ? 100 : rateLimit.maxRequests(),
            rateLimit == null ? 1 : rateLimit.windowSeconds()
        );
    }

    /**
     * Start the gateway service
     */
    public void start() {
        synchronized (lifecycleLock) {
            if (running) {
                log.warn("Gateway already running");
                return;
            }

            String host = config.gateway() != null ? config.gateway().host() : "0.0.0.0";
            int port = config.gateway() != null ? config.gateway().port() : 8080;

            Javalin appInstance = Javalin.create(cfg -> {
                cfg.showJavalinBanner = false;
            });

            // Health check
            appInstance.get("/health", ctx -> {
                ctx.json(Map.of(
                    "status", "ok",
                    "service", "jclaw",
                    "version", VersionInfo.version()
                ));
            });

            // Agent message endpoint
            appInstance.post("/agent/message", ctx -> {
                if (!authorizeHttpRequest(ctx)) {
                    return;
                }
                if (!rateLimit(httpClientId(ctx))) {
                    sendRateLimitError(ctx);
                    return;
                }
                handleAgentMessage(ctx);
            });

            // Agent status
            appInstance.get("/agent/status", ctx -> {
                ctx.json(Map.of(
                    "status", "running",
                    "messageBus", "connected"
                ));
            });

            // Version info
            appInstance.get("/version", ctx -> {
                ctx.json(Map.of(
                    "version", VersionInfo.version(),
                    "java", System.getProperty("java.version")
                ));
            });

            // WebSocket endpoint
            appInstance.ws("/ws", this::configureWebSocket);

            appInstance.start(host, port);
            this.app = appInstance;
            running = true;

            log.info("Gateway service started on {}:{}", host, port);
        }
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
            try {
                ctx.send(MAPPER.writeValueAsString(Map.of(
                    "type", "welcome",
                    "sessionId", sessionId,
                    "message", "Connected to JClaw Gateway"
                )));
            } catch (Exception ignored) {
                // Best effort.
            }
        });

        ws.onMessage(ctx -> {
            try {
                if (!authorizeWebSocket(ctx)) {
                    return;
                }
                if (!rateLimit(webSocketClientId(ctx))) {
                    sendWsError(ctx, "rate limit exceeded");
                    return;
                }

                String message = ctx.message();
                Map<String, Object> data = MAPPER.readValue(
                    message,
                    new TypeReference<>() {}
                );

                String type = (String) data.get("type");
                if ("message".equals(type)) {
                    handleWebSocketMessage(ctx, data);
                } else if ("ping".equals(type)) {
                    ctx.send(MAPPER.writeValueAsString(Map.of("type", "pong")));
                }
            } catch (Exception e) {
                log.error("Error processing WebSocket message", e);
                sendWsError(ctx, e.getMessage());
            }
        });

        ws.onClose(ctx -> {
            String sessionId = ctx.sessionId();
            wsConnections.remove(sessionId);
            log.info("WebSocket disconnected: {}", sessionId);
        });

        ws.onError(ctx -> {
            wsConnections.remove(ctx.sessionId());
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
                sendWsError(ctx, "message is required");
                return;
            }

            // Store WebSocket context for response routing
            String sessionId = ctx.sessionId();
            wsConnections.put(sessionId, ctx);

            InboundMessage inbound = new InboundMessage(
                "websocket",
                sessionId,
                sessionId,
                userMessage,
                null,
                sessionKey,
                null
            );

            try {
                messageBus.publishInboundOrThrow(inbound);
            } catch (MessagePublishException e) {
                sendWsError(ctx, "message queue full");
                return;
            }

            log.info("Published WebSocket message to bus: session={}, length={}", sessionKey, userMessage.length());
        } catch (Exception e) {
            log.error("Error handling WebSocket message", e);
            sendWsError(ctx, e.getMessage());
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

        synchronized (lifecycleLock) {
            if (!running) {
                return;
            }

            if (app != null) {
                try {
                    app.stop();
                } catch (Exception e) {
                    log.warn("Gateway stop failed while stopping HTTP server", e);
                }
            }

            running = false;
            closeWebSocketSessions();
            wsConnections.clear();
            app = null;
        }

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
                new TypeReference<>() {}
            );

            String message = (String) body.get("message");
            String session = (String) body.getOrDefault("session", "http:default");

            if (message == null || message.isEmpty()) {
                ctx.status(400).json(Map.of("error", "message is required"));
                return;
            }

            InboundMessage inbound = new InboundMessage(
                "http",
                session,
                session,
                message,
                null,
                session,
                null
            );
            try {
                messageBus.publishInboundOrThrow(inbound);
            } catch (MessagePublishException e) {
                ctx.status(429).json(Map.of("error", "message queue full"));
                return;
            }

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

    private void closeWebSocketSessions() {
        List<WsContext> sessions = new ArrayList<>(wsConnections.values());
        for (WsContext sessionContext : sessions) {
            try {
                if (sessionContext != null && sessionContext.session != null && sessionContext.session.isOpen()) {
                    sessionContext.session.close();
                }
            } catch (Exception e) {
                log.debug("Error while closing websocket session", e);
            }
        }
    }

    private boolean authorizeHttpRequest(Context ctx) {
        if (!hasAuthConfigured()) {
            return true;
        }

        String provided = normalizeAuthToken(
            readHttpHeader(ctx, requiredTokenHeader),
            requiredTokenHeader
        );
        if (provided == null && isAuthorizationHeader(requiredTokenHeader)) {
            provided = normalizeAuthToken(
                readHttpHeader(ctx, AUTH_HEADER_NAME),
                AUTH_HEADER_NAME
            );
        }

        if (!isExpectedToken(provided)) {
            ctx.status(401).json(Map.of("error", "unauthorized"));
            return false;
        }

        return true;
    }

    private boolean authorizeWebSocket(WsContext ctx) {
        if (!hasAuthConfigured()) {
            return true;
        }

        String provided = normalizeAuthToken(
            readWsHeader(ctx, requiredTokenHeader),
            requiredTokenHeader
        );
        if (provided == null && isAuthorizationHeader(requiredTokenHeader)) {
            provided = normalizeAuthToken(
                readWsHeader(ctx, AUTH_HEADER_NAME),
                AUTH_HEADER_NAME
            );
        }

        if (!isExpectedToken(provided)) {
            sendWsError(ctx, "unauthorized");
            return false;
        }

        return true;
    }

    private boolean hasAuthConfigured() {
        return requiredToken != null && !requiredToken.isBlank();
    }

    private boolean isExpectedToken(String providedToken) {
        if (requiredToken == null || requiredToken.isBlank() || providedToken == null) {
            return false;
        }

        return MessageDigest.isEqual(
            requiredToken.getBytes(StandardCharsets.UTF_8),
            providedToken.getBytes(StandardCharsets.UTF_8)
        );
    }

    private String readHttpHeader(Context ctx, String headerName) {
        String normalizedHeaderName = normalizeHeaderName(headerName);
        if (ctx == null || normalizedHeaderName == null) {
            return null;
        }
        try {
            return ctx.header(normalizedHeaderName);
        } catch (Exception e) {
            log.debug("Failed to read HTTP auth header '{}'", normalizedHeaderName, e);
            return null;
        }
    }

    private String normalizeHeaderName(String headerName) {
        if (headerName == null) {
            return null;
        }
        String normalized = headerName.strip();
        if (normalized.isEmpty()) {
            return null;
        }
        if (normalized.length() > MAX_HEADER_VALUE_LENGTH) {
            return null;
        }
        if (
            normalized.indexOf('\r') >= 0
                || normalized.indexOf('\n') >= 0
                || normalized.indexOf('\u0000') >= 0
        ) {
            return null;
        }
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if (!(Character.isLetterOrDigit(c) || HEADER_NAME_TCHARS.indexOf(c) >= 0 || c == '-' || c == '.')) {
                return null;
            }
        }
        return normalized;
    }

    private String normalizeHeaderValue(String headerName, String rawToken) {
        if (rawToken == null || headerName == null) {
            return null;
        }
        String token = rawToken.strip();
        if (token.isEmpty() || token.length() > MAX_HEADER_VALUE_LENGTH) {
            return null;
        }
        if (tokenContainsNewline(token)) {
            return null;
        }

        if (isAuthorizationHeader(headerName)) {
            token = stripBearerPrefix(token);
        }

        return token.isEmpty() ? null : token;
    }

    private String normalizeAuthToken(String rawToken, String headerName) {
        if (rawToken == null) {
            return null;
        }
        return normalizeHeaderValue(headerName, rawToken);
    }

    private String stripBearerPrefix(String token) {
        if (token.length() > AUTH_SCHEME_LENGTH
            && token.regionMatches(true, 0, AUTH_SCHEME, 0, AUTH_SCHEME_LENGTH)
            && Character.isWhitespace(token.charAt(AUTH_SCHEME_LENGTH))) {
            return token.substring(AUTH_SCHEME_LENGTH).strip();
        }
        return token;
    }

    private boolean tokenContainsNewline(String token) {
        return token.indexOf('\r') >= 0 || token.indexOf('\n') >= 0;
    }

    private boolean isAuthorizationHeader(String headerName) {
        return AUTH_HEADER_NAME.equalsIgnoreCase(headerName);
    }

    private boolean rateLimit(String clientId) {
        return rateLimiter.tryAcquire(clientId);
    }

    private void sendRateLimitError(Context ctx) {
        ctx.status(429).json(Map.of("error", "rate limit exceeded"));
    }

    private void sendWsError(WsContext ctx, String message) {
        try {
            ctx.send(MAPPER.writeValueAsString(Map.of(
                "type", "error",
                "message", message
            )));
        } catch (Exception e) {
            // best effort
        }
    }

    private void sendWsError(WsContext ctx, Throwable e) {
        sendWsError(ctx, e == null ? "unknown error" : e.getMessage());
    }

    private String httpClientId(Context ctx) {
        String ip = ctx == null || ctx.ip() == null ? "unknown" : ctx.ip();
        return "http:" + ip;
    }

    private String webSocketClientId(WsContext ctx) {
        return "ws:" + (ctx == null ? "unknown" : ctx.sessionId());
    }

    private String readWsHeader(WsContext ctx, String headerName) {
        String normalizedHeaderName = normalizeHeaderName(headerName);
        if (ctx == null || normalizedHeaderName == null) {
            return null;
        }
        try {
            return ctx.header(normalizedHeaderName);
        } catch (Exception e) {
            log.debug("Failed to read WebSocket auth header '{}'", normalizedHeaderName, e);
            return null;
        }
    }

    private static final class GatewayRateLimiter {
        private final boolean enabled;
        private final int maxRequests;
        private final long windowMillis;
        private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

        private GatewayRateLimiter(boolean enabled, int maxRequests, int windowSeconds) {
            this.enabled = enabled;
            this.maxRequests = maxRequests > 0 ? maxRequests : 100;
            this.windowMillis = Math.max(1L, (long) windowSeconds > 0 ? windowSeconds : 1) * 1000L;
        }

        private boolean tryAcquire(String clientId) {
            if (!enabled) {
                return true;
            }
            String safeClientId = (clientId == null || clientId.isBlank()) ? "unknown" : clientId;
            long now = Instant.now().toEpochMilli();

            pruneOldWindows(now);

            Window state = windows.compute(safeClientId, (key, existing) -> {
                if (existing == null || now - existing.windowStartMillis >= windowMillis) {
                    return new Window(now, 1);
                }
                existing.requests++;
                return existing;
            });

            return state.requests <= maxRequests;
        }

        private void pruneOldWindows(long now) {
            long cutoff = now - (windowMillis * 4L);
            windows.entrySet().removeIf(entry ->
                now - entry.getValue().windowStartMillis >= cutoff
            );
        }

        private static final class Window {
            private final long windowStartMillis;
            private int requests;

            private Window(long windowStartMillis, int requests) {
                this.windowStartMillis = windowStartMillis;
                this.requests = requests;
            }
        }
    }
}
