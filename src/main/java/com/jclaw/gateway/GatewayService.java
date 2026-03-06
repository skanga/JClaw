package com.jclaw.gateway;

import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessagePublishException;
import com.jclaw.bus.MessageBus;
import com.jclaw.auth.AuthStore;
import com.jclaw.config.Config;
import com.jclaw.util.JsonMappers;
import com.jclaw.util.HttpResponseReader;
import com.jclaw.util.RequestIds;
import com.jclaw.util.TextUtils;
import com.jclaw.version.VersionInfo;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.websocket.WsConfig;
import io.javalin.websocket.WsContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.eclipse.jetty.http.HttpVersion;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.util.ssl.SslContextFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * HTTP Gateway Service for REST API access
 * Provides endpoints for agent interaction and system management
 */
public class GatewayService {
    private static final Logger log = LoggerFactory.getLogger(GatewayService.class);
    private static final ObjectMapper MAPPER = JsonMappers.json();
    private static final String AUTH_HEADER_NAME = "Authorization";
    private static final String AUTH_SCHEME = "Bearer";
    private static final String WEBSOCKET_SESSION_PREFIX = "ws:";
    private static final int AUTH_SCHEME_LENGTH = AUTH_SCHEME.length();
    private static final int MAX_HEADER_VALUE_LENGTH = 4096;
    private static final long MAX_HTTP_BODY_BYTES = HttpResponseReader.DEFAULT_MAX_BYTES;
    private static final long MAX_WEBSOCKET_MESSAGE_BYTES = HttpResponseReader.DEFAULT_MAX_BYTES;
    private static final int DEFAULT_MAX_WEBSOCKET_CONNECTIONS = 1000;
    private static final String HEADER_NAME_TCHARS = "!#$%&'*+-.^_`|~";

    private final Config config;
    private final MessageBus messageBus;
    private final Map<String, WsContext> wsConnections;
    private final Object wsConnectionsLock = new Object();
    private final int maxWebSocketConnections;
    private final String requiredToken;
    private final String requiredTokenHeader;
    private final boolean authRequired;
    private final boolean allowInsecureHttp;
    private final boolean trustProxy;
    private final int trustedHops;
    private final GatewayRateLimiter rateLimiter;
    private Javalin app;
    private volatile boolean running;
    private final Object lifecycleLock = new Object();

    public GatewayService(Config config, MessageBus messageBus) {
        this.config = config == null ? Config.createDefault() : config;
        this.messageBus = messageBus;
        this.wsConnections = new java.util.LinkedHashMap<>(16, 0.75f, true);
        this.running = false;

        // Default to a safe bind target so gateway starts even when config is missing.
        Config.GatewayConfig gatewayConfig = this.config.gateway() == null
            ? new Config.GatewayConfig("127.0.0.1", 8080)
            : this.config.gateway();
        Config.GatewayAuth auth = gatewayConfig.auth();
        Config.GatewayRateLimit rateLimit = gatewayConfig.rateLimit();
        boolean publicHost = isPublicHost(gatewayConfig.host());
        validateGatewayTlsConfiguration(gatewayConfig.tls());

        this.requiredToken = auth == null ? null : auth.token();
        this.requiredTokenHeader = auth == null || auth.requiredTokenHeader() == null || auth.requiredTokenHeader().isBlank()
            ? "X-API-Key"
            : auth.requiredTokenHeader();
        this.authRequired = shouldRequireAuth(gatewayConfig);
        this.allowInsecureHttp = gatewayConfig.allowInsecureHttp();
        this.trustProxy = gatewayConfig.trustProxy();
        this.trustedHops = gatewayConfig.trustedHops() == null ? 1 : Math.max(1, gatewayConfig.trustedHops());
        warnIfLoopbackAuthNotExplicitlyConfigured(gatewayConfig);
        logGatewayTransportSecurity(gatewayConfig);
        if (this.authRequired && !hasToken(this.requiredToken) && !allowInsecureHttp) {
            throw new IllegalStateException(
                "Gateway auth is required but gateway.auth.token is missing or blank for host: " + gatewayConfig.host()
            );
        }
        Config.GatewayRateLimit effectiveRateLimit = rateLimit;
        boolean rateLimitEnabled = effectiveRateLimit != null && effectiveRateLimit.enabled();
        if (effectiveRateLimit == null && publicHost) {
            effectiveRateLimit = new Config.GatewayRateLimit(true, 60, 60);
            rateLimitEnabled = true;
        }
        if (publicHost && !allowInsecureHttp && !isTlsEnabled(gatewayConfig.tls())) {
            throw new IllegalStateException(
                "Gateway is bound to a public host without TLS; enable gateway.tls or set gateway.allow_insecure_http=true to override"
            );
        }
        if (publicHost && !allowInsecureHttp && !hasToken(this.requiredToken)) {
            throw new IllegalStateException(
                "Gateway is bound to a public host without authentication; configure gateway.auth.token or set gateway.allow_insecure_http=true to override"
            );
        }
        if (publicHost && !rateLimitEnabled) {
            log.warn(
                "Gateway rate limiting is disabled for public host {}:{}; set gateway.rate_limit.enabled=true to enable protection",
                gatewayConfig.host(),
                gatewayConfig.port()
            );
        }
        this.rateLimiter = new GatewayRateLimiter(
            rateLimitEnabled,
            effectiveRateLimit == null ? 60 : effectiveRateLimit.maxRequests(),
            effectiveRateLimit == null ? 60 : effectiveRateLimit.windowSeconds()
        );
        int configuredMaxWebSocketConnections = gatewayConfig == null || gatewayConfig.maxWebSocketConnections() == null
            ? DEFAULT_MAX_WEBSOCKET_CONNECTIONS
            : gatewayConfig.maxWebSocketConnections();
        this.maxWebSocketConnections = Math.max(1, configuredMaxWebSocketConnections);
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

            // Serialize lifecycle changes so concurrent startup/shutdown doesn't race.
            Config.GatewayConfig gatewayConfig = this.config.gateway() == null
                ? new Config.GatewayConfig("127.0.0.1", 8080)
                : this.config.gateway();
            Config.GatewayTls tlsConfig = gatewayConfig.tls();
            String host = gatewayConfig.host();
            int port = gatewayConfig.port();

            AtomicReference<ServerConnector> sslConnectorRef = new AtomicReference<>();
            Javalin appInstance = Javalin.create(cfg -> {
                cfg.showJavalinBanner = false;
                if (isTlsEnabled(tlsConfig)) {
                    configureSslConnector(cfg.jetty, host, port, tlsConfig, sslConnectorRef);
                    cfg.jetty.modifyServer(server -> {
                        ServerConnector connector = sslConnectorRef.get();
                        if (connector != null) {
                            server.setConnectors(new org.eclipse.jetty.server.Connector[]{connector});
                        }
                    });
                }
            });

            appInstance.after(ctx -> applySecurityHeaders(ctx));

            // Health check
            appInstance.get("/health", ctx -> {
                if (isCrossOrigin(ctx)) {
                    return;
                }
                ctx.json(buildPublicHealthPayload());
            });

            // Admin health/status endpoint (requires authentication)
            appInstance.get("/admin/status", ctx -> {
                if (isCrossOrigin(ctx)) {
                    return;
                }
                if (!authorizeAdminRequest(ctx)) {
                    return;
                }
                ctx.json(buildStatusPayload());
            });

            // Ready / status endpoint (authenticated)
            appInstance.get("/status", ctx -> {
                if (isCrossOrigin(ctx)) {
                    return;
                }
                if (!authorizeAdminRequest(ctx)) {
                    return;
                }
                ctx.json(buildStatusPayload());
            });

            // Agent message endpoint
            appInstance.post("/agent/message", ctx -> {
                if (isCrossOrigin(ctx)) {
                    return;
                }
                if (!rateLimit(httpClientId(ctx))) {
                    sendRateLimitError(ctx);
                    return;
                }
                if (!authorizeHttpRequest(ctx)) {
                    return;
                }
                handleAgentMessage(ctx);
            });

            // Agent status
            appInstance.get("/agent/status", ctx -> {
                if (isCrossOrigin(ctx)) {
                    return;
                }
                if (!rateLimit(httpClientId(ctx))) {
                    sendRateLimitError(ctx);
                    return;
                }
                if (!authorizeHttpRequest(ctx)) {
                    return;
                }
                ctx.json(Map.of(
                    "status", "running",
                    "messageBus", "connected"
                ));
            });

            // Version info
            appInstance.get("/version", ctx -> {
                if (isCrossOrigin(ctx)) {
                    return;
                }
                ctx.json(Map.of(
                    "version", VersionInfo.version(),
                    "java", System.getProperty("java.version")
                ));
            });

            // WebSocket endpoint
            appInstance.ws("/ws", this::configureWebSocket);

            if (isTlsEnabled(tlsConfig)) {
                appInstance.start();
            } else {
                appInstance.start(host, port);
            }
            this.app = appInstance;
            running = true;

            String scheme = isTlsEnabled(tlsConfig) ? "https" : "http";
            log.info("Gateway service started on {}://{}:{}", scheme, host, port);
        }
    }

    private static void validateGatewayTlsConfiguration(Config.GatewayTls tlsConfig) {
        if (tlsConfig == null || !tlsConfig.enabled()) {
            return;
        }
        if (!TextUtils.hasText(tlsConfig.keyStorePath())) {
            throw new IllegalStateException(
                "Gateway TLS is enabled but gateway.tls.key_store_path is missing or blank"
            );
        }
        if (!TextUtils.hasText(tlsConfig.keyStorePassword())) {
            throw new IllegalStateException(
                "Gateway TLS is enabled but gateway.tls.key_store_password is missing or blank"
            );
        }
    }

    private static boolean isTlsEnabled(Config.GatewayTls tlsConfig) {
        return tlsConfig != null && tlsConfig.enabled();
    }

    private static String tlsKeyManagerPassword(Config.GatewayTls tlsConfig) {
        if (tlsConfig == null) {
            return null;
        }
        String keyManagerPassword = tlsConfig.keyManagerPassword();
        return TextUtils.hasText(keyManagerPassword) ? keyManagerPassword : tlsConfig.keyStorePassword();
    }

    private static void configureSslConnector(
        io.javalin.config.JettyConfig jettyConfig,
        String host,
        int port,
        Config.GatewayTls tlsConfig,
        AtomicReference<ServerConnector> connectorRef
    ) {
        SslContextFactory.Server sslContextFactory = new SslContextFactory.Server();
        sslContextFactory.setKeyStoreType(tlsConfig.keyStoreType());
        sslContextFactory.setKeyStorePath(tlsConfig.keyStorePath());
        sslContextFactory.setKeyStorePassword(tlsConfig.keyStorePassword());
        sslContextFactory.setKeyManagerPassword(tlsKeyManagerPassword(tlsConfig));
        sslContextFactory.setProtocol(tlsConfig.protocol());

        jettyConfig.addConnector((server, httpConfiguration) -> {
            HttpConfiguration httpsConfig = new HttpConfiguration(httpConfiguration);
            httpsConfig.setSecureScheme("https");
            httpsConfig.setSecurePort(port);
            httpsConfig.addCustomizer(new SecureRequestCustomizer());

            ServerConnector connector = new ServerConnector(
                server,
                new SslConnectionFactory(sslContextFactory, HttpVersion.HTTP_1_1.asString()),
                new HttpConnectionFactory(httpsConfig)
            );
            connector.setHost(host);
            connector.setPort(port);
            if (connectorRef != null) {
                connectorRef.set(connector);
            }
            return connector;
        });
    }

    /**
     * Configure WebSocket endpoint
     */
    private void configureWebSocket(WsConfig ws) {
        ws.onConnect(ctx -> {
            if (isCrossOrigin(ctx)) {
                sendWsError(ctx, "cross-origin requests are disabled");
                try {
                    ctx.closeSession();
                } catch (Exception ignored) {
                    // best effort
                }
                return;
            }
            if (!rateLimit(webSocketClientId(ctx))) {
                sendWsError(ctx, "rate limit exceeded");
                try {
                    ctx.closeSession();
                } catch (Exception ignored) {
                    // best effort
                }
                return;
            }
            if (!authorizeWebSocket(ctx)) {
                sendWsError(ctx, "unauthorized");
                try {
                    ctx.closeSession();
                } catch (Exception ignored) {
                    // best effort
                }
                return;
            }

            String sessionId = ctx.sessionId();
            // Keep latest connection for sessionId since there is only a single response path.
            registerWebSocketConnection(sessionId, ctx);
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
                if (isCrossOrigin(ctx)) {
                    sendWsError(ctx, "cross-origin requests are disabled");
                    return;
                }
                if (!rateLimit(webSocketClientId(ctx))) {
                    sendWsError(ctx, "rate limit exceeded");
                    return;
                }
                if (!authorizeWebSocket(ctx)) {
                    return;
                }

                // Validate shape of incoming frame only after cheap checks (auth/rate limit).
                String message = ctx.message();
                if (isWsPayloadTooLarge(message)) {
                    sendWsError(ctx, "message too large");
                    return;
                }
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
                sendWsError(ctx, "internal error");
            }
        });

        ws.onClose(ctx -> {
            String sessionId = ctx.sessionId();
            removeWebSocketConnection(sessionId);
            log.info("WebSocket disconnected: {}", sessionId);
        });

        ws.onError(ctx -> {
            removeWebSocketConnection(ctx.sessionId());
            log.error("WebSocket error: {}", ctx.error() != null ? ctx.error().getMessage() : "unknown");
        });
    }

    /**
     * Handle WebSocket message - publishes to message bus
     */
    private void handleWebSocketMessage(WsContext ctx, Map<String, Object> data) {
        try {
            String requestId = resolveRequestId(readWsHeader(ctx, "X-Request-Id"));
            MDC.put("requestId", requestId);
            String userMessage = (String) data.get("message");
            String sessionKey = websocketSessionKey(
                ctx,
                (String) data.get("session")
            );

            if (userMessage == null || userMessage.isEmpty()) {
                sendWsError(ctx, "message is required");
                return;
            }

            // Store WebSocket context for response routing so async replies find the correct session.
            String sessionId = ctx.sessionId();
            if (sessionId == null || sessionId.isBlank()) {
                sessionId = "unknown";
            }
            registerWebSocketConnection(sessionId, ctx);

            InboundMessage inbound = new InboundMessage(
                "websocket",
                sessionId,
                sessionId,
                userMessage,
                null,
                sessionKey,
                null,
                requestId
            );

            if (!messageBus.publishInbound(inbound)) {
                sendWsError(ctx, "message queue full");
                return;
            }

            log.info("Published WebSocket message to bus: session={}, requestId={}, length={}", sessionKey, requestId, userMessage.length());
        } catch (Exception e) {
            log.error("Error handling WebSocket message", e);
            sendWsError(ctx, "internal error");
        } finally {
            MDC.remove("requestId");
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

            for (WsContext ctx : snapshotWebSocketConnections()) {
                if (isSessionOpen(ctx)) {
                    ctx.send(jsonMessage);
                }
            }
        } catch (Exception e) {
            log.error("Error broadcasting message", e);
        }
    }

    /**
     * Send a message to a specific WebSocket session
     */
    public void sendToSession(String sessionId, String message) {
        WsContext ctx = getWebSocketConnection(sessionId);
        if (isSessionOpen(ctx)) {
            try {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("type", "response");
                payload.put("message", message);
                payload.put("session", sessionId);
                String requestId = MDC.get("requestId");
                if (requestId != null) {
                    payload.put("requestId", requestId);
                }
                ctx.send(MAPPER.writeValueAsString(payload));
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
            // Close sockets explicitly so stale sessions cannot receive late replies.
            closeWebSocketSessions();
            synchronized (wsConnectionsLock) {
                wsConnections.clear();
            }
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
            String bodyText;
            try {
                bodyText = readHttpBodyText(ctx);
            } catch (PayloadTooLargeException e) {
                ctx.status(413).json(Map.of("error", "payload too large"));
                return;
            }
            if (bodyText == null || bodyText.isBlank()) {
                ctx.status(400).json(Map.of("error", "message is required"));
                return;
            }

            Map<String, Object> body;
            try {
                body = MAPPER.readValue(
                    bodyText,
                    new TypeReference<>() {}
                );
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                ctx.status(400).json(Map.of("error", "invalid json"));
                return;
            }

            String message = (String) body.get("message");
            String session = (String) body.getOrDefault("session", "http:default");

            if (message == null || message.isEmpty()) {
                ctx.status(400).json(Map.of("error", "message is required"));
                return;
            }

            String requestId = resolveRequestId(ctx.header("X-Request-Id"));
            MDC.put("requestId", requestId);

            ctx.header("X-Request-Id", requestId);

            InboundMessage inbound = new InboundMessage(
                "http",
                session,
                session,
                message,
                null,
                session,
                null,
                requestId
            );
            try {
                messageBus.publishInboundOrThrow(inbound);
            } catch (MessagePublishException e) {
                ctx.status(429).json(Map.of("error", "message queue full"));
                return;
            }

            log.info("Published HTTP message to bus: session={}, requestId={}, length={}", session, requestId, message.length());

            // Return accepted status - actual processing happens async
            ctx.status(202).json(Map.of(
                "status", "accepted",
                "session", session,
                "message", "Message queued for processing",
                "requestId", requestId
            ));
        } catch (Exception e) {
            log.error("Error processing agent message", e);
            ctx.status(500).json(Map.of("error", "internal error"));
        } finally {
            MDC.remove("requestId");
        }
    }

    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return app != null ? app.port() : 0;
    }

    private void closeWebSocketSessions() {
        List<WsContext> sessions = snapshotWebSocketConnections();
        for (WsContext sessionContext : sessions) {
            try {
                if (isSessionOpen(sessionContext)) {
                    sessionContext.session.close();
                }
            } catch (Exception e) {
                log.debug("Error while closing websocket session", e);
            }
        }
    }

    private void registerWebSocketConnection(String sessionId, WsContext ctx) {
        if (sessionId == null || ctx == null) {
            return;
        }

        List<WsContext> evictedConnections = new ArrayList<>();
        synchronized (wsConnectionsLock) {
            wsConnections.put(sessionId, ctx);

            while (wsConnections.size() > maxWebSocketConnections) {
                Map.Entry<String, WsContext> oldest = wsConnections.entrySet().iterator().next();
                if (oldest == null) {
                    break;
                }

                WsContext evictedContext = oldest.getValue();
                wsConnections.remove(oldest.getKey());
                if (evictedContext != null) {
                    evictedConnections.add(evictedContext);
                }
                log.warn(
                    "WebSocket connection limit reached ({}), evicting oldest session {}",
                    maxWebSocketConnections,
                    oldest.getKey()
                );
            }
        }

        for (WsContext evictedContext : evictedConnections) {
            if (evictedContext != null && evictedContext != ctx) {
                closeWebSocketConnection(evictedContext);
            }
        }
    }

    private void removeWebSocketConnection(String sessionId) {
        if (sessionId == null) {
            return;
        }
        synchronized (wsConnectionsLock) {
            wsConnections.remove(sessionId);
        }
    }

    private WsContext getWebSocketConnection(String sessionId) {
        if (sessionId == null) {
            return null;
        }
        synchronized (wsConnectionsLock) {
            return wsConnections.get(sessionId);
        }
    }

    private List<WsContext> snapshotWebSocketConnections() {
        synchronized (wsConnectionsLock) {
            return new ArrayList<>(wsConnections.values());
        }
    }

    private int webSocketConnectionCount() {
        synchronized (wsConnectionsLock) {
            return wsConnections.size();
        }
    }

    private void closeWebSocketConnection(WsContext ctx) {
        try {
            if (isSessionOpen(ctx)) {
                ctx.session.close();
            }
        } catch (Exception e) {
            log.debug("Error while closing websocket session", e);
        }
    }

    private boolean authorizeHttpRequest(Context ctx) {
        if (!authRequired) {
            return true;
        }

        String provided = normalizeAuthToken(
            readHttpHeader(ctx, requiredTokenHeader),
            requiredTokenHeader
        );
        // Accept custom header names, but also support standard Authorization/Bearer when configured.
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

    private boolean authorizeAdminRequest(Context ctx) {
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
        if (!authRequired) {
            return true;
        }

        String provided = normalizeAuthToken(
            readWsHeader(ctx, requiredTokenHeader),
            requiredTokenHeader
        );
        // For WebSocket auth, mirror HTTP lookup behavior to keep behavior consistent.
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

    private static boolean shouldRequireAuth(Config.GatewayConfig gatewayConfig) {
        if (gatewayConfig == null) {
            return false;
        }
        Config.GatewayAuth auth = gatewayConfig.auth();
        if (auth != null && auth.required() != null) {
            return auth.required();
        }
        return isPublicHost(gatewayConfig.host());
    }

    private static boolean hasToken(String token) {
        return token != null && !token.isBlank();
    }

    private void warnIfLoopbackAuthNotExplicitlyConfigured(Config.GatewayConfig gatewayConfig) {
        if (gatewayConfig == null) {
            return;
        }
        if (!isLoopbackHost(gatewayConfig.host())) {
            return;
        }
        Config.GatewayAuth auth = gatewayConfig.auth();
        if (auth == null || auth.required() == null) {
            log.warn(
                "Gateway is bound to a loopback host ({}) with gateway.auth.required unset; "
                    + "auth is optional by default for loopback and should be explicitly enabled for production-hardening.",
                gatewayConfig.host()
            );
        }
    }

    private void logGatewayTransportSecurity(Config.GatewayConfig gatewayConfig) {
        if (gatewayConfig == null) {
            return;
        }
        Config.GatewayTls tls = gatewayConfig.tls();
        if (isTlsEnabled(tls)) {
            log.info(
                "Gateway TLS is enabled on {}:{} using keystore {} (type {}, protocol {})",
                gatewayConfig.host(),
                gatewayConfig.port(),
                TextUtils.hasText(tls.keyStorePath()) ? "configured" : "missing",
                tls.keyStoreType(),
                tls.protocol()
            );
            return;
        }
        String host = gatewayConfig.host();
        int port = gatewayConfig.port();
        if (isPublicHost(host)) {
            log.warn(
                "Gateway runs over plain HTTP ({}:{}) on a public-facing host. Javalin is not configured with TLS here; "
                    + "configure TLS at an edge proxy (Nginx/Traefik/Cloud LB) before exposing publicly.",
                host,
                port
            );
            return;
        }
        log.warn(
            "Gateway runs over plain HTTP only ({}:{}); use HTTPS on the public edge and keep this endpoint protected.",
            host,
            port
        );
    }

    private static boolean isPublicHost(String host) {
        return !isLoopbackHost(host);
    }

    private static boolean isLoopbackHost(String host) {
        if (host == null) {
            return true;
        }
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        if (normalized.isBlank()) {
            return true;
        }
        if ("localhost".equals(normalized) || "::1".equals(normalized)) {
            return true;
        }

        // Common IPv6 loopback variants
        if ("[::1]".equals(normalized) || "0:0:0:0:0:0:0:1".equals(normalized)
            || "[0:0:0:0:0:0:0:1]".equals(normalized)) {
            return true;
        }

        // For explicit loopback addresses, InetAddress gives a strong signal.
        try {
            return InetAddress.getByName(stripPortAndBrackets(normalized)).isLoopbackAddress();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String stripPortAndBrackets(String host) {
        String normalized = host;
        if (normalized.startsWith("[")) {
            int end = normalized.indexOf("]");
            if (end > 1) {
                normalized = normalized.substring(1, end);
            }
        }

        int colonIndex = normalized.lastIndexOf(":");
        if (normalized.contains(".") && colonIndex > normalized.lastIndexOf(".") && colonIndex > 0) {
            return normalized.substring(0, colonIndex);
        }
        if (normalized.startsWith("::") && normalized.indexOf(":") != normalized.lastIndexOf(":")) {
            return normalized;
        }
        if (normalized.startsWith("[") || !normalized.contains(":")) {
            return normalized;
        }
        return normalized.substring(0, colonIndex);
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
        // Reject invalid characters and line breaks to avoid malformed header lookup and header injection.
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

    private void applySecurityHeaders(Context ctx) {
        ctx.header("X-Frame-Options", "DENY");
        ctx.header("X-Content-Type-Options", "nosniff");
        ctx.header("Referrer-Policy", "no-referrer");
        ctx.header("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
        ctx.header("Cross-Origin-Opener-Policy", "same-origin");
        ctx.header("Cross-Origin-Resource-Policy", "same-origin");
        ctx.header("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'; object-src 'none'; base-uri 'none'; form-action 'none'");
    }

    private Map<String, Object> buildPublicHealthPayload() {
        return Map.of("status", "ok");
    }

    private Map<String, Object> buildStatusPayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        Map<String, Object> providers = providerConnectivity();

        int inboundDepth = messageBus.inboundQueueDepth();
        int outboundDepth = messageBus.outboundQueueDepth();
        int inboundCapacity = messageBus.inboundQueueCapacity();
        int outboundCapacity = messageBus.outboundQueueCapacity();

        boolean busClosed = messageBus.isClosed();
        boolean inboundOverloaded = inboundDepth >= Math.max(1, (int) (inboundCapacity * 0.9));
        boolean outboundOverloaded = outboundDepth >= Math.max(1, (int) (outboundCapacity * 0.9));

        boolean providerDegraded = providers.values().stream().anyMatch(value -> {
            if (!(value instanceof Map<?, ?> map)) {
                return false;
            }
            Object configured = map.get("configured");
            Object connected = map.get("connected");
            return Boolean.TRUE.equals(configured) && !Boolean.TRUE.equals(connected);
        });

        String status = "ok";
        if (busClosed) {
            status = "down";
        } else if (inboundOverloaded || outboundOverloaded || providerDegraded) {
            status = "degraded";
        }

        payload.put("status", status);
        payload.put("service", "jclaw");
        payload.put("version", VersionInfo.version());
        payload.put("bus", Map.of(
            "closed", busClosed,
            "inbound", Map.of(
                "depth", inboundDepth,
                "capacity", inboundCapacity,
                "dropped", messageBus.droppedInboundCount()
            ),
            "outbound", Map.of(
                "depth", outboundDepth,
                "capacity", outboundCapacity,
                "dropped", messageBus.droppedOutboundCount()
            )
        ));
        payload.put("queueDepth", Map.of(
            "inbound", inboundDepth,
            "outbound", outboundDepth
        ));
        payload.put("providerConnectivity", providers);
        payload.put("activeWebSocketSessions", webSocketConnectionCount());
        payload.put("load", Map.of(
            "inboundOverloaded", inboundOverloaded,
            "outboundOverloaded", outboundOverloaded
        ));
        return payload;
    }

    private Map<String, Object> providerConnectivity() {
        Config.ProvidersConfig providers = config.providers();
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("anthropic", providerStatus("anthropic", providers == null ? null : providers.anthropic()));
        values.put("openai", providerStatus("openai", providers == null ? null : providers.openai()));
        values.put("openrouter", providerStatus("openrouter", providers == null ? null : providers.openrouter()));
        values.put("groq", providerStatus("groq", providers == null ? null : providers.groq()));
        values.put("zhipu", providerStatus("zhipu", providers == null ? null : providers.zhipu()));
        values.put("gemini", providerStatus("gemini", providers == null ? null : providers.gemini()));
        values.put("vllm", providerStatus("vllm", providers == null ? null : providers.vllm()));
        values.put("nvidia", providerStatus("nvidia", providers == null ? null : providers.nvidia()));
        values.put("github_copilot", providerStatus("github_copilot", providers == null ? null : providers.githubCopilot()));
        return values;
    }

    private Map<String, Object> providerStatus(String providerName, Config.ProviderInfo provider) {
        Map<String, Object> status = new LinkedHashMap<>();
        if (provider == null) {
            status.put("configured", false);
            status.put("connected", false);
            status.put("status", "not_configured");
            return status;
        }

        boolean hasApiKey = TextUtils.hasText(provider.apiKey());
        boolean hasAuthMethod = TextUtils.hasText(provider.authMethod());
        boolean hasStoredCredential = hasAuthMethod && AuthStore.hasCredential(providerName);
        boolean hasEndpoint = TextUtils.hasText(provider.apiBase()) || TextUtils.hasText(provider.connectMode());
        boolean connected = hasApiKey || hasStoredCredential || hasEndpoint;

        status.put("configured", hasApiKey || hasAuthMethod || hasEndpoint);
        status.put("connected", connected);
        status.put("status", connected ? "connected" : "not_connected");
        return status;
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
            log.warn("Failed to send WebSocket error response", e);
        }
    }

    private void sendWsError(WsContext ctx, Throwable e) {
        sendWsError(ctx, "internal error");
    }

    private String httpClientId(Context ctx) {
        String ip = ctx == null || ctx.ip() == null ? "unknown" : ctx.ip();
        String forwarded = trustProxy ? firstForwardedFor(ctx == null ? null : ctx.header("X-Forwarded-For")) : null;
        String client = forwarded != null ? forwarded : ip;
        return "http:" + client;
    }

    private String webSocketClientId(WsContext ctx) {
        if (ctx == null) {
            return "ws:unknown";
        }

        try {
            SocketAddress remoteAddress = ctx.session != null ? ctx.session.getRemoteAddress() : null;
            if (remoteAddress != null) {
                String forwarded = trustProxy ? firstForwardedFor(readWsHeader(ctx, "X-Forwarded-For")) : null;
                String client = forwarded != null ? forwarded : normalizeRemoteAddress(remoteAddress);
                return "ws:" + client;
            }
        } catch (Exception e) {
            log.debug("Failed to read websocket remote address", e);
        }

        return "ws:" + (ctx.sessionId() == null ? "unknown" : ctx.sessionId());
    }

    private String normalizeRemoteAddress(SocketAddress remoteAddress) {
        if (remoteAddress instanceof InetSocketAddress inetSocketAddress && inetSocketAddress.getAddress() != null) {
            return inetSocketAddress.getAddress().getHostAddress();
        }
        return remoteAddress == null ? "unknown" : remoteAddress.toString();
    }

    private String firstForwardedFor(String headerValue) {
        if (headerValue == null || headerValue.isBlank()) {
            return null;
        }
        String[] parts = headerValue.split(",");
        if (parts.length == 0) {
            return null;
        }
        String candidate = parts[0].trim();
        if (candidate.isEmpty()) {
            return null;
        }
        return candidate;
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

    private String websocketSessionKey(WsContext ctx, String rawSession) {
        String session = rawSession;
        if (session == null || session.isBlank()) {
            session = ctx == null || ctx.sessionId() == null ? "unknown" : ctx.sessionId();
        }
        if (session == null || session.isBlank()) {
            return WEBSOCKET_SESSION_PREFIX + "unknown";
        }
        String normalized = session.strip();
        return normalized.startsWith(WEBSOCKET_SESSION_PREFIX) ? normalized : WEBSOCKET_SESSION_PREFIX + normalized;
    }

    private static boolean isSessionOpen(WsContext ctx) {
        if (ctx == null) {
            return false;
        }
        try {
            return ctx.session != null && ctx.session.isOpen();
        } catch (Exception e) {
            return false;
        }
    }

    private String readHttpBodyText(Context ctx) throws IOException, PayloadTooLargeException {
        if (ctx == null || MAX_HTTP_BODY_BYTES <= 0) {
            return "";
        }

        long contentLength = ctx.req().getContentLengthLong();
        if (contentLength > MAX_HTTP_BODY_BYTES) {
            throw new PayloadTooLargeException();
        }

        try (InputStream input = ctx.bodyInputStream()) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            long bytesRead = 0L;

            while ((read = input.read(buffer)) != -1) {
                bytesRead += read;
                if (bytesRead > MAX_HTTP_BODY_BYTES) {
                    throw new PayloadTooLargeException();
                }
                output.write(buffer, 0, read);
            }
            return output.toString(StandardCharsets.UTF_8);
        }
    }

    private static final class PayloadTooLargeException extends Exception {
        private PayloadTooLargeException() {
            super("Request payload exceeds maximum size");
        }
    }

    private boolean isWsPayloadTooLarge(String message) {
        if (message == null || MAX_WEBSOCKET_MESSAGE_BYTES <= 0) {
            return false;
        }
        // Stream through code points to avoid allocating a full UTF-8 byte array for large messages.
        long remaining = MAX_WEBSOCKET_MESSAGE_BYTES;
        for (int i = 0; i < message.length(); ) {
            int codePoint = message.codePointAt(i);
            remaining -= utf8Length(codePoint);
            if (remaining < 0) {
                return true;
            }
            i += Character.charCount(codePoint);
        }
        return false;
    }

    private static int utf8Length(int codePoint) {
        if (codePoint <= 0x7F) {
            return 1;
        }
        if (codePoint <= 0x7FF) {
            return 2;
        }
        if (codePoint <= 0xFFFF) {
            return 3;
        }
        return 4;
    }

    private String resolveRequestId(String incoming) {
        return RequestIds.coerce(incoming);
    }

    /**
     * Rejects any request that carries an HTTP {@code Origin} header.
     *
     * <p>This gateway is designed exclusively for programmatic clients (CLI, channel adapters,
     * native apps). Browser-originated cross-origin requests are not a supported use case, so
     * permitting them would only expand the attack surface without benefit.
     *
     * <p>Browsers send {@code Origin} on cross-origin fetches and WebSocket upgrades. Native and
     * server-side clients typically do not send it at all, so this check does not affect them.
     *
     * <p>This is an intentional architectural decision, not a placeholder. If browser clients
     * ever become a supported use case, replace this method with an origin allowlist checked
     * against {@code gateway.cors.allow_origins} in config.
     */
    private boolean isCrossOrigin(Context ctx) {
        String origin = ctx.header("Origin");
        if (origin != null && !origin.isBlank()) {
            log.warn("Blocked cross-origin HTTP request from Origin {}", origin);
            ctx.status(403).result("Cross-origin requests are disabled for this gateway");
            return true;
        }
        return false;
    }

    /** @see #isCrossOrigin(Context) */
    private boolean isCrossOrigin(WsContext ctx) {
        String origin = ctx.header("Origin");
        if (origin != null && !origin.isBlank()) {
            log.warn("Blocked cross-origin WebSocket request from Origin {}", origin);
            return true;
        }
        return false;
    }

    private static final class GatewayRateLimiter {
        private final boolean enabled;
        private final int maxRequests;
        private final long windowMillis;
        private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
        private final AtomicInteger operationsSincePrune = new AtomicInteger();
        private volatile long lastPruneMillis = 0L;

        private GatewayRateLimiter(boolean enabled, int maxRequests, int windowSeconds) {
            this.enabled = enabled;
            // Keep bounded defaults so odd config values cannot disable protection.
            this.maxRequests = maxRequests > 0 ? maxRequests : 100;
            this.windowMillis = Math.max(1L, (long) windowSeconds > 0 ? windowSeconds : 1) * 1000L;
        }

        private boolean tryAcquire(String clientId) {
            if (!enabled) {
                return true;
            }
            String safeClientId = (clientId == null || clientId.isBlank()) ? "unknown" : clientId;
            long now = Instant.now().toEpochMilli();

            // Periodic cleanup keeps the per-client map from growing indefinitely.
            maybePrune(now);

            Window state = windows.compute(safeClientId, (key, existing) -> {
                if (existing == null || now - existing.windowStartMillis >= windowMillis) {
                    return new Window(now, 1);
                }
                // Snapshot the increment so callers always observe a stable count.
                int nextRequests = existing.requests + 1;
                return new Window(existing.windowStartMillis, nextRequests);
            });

            return state.requests <= maxRequests;
        }

        private void pruneOldWindows(long now) {
            long cutoff = now - (windowMillis * 4L);
            windows.entrySet().removeIf(entry ->
                entry.getValue().windowStartMillis < cutoff
            );
        }

        private void maybePrune(long now) {
            // Prune at most every 256 acquisitions and not more than once per window length.
            if (operationsSincePrune.incrementAndGet() < 256) {
                return;
            }
            if (lastPruneMillis + windowMillis > now) {
                return;
            }
            // Reset counters before pruning to avoid stampeding; exactness is not critical.
            operationsSincePrune.set(0);
            lastPruneMillis = now;
            pruneOldWindows(now);
        }

        private static final class Window {
            private final long windowStartMillis;
            private final int requests;

            private Window(long windowStartMillis, int requests) {
                this.windowStartMillis = windowStartMillis;
                this.requests = requests;
            }
        }
    }
}
