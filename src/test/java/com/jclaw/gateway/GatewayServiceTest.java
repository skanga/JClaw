package com.jclaw.gateway;

import com.jclaw.bus.MessageBus;
import com.jclaw.bus.InboundMessage;
import com.jclaw.Main;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.javalin.http.Context;
import io.javalin.websocket.WsContext;
import org.mockito.Mockito;
import org.eclipse.jetty.websocket.api.RemoteEndpoint;
import org.eclipse.jetty.websocket.api.Session;
import kotlin.Lazy;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import com.jclaw.util.HttpResponseReader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GatewayServiceTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private GatewayService gateway;

    @AfterEach
    void tearDown() {
        if (gateway != null && gateway.isRunning()) {
            gateway.stop();
        }
    }

    @Test
    void gatewayCreation(@TempDir Path tempDir) {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);

        assertNotNull(gateway);
        bus.close();
    }

    @Test
    void gatewayStartStop(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);

        gateway.start();
        assertTrue(gateway.isRunning());

        // Give it a moment to fully start
        Thread.sleep(500);

        gateway.stop();
        assertFalse(gateway.isRunning());
        bus.close();
    }

    @Test
    void gatewayStartCalledTwiceIsIdempotent(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);

        gateway.start();
        assertTrue(gateway.isRunning());

        gateway.start();
        assertTrue(gateway.isRunning());

        gateway.stop();
        assertFalse(gateway.isRunning());
        bus.close();
    }

    @Test
    void gatewayStopWithoutStartIsSafe() {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.stop();
        assertFalse(gateway.isRunning());
        bus.close();
    }

    @Test
    void healthEndpoint(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);

        gateway.start();
        Thread.sleep(500); // Wait for server to start

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/health"))
            .GET()
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(200, response.statusCode());
        Map<String, Object> health = parseHealthBody(response.body());
        assertEquals("ok", health.get("status"));
        bus.close();
    }

    @Test
    void healthEndpointDoesNotExposeOperationalDetails(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/health"))
            .GET()
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());

        Map<String, Object> health = parseHealthBody(response.body());
        assertEquals("ok", health.get("status"));
        assertFalse(health.containsKey("queueDepth"));
        assertFalse(health.containsKey("providerConnectivity"));
        assertFalse(health.containsKey("activeWebSocketSessions"));
        assertFalse(health.containsKey("service"));
        assertFalse(health.containsKey("version"));
        bus.close();
    }

    @Test
    void adminStatusAlwaysRequiresAuth(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/admin/status"))
            .timeout(Duration.ofSeconds(2))
            .GET()
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(401, response.statusCode());
        assertTrue(response.body().contains("unauthorized"));
        bus.close();
    }

    @Test
    void adminStatusEndpointRequiresAuth(@TempDir Path tempDir) throws Exception {
        Config baseConfig = withTestPort(ConfigLoader.createDefault());
        Config.GatewayConfig gatewayConfig = new Config.GatewayConfig(
            baseConfig.gateway().host(),
            baseConfig.gateway().port(),
            new Config.GatewayAuth("admin-token", "X-API-Key", true),
            baseConfig.gateway().rateLimit()
        );
        Config config = baseConfig.withGateway(gatewayConfig);
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/admin/status"))
            .timeout(Duration.ofSeconds(2))
            .GET()
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(401, response.statusCode());
        assertTrue(response.body().contains("unauthorized"));
        bus.close();
    }

    @Test
    void adminStatusEndpointReturnsDetailedHealthWithAuth(@TempDir Path tempDir) throws Exception {
        Config baseConfig = withTestPort(ConfigLoader.createDefault());
        Config.GatewayConfig gatewayConfig = new Config.GatewayConfig(
            baseConfig.gateway().host(),
            baseConfig.gateway().port(),
            new Config.GatewayAuth("admin-token", "X-API-Key", true),
            baseConfig.gateway().rateLimit()
        );
        Config config = baseConfig.withGateway(gatewayConfig);
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/admin/status"))
            .timeout(Duration.ofSeconds(2))
            .header("X-API-Key", "admin-token")
            .GET()
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        Map<String, Object> health = parseHealthBody(response.body());
        assertEquals("ok", health.get("status"));
        assertTrue(health.containsKey("queueDepth"));
        assertTrue(health.containsKey("providerConnectivity"));
        Map<String, Object> queueDepth = castToMap(health.get("queueDepth"));
        assertTrue(queueDepth.containsKey("inbound"));
        assertTrue(queueDepth.containsKey("outbound"));
        assertEquals(0, ((Number) queueDepth.get("inbound")).intValue());
        assertEquals(0, ((Number) queueDepth.get("outbound")).intValue());
        bus.close();
    }

    @Test
    void adminStatusEndpointAcceptsBearerAuthorization(@TempDir Path tempDir) throws Exception {
        Config baseConfig = withTestPort(ConfigLoader.createDefault());
        Config.GatewayConfig gatewayConfig = new Config.GatewayConfig(
            baseConfig.gateway().host(),
            baseConfig.gateway().port(),
            new Config.GatewayAuth("admin-token", "Authorization", true),
            baseConfig.gateway().rateLimit()
        );
        Config config = baseConfig.withGateway(gatewayConfig);
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/admin/status"))
            .timeout(Duration.ofSeconds(2))
            .header("Authorization", "Bearer admin-token")
            .GET()
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("queueDepth"));
        bus.close();
    }

    @Test
    void healthEndpointIncludesSecurityHeaders(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/health"))
            .GET()
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(200, response.statusCode());
        assertEquals("DENY", response.headers().firstValue("X-Frame-Options").orElse(null));
        assertEquals("nosniff", response.headers().firstValue("X-Content-Type-Options").orElse(null));
        assertEquals("no-referrer", response.headers().firstValue("Referrer-Policy").orElse(null));
        assertEquals("camera=(), microphone=(), geolocation=()", response.headers().firstValue("Permissions-Policy").orElse(null));
        String csp = response.headers().firstValue("Content-Security-Policy").orElse("");
        assertTrue(csp.contains("default-src 'none'"));
        assertTrue(csp.contains("frame-ancestors 'none'"));
        Map<String, Object> health = parseHealthBody(response.body());
        assertEquals("ok", health.get("status"));

        bus.close();
    }

    @Test
    void agentStatusAndVersionEndpoints(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest statusRequest = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/status"))
            .timeout(Duration.ofSeconds(2))
            .GET()
            .build();
        HttpResponse<String> statusResponse = client.send(statusRequest, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, statusResponse.statusCode());
        assertTrue(statusResponse.body().contains("running"));

        HttpRequest versionRequest = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/version"))
            .timeout(Duration.ofSeconds(2))
            .GET()
            .build();
        HttpResponse<String> versionResponse = client.send(versionRequest, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, versionResponse.statusCode());
        assertTrue(versionResponse.body().contains(Main.VERSION));

        bus.close();
    }

    @Test
    void agentMessageEndpointPublishesInbound(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        String body = """
            {
              \"message\": \"check alerts\",
              \"session\": \"http:test-session\"
            }
            """;

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/message"))
            .timeout(Duration.ofSeconds(2))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(202, response.statusCode());

        var inbound = bus.consumeInbound(500, TimeUnit.MILLISECONDS);
        assertNotNull(inbound);
        assertEquals("http", inbound.channel());
        assertEquals("http:test-session", inbound.senderId());
        assertEquals("http:test-session", inbound.chatId());
        assertEquals("check alerts", inbound.content());
        assertEquals("http:test-session", inbound.sessionKey());

        bus.close();
    }

    @Test
    void agentMessageEndpointReturnsBadRequestWhenMessageMissing(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/message"))
            .timeout(Duration.ofSeconds(2))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"session\":\"http:test\"}"))
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(400, response.statusCode());
        assertTrue(response.body().contains("message is required"));
        bus.close();
    }

    @Test
    void agentMessageEndpointRejectsMissingAuthToken(@TempDir Path tempDir) throws Exception {
        Config baseConfig = withTestPort(ConfigLoader.createDefault());
        Config.GatewayConfig gatewayConfig = new Config.GatewayConfig(
            baseConfig.gateway().host(),
            baseConfig.gateway().port(),
            new Config.GatewayAuth("test-token", "X-API-Key", true),
            baseConfig.gateway().rateLimit()
        );
        Config config = baseConfig.withGateway(gatewayConfig);
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        String body = """
            {
              \"message\": \"hello\",
              \"session\": \"http:auth-required\"
            }
            """;

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/message"))
            .timeout(Duration.ofSeconds(2))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(401, response.statusCode());
        assertTrue(response.body().contains("unauthorized"));
        bus.close();
    }

    @Test
    void agentMessageEndpointRejectsOversizedPayload(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        String tooLargeMessage = "x".repeat((int) HttpResponseReader.DEFAULT_MAX_BYTES + 10);
        String body = "{\"message\":\"" + tooLargeMessage + "\"}";

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/message"))
            .timeout(Duration.ofSeconds(2))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(413, response.statusCode());
        assertTrue(response.body().contains("payload too large"));
        bus.close();
    }

    @Test
    void webSocketPayloadSizeGuardMatchesConfiguredLimit() throws Exception {
        MessageBus bus = new MessageBus();
        gateway = new GatewayService(withTestPort(ConfigLoader.createDefault()), bus);

        var method = GatewayService.class.getDeclaredMethod("isWsPayloadTooLarge", String.class);
        method.setAccessible(true);

        assertFalse((Boolean) method.invoke(gateway, "short message"));
        assertFalse((Boolean) method.invoke(gateway, "x".repeat((int) HttpResponseReader.DEFAULT_MAX_BYTES)));
        assertTrue((Boolean) method.invoke(gateway, "x".repeat((int) HttpResponseReader.DEFAULT_MAX_BYTES + 1)));

        bus.close();
    }

    @Test
    void agentMessageEndpointRateLimitsAfterMaxRequests() throws Exception {
        Config baseConfig = withTestPort(ConfigLoader.createDefault());
        Config.GatewayConfig gatewayConfig = new Config.GatewayConfig(
            baseConfig.gateway().host(),
            baseConfig.gateway().port(),
            baseConfig.gateway().auth(),
            new Config.GatewayRateLimit(true, 1, 60)
        );
        Config config = baseConfig.withGateway(gatewayConfig);
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest first = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/message"))
            .timeout(Duration.ofSeconds(2))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"first\"}"))
            .build();
        HttpResponse<String> firstResponse = client.send(first, HttpResponse.BodyHandlers.ofString());
        assertEquals(202, firstResponse.statusCode());

        HttpResponse<String> secondResponse = client.send(first, HttpResponse.BodyHandlers.ofString());
        assertEquals(429, secondResponse.statusCode());
        assertTrue(secondResponse.body().contains("rate limit exceeded"));

        bus.close();
    }

    @Test
    void normalizeHeaderHelpersForSecurityBehavior() throws Exception {
        MessageBus bus = new MessageBus();
        gateway = new GatewayService(Config.createDefault(), bus);
        try {
            var normalizeHeaderName = GatewayService.class.getDeclaredMethod("normalizeHeaderName", String.class);
            normalizeHeaderName.setAccessible(true);
            var normalizeHeaderValue = GatewayService.class.getDeclaredMethod(
                "normalizeHeaderValue",
                String.class,
                String.class
            );
            normalizeHeaderValue.setAccessible(true);

            assertEquals("X-API-Key", normalizeHeaderName.invoke(gateway, "X-API-Key"));
            assertEquals("Authorization", normalizeHeaderName.invoke(gateway, "Authorization"));
            assertNull(normalizeHeaderName.invoke(gateway, "X-\rAPI-Key"));
            assertNull(normalizeHeaderName.invoke(gateway, "X API-Key"));

            assertEquals(
                "abc",
                normalizeHeaderValue.invoke(gateway, "Authorization", "Bearer abc")
            );
            assertEquals(
                "basic-token",
                normalizeHeaderValue.invoke(gateway, "Authorization", "basic-token")
            );
            assertEquals("abc", normalizeHeaderValue.invoke(gateway, "X-API-Key", "abc"));
            assertNull(normalizeHeaderValue.invoke(gateway, "X-API-Key", "abc\nDEF"));
            assertNull(normalizeHeaderValue.invoke(gateway, "X-API-Key", "  "));
        } finally {
            bus.close();
        }
    }

    @Test
    void shouldRequireAuthRespectsPublicAndExplicitConfig() throws Exception {
        var shouldRequireAuth = GatewayService.class.getDeclaredMethod("shouldRequireAuth", Config.GatewayConfig.class);
        shouldRequireAuth.setAccessible(true);

        Config.GatewayConfig loopbackOnly = new Config.GatewayConfig(
            "127.0.0.1",
            8080,
            new Config.GatewayAuth("token", "X-API-Key"),
            new Config.GatewayRateLimit(false, 100, 1)
        );
        assertFalse((Boolean) shouldRequireAuth.invoke(null, loopbackOnly));

        Config.GatewayConfig explicitDisabled = new Config.GatewayConfig(
            "0.0.0.0",
            8080,
            new Config.GatewayAuth("token", "X-API-Key", false),
            new Config.GatewayRateLimit(false, 100, 1)
        );
        assertFalse((Boolean) shouldRequireAuth.invoke(null, explicitDisabled));
    }

    @Test
    void agentMessageEndpointAcceptsXApiKeyHeader(@TempDir Path tempDir) throws Exception {
        Config baseConfig = withTestPort(ConfigLoader.createDefault());
        Config.GatewayConfig gatewayConfig = new Config.GatewayConfig(
            baseConfig.gateway().host(),
            baseConfig.gateway().port(),
            new Config.GatewayAuth("test-token", "X-API-Key"),
            baseConfig.gateway().rateLimit()
        );
        Config config = baseConfig.withGateway(gatewayConfig);
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        String body = """
            {
              \"message\": \"hello\",
              \"session\": \"http:auth-accepted\"
            }
            """;

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/message"))
            .timeout(Duration.ofSeconds(2))
            .header("Content-Type", "application/json")
            .header("X-API-Key", "test-token")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(202, response.statusCode());
        bus.close();
    }

    @Test
    void agentMessageEndpointAcceptsBearerAuthorizationHeader(@TempDir Path tempDir) throws Exception {
        Config baseConfig = withTestPort(ConfigLoader.createDefault());
        Config.GatewayConfig gatewayConfig = new Config.GatewayConfig(
            baseConfig.gateway().host(),
            baseConfig.gateway().port(),
            new Config.GatewayAuth("bearer-token", "Authorization"),
            baseConfig.gateway().rateLimit()
        );
        Config config = baseConfig.withGateway(gatewayConfig);
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        String body = """
            {
              \"message\": \"hello\",
              \"session\": \"http:auth-bearer\"
            }
            """;

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/message"))
            .timeout(Duration.ofSeconds(2))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer bearer-token")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(202, response.statusCode());
        bus.close();
    }

    @Test
    void gatewayAuthOptionalOnLoopbackWhenTokenConfigured() throws Exception {
        Config baseConfig = withTestPort(ConfigLoader.createDefault());
        Config.GatewayConfig gatewayConfig = new Config.GatewayConfig(
            "127.0.0.1",
            baseConfig.gateway().port(),
            new Config.GatewayAuth("loopback-token", "X-API-Key"),
            baseConfig.gateway().rateLimit()
        );
        Config config = baseConfig.withGateway(gatewayConfig);
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/status"))
            .timeout(Duration.ofSeconds(2))
            .GET()
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("running"));
        bus.close();
    }

    @Test
    void gatewayCreationRequiresAuthForPublicHostsByDefault() {
        Config baseConfig = withTestPort(ConfigLoader.createDefault());
        Config.GatewayConfig gatewayConfig = new Config.GatewayConfig(
            "0.0.0.0",
            baseConfig.gateway().port(),
            new Config.GatewayAuth(null, "X-API-Key"),
            baseConfig.gateway().rateLimit()
        );
        Config config = baseConfig.withGateway(gatewayConfig);

        assertThrows(
            IllegalStateException.class,
            () -> new GatewayService(config, new MessageBus())
        );
    }

    @Test
    void webSocketClientIdUsesRemoteAddressEvenWhenForwardedHeadersExist() throws Exception {
        MessageBus bus = new MessageBus();
        gateway = new GatewayService(Config.createDefault(), bus);
        try {
            Session session = Mockito.mock(Session.class);
            when(session.getRemoteAddress()).thenReturn(new InetSocketAddress("198.51.100.33", 4444));
            WsContext ctx = createWsContextWithHeaders(
                Map.of(
                    "X-Forwarded-For",
                    "203.0.113.10, 198.51.100.20",
                    "X-Real-IP",
                    "198.51.100.20"
                ),
                "ws-session-forwarded",
                session
            );

            assertEquals("ws:198.51.100.33", invokePrivateStringMethod(gateway, "webSocketClientId", WsContext.class, ctx));
        } finally {
            bus.close();
        }
    }

    @Test
    void webSocketClientIdUsesRemoteAddressOverXRealIp() throws Exception {
        MessageBus bus = new MessageBus();
        gateway = new GatewayService(Config.createDefault(), bus);
        try {
            Session session = Mockito.mock(Session.class);
            when(session.getRemoteAddress()).thenReturn(new InetSocketAddress("198.51.100.33", 4444));
            WsContext ctx = createWsContextWithHeaders(
                Map.of("X-Real-IP", "198.51.100.22"),
                "ws-session-real-ip",
                session
            );

            assertEquals("ws:198.51.100.33", invokePrivateStringMethod(gateway, "webSocketClientId", WsContext.class, ctx));
        } finally {
            bus.close();
        }
    }

    @Test
    void webSocketClientIdFallsBackToRemoteAddressIfHeadersMissing() throws Exception {
        MessageBus bus = new MessageBus();
        gateway = new GatewayService(Config.createDefault(), bus);
        try {
            Session session = Mockito.mock(Session.class);
            InetSocketAddress remoteAddress = new InetSocketAddress("198.51.100.33", 4444);
            when(session.getRemoteAddress()).thenReturn(remoteAddress);
            WsContext ctx = createWsContextWithHeaders(Map.of(), "ws-session-remote", session);

            assertEquals("ws:198.51.100.33", invokePrivateStringMethod(gateway, "webSocketClientId", WsContext.class, ctx));
        } finally {
            bus.close();
        }
    }

    @Test
    void webSocketClientIdFallsBackToSessionIdIfRemoteAddressFails() throws Exception {
        MessageBus bus = new MessageBus();
        gateway = new GatewayService(Config.createDefault(), bus);
        try {
            Session session = Mockito.mock(Session.class);
            when(session.getRemoteAddress()).thenThrow(new RuntimeException("remote lookup failed"));
            WsContext ctx = createWsContextWithHeaders(
                Map.<String, String>of(),
                "ws-session-remote-error",
                session
            );

            assertEquals("ws:ws-session-remote-error", invokePrivateStringMethod(gateway, "webSocketClientId", WsContext.class, ctx));
        } finally {
            bus.close();
        }
    }

    @Test
    void webSocketClientIdFallsBackToSessionIdIfAllElseMissing() throws Exception {
        MessageBus bus = new MessageBus();
        gateway = new GatewayService(Config.createDefault(), bus);
        try {
            Session session = Mockito.mock(Session.class);
            when(session.getRemoteAddress()).thenReturn(null);
            WsContext ctx = createWsContextWithHeaders(
                Map.<String, String>of(),
                "ws-session-fallback",
                session
            );

            assertEquals("ws:ws-session-fallback", invokePrivateStringMethod(gateway, "webSocketClientId", WsContext.class, ctx));
        } finally {
            bus.close();
        }
    }

    @Test
    void httpClientIdFallsBackToUnknownWhenIpIsMissing() throws Exception {
        MessageBus bus = new MessageBus();
        gateway = new GatewayService(Config.createDefault(), bus);
        try {
            assertEquals("http:unknown", invokePrivateStringMethod(gateway, "httpClientId", Context.class, null));

            Context httpContext = Mockito.mock(Context.class);
            when(httpContext.ip()).thenReturn(null);
            assertEquals("http:unknown", invokePrivateStringMethod(gateway, "httpClientId", Context.class, httpContext));
            when(httpContext.ip()).thenReturn("203.0.113.9");
            assertEquals("http:203.0.113.9", invokePrivateStringMethod(gateway, "httpClientId", Context.class, httpContext));
        } finally {
            bus.close();
        }
    }

    @Test
    void httpClientIdUsesForwardedForWhenTrustProxyEnabled() throws Exception {
        Config base = Config.createDefault();
        Config.GatewayConfig gw = new Config.GatewayConfig(
            base.gateway().host(),
            base.gateway().port(),
            base.gateway().auth(),
            base.gateway().rateLimit(),
            base.gateway().tls(),
            base.gateway().maxWebSocketConnections(),
            base.gateway().allowInsecureHttp(),
            true,
            1
        );
        MessageBus bus = new MessageBus();
        gateway = new GatewayService(base.withGateway(gw), bus);
        try {
            Context httpContext = Mockito.mock(Context.class);
            when(httpContext.ip()).thenReturn("203.0.113.9");
            when(httpContext.header("X-Forwarded-For")).thenReturn("198.51.100.10, 203.0.113.9");

            assertEquals("http:198.51.100.10", invokePrivateStringMethod(gateway, "httpClientId", Context.class, httpContext));
        } finally {
            bus.close();
        }
    }

    @Test
    void publicHostWithoutTlsOrAuthFailsWhenInsecureNotAllowed() {
        Config base = Config.createDefault();
        int port = availablePort();
        Config.GatewayConfig gw = new Config.GatewayConfig(
            "0.0.0.0",
            port,
            new Config.GatewayAuth(null, "X-API-Key", true),
            new Config.GatewayRateLimit(true, 60, 60),
            new Config.GatewayTls(false, null, null, null, null, null),
            base.gateway().maxWebSocketConnections(),
            false,
            false,
            1,
            base.gateway().bus()
        );
        Config cfg = base.withGateway(gw);
        MessageBus bus = new MessageBus();
        assertThrows(IllegalStateException.class, () -> new GatewayService(cfg, bus));
        bus.close();
    }

    @Test
    void publicHostAllowsStartupWhenInsecureFlagSet() throws Exception {
        Config base = Config.createDefault();
        int port = availablePort();
        Config.GatewayConfig gw = new Config.GatewayConfig(
            "0.0.0.0",
            port,
            new Config.GatewayAuth(null, "X-API-Key", true),
            new Config.GatewayRateLimit(true, 60, 60),
            new Config.GatewayTls(false, null, null, null, null, null),
            base.gateway().maxWebSocketConnections(),
            true,
            false,
            1,
            base.gateway().bus()
        );
        Config cfg = base.withGateway(gw);
        MessageBus bus = new MessageBus();
        gateway = new GatewayService(cfg, bus);
        assertNotNull(gateway);
        bus.close();
    }

    @Test
    void agentMessageEndpointDefaultsSessionWhenMissing() throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        String body = """
            {
              \"message\": \"hello\"
            }
            """;

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/message"))
            .timeout(Duration.ofSeconds(2))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(202, response.statusCode());

        InboundMessage inbound = bus.consumeInbound(500, TimeUnit.MILLISECONDS);
        assertNotNull(inbound);
        assertEquals("http", inbound.channel());
        assertEquals("http:default", inbound.senderId());
        assertEquals("http:default", inbound.chatId());
        assertEquals("http:default", inbound.sessionKey());
        bus.close();
    }

    @Test
    void agentMessageEndpointRejectsEmptyBody() throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(200);

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/message"))
            .timeout(Duration.ofSeconds(2))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(""))
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(400, response.statusCode());
        assertTrue(response.body().contains("message is required"));
        assertNull(bus.consumeInbound(200, TimeUnit.MILLISECONDS));
        bus.close();
    }

    @Test
    void agentMessageEndpointRejectsInvalidJson() throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(200);

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/message"))
            .timeout(Duration.ofSeconds(2))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{ invalid json"))
            .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(400, response.statusCode());
        assertTrue(response.body().contains("invalid json"));
        assertNull(bus.consumeInbound(200, TimeUnit.MILLISECONDS));
        bus.close();
    }

    @Test
    void handleWebSocketMessageDefaultsSessionToSessionId() throws Exception {
        MessageBus bus = new MessageBus();
        gateway = new GatewayService(withTestPort(ConfigLoader.createDefault()), bus);

        RecordedWsContext recorded = createRecordedWsContext("ws-default-session", true);
        WsContext ctx = recorded.context();
        Map<String, Object> payload = Map.of("message", "hello");
        invokePrivateHandleWebSocketMessage(gateway, ctx, payload);

        var inbound = bus.consumeInbound(500, TimeUnit.MILLISECONDS);
        assertNotNull(inbound);
        assertEquals("websocket", inbound.channel());
        assertEquals("ws-default-session", inbound.senderId());
        assertEquals("ws-default-session", inbound.chatId());
        assertEquals("ws:ws-default-session", inbound.sessionKey());
        bus.close();
    }

    @Test
    void webSocketMessageDroppedWhenInboundQueueFull(@TempDir Path tempDir) throws Exception {
        MessageBus bus = new MessageBus(1);
        Config config = withTestPort(ConfigLoader.createDefault());

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        InboundMessage filler = new InboundMessage(
            "http",
            "filler",
            "filler",
            "already-filled",
            null,
            "http:filler",
            null
        );
        assertTrue(bus.publishInbound(filler));

        RecordedWsContextWithSession recorded = createRecordedWsContextWithSession("ws-full", true);
        WsContext ctx = recorded.context();
        Map<String, Object> payload = Map.of(
            "session", "ws:test",
            "message", "hello"
        );
        invokePrivateHandleWebSocketMessage(gateway, ctx, payload);

        String response = recorded.response().get();
        assertNotNull(response);
        assertTrue(response.contains("message queue full"));
        assertEquals(1L, bus.droppedInboundCount());

        bus.close();
    }

    @Test
    void stopClosesActiveWebSocketSessions(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        RecordedWsContextWithSession open = createRecordedWsContextWithSession("open", true);
        RecordedWsContextWithSession closed = createRecordedWsContextWithSession("closed", false);

        Map<String, WsContext> connections = gatewayWsConnections(gateway);
        connections.put("open", open.context());
        connections.put("closed", closed.context());

        gateway.stop();

        verify(open.session()).close();
        verify(closed.session(), never()).close();
        assertTrue(connections.isEmpty());
        assertFalse(gateway.isRunning());
        bus.close();
    }

    @Test
    void agentMessageEndpointReturnsClientErrorForInvalidJson(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        withMutedGatewayLogs(() -> {
            try {
                gateway.start();
                Thread.sleep(300);

                HttpClient client = HttpClient.newHttpClient();
                HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/message"))
                    .timeout(Duration.ofSeconds(2))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("not-json"))
                    .build();

                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertEquals(400, response.statusCode());
                assertTrue(response.body().contains("invalid json"));
            } finally {
                if (gateway != null && gateway.isRunning()) {
                    gateway.stop();
                    gateway = null;
                }
                bus.close();
            }
        });
    }

    @Test
    void webSocketMessageWithoutMessageReturnsError(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        RecordedWsContext recorded = createRecordedWsContext("ws-missing", true);
        WsContext ctx = recorded.context();

        Map<String, Object> payload = Map.of("session", "ws:test");
        invokePrivateHandleWebSocketMessage(gateway, ctx, payload);

        assertNotNull(recorded.response().get());
        assertTrue(recorded.response().get().contains("message is required"));
        assertNull(bus.consumeInbound(500, TimeUnit.MILLISECONDS));

        bus.close();
    }

    @Test
    void webSocketConnectWithoutAuthHeaderIsRejected(@TempDir Path tempDir) throws Exception {
        Config baseConfig = withTestPort(ConfigLoader.createDefault());
        Config.GatewayConfig gatewayConfig = new Config.GatewayConfig(
            baseConfig.gateway().host(),
            baseConfig.gateway().port(),
            new Config.GatewayAuth("ws-token", "X-API-Key", true),
            baseConfig.gateway().rateLimit()
        );
        Config config = baseConfig.withGateway(gatewayConfig);
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        HttpClient client = HttpClient.newHttpClient();
        LinkedBlockingQueue<String> incoming = new LinkedBlockingQueue<>();
        WebSocket.Listener listener = new CollectingWebSocketListener(incoming);

        CompletableFuture<WebSocket> future = client.newWebSocketBuilder().buildAsync(
            URI.create("ws://localhost:" + gateway.getPort() + "/ws"),
            listener
        );
        WebSocket ws = future.get(2, TimeUnit.SECONDS);
        try {
            String response = incoming.poll(1, TimeUnit.SECONDS);
            assertTrue(
                response == null || (response.contains("\"type\":\"error\"") && response.contains("unauthorized"))
            );
            Thread.sleep(200);
            assertTrue(gatewayWsConnections(gateway).isEmpty());
        } finally {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(1, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // expected for unauthorized connections in some timing conditions.
            }
        }

        bus.close();
    }

    @Test
    void webSocketConnectWithAuthHeaderIsAccepted(@TempDir Path tempDir) throws Exception {
        Config baseConfig = withTestPort(ConfigLoader.createDefault());
        Config.GatewayConfig gatewayConfig = new Config.GatewayConfig(
            baseConfig.gateway().host(),
            baseConfig.gateway().port(),
            new Config.GatewayAuth("ws-token", "X-API-Key", true),
            baseConfig.gateway().rateLimit()
        );
        Config config = baseConfig.withGateway(gatewayConfig);
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        HttpClient client = HttpClient.newHttpClient();
        LinkedBlockingQueue<String> incoming = new LinkedBlockingQueue<>();
        WebSocket.Listener listener = new CollectingWebSocketListener(incoming);

        CompletableFuture<WebSocket> future = client.newWebSocketBuilder()
            .header("X-API-Key", "ws-token")
            .buildAsync(
                URI.create("ws://localhost:" + gateway.getPort() + "/ws"),
                listener
            );
        WebSocket ws = future.get(2, TimeUnit.SECONDS);
        try {
            String response = incoming.poll(2, TimeUnit.SECONDS);
            assertNotNull(response);
            assertTrue(response.contains("\"type\":\"welcome\""));
            assertEquals(1, gatewayWsConnections(gateway).size());
        } finally {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(1, TimeUnit.SECONDS);
        }

        bus.close();
    }

    @Test
    void webSocketPingMessageReturnsPong(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        HttpClient client = HttpClient.newHttpClient();
        LinkedBlockingQueue<String> incoming = new LinkedBlockingQueue<>();
        WebSocket.Listener listener = new CollectingWebSocketListener(incoming);

        CompletableFuture<WebSocket> future = client.newWebSocketBuilder().buildAsync(
            URI.create("ws://localhost:" + gateway.getPort() + "/ws"),
            listener
        );
        WebSocket ws = future.get(2, TimeUnit.SECONDS);
        try {
            assertNotNull(incoming.poll(2, TimeUnit.SECONDS));
            ws.sendText("{\"type\":\"ping\"}", true).get(1, TimeUnit.SECONDS);

            String response = incoming.poll(2, TimeUnit.SECONDS);
            assertNotNull(response);
            assertTrue(response.contains("\"type\":\"pong\""));
        } finally {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(1, TimeUnit.SECONDS);
        }

        bus.close();
    }

    @Test
    void webSocketMessagePublishesInboundAndCachesContext(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        RecordedWsContext recorded = createRecordedWsContext("ws-valid", true);
        WsContext ctx = recorded.context();

        Map<String, Object> payload = Map.of(
            "session", "test-session",
            "message", "ping status"
        );
        invokePrivateHandleWebSocketMessage(gateway, ctx, payload);

        var inbound = bus.consumeInbound(500, TimeUnit.MILLISECONDS);
        assertNotNull(inbound);
        assertEquals("websocket", inbound.channel());
        assertEquals("ws-valid", inbound.senderId());
        assertEquals("ws-valid", inbound.chatId());
        assertEquals("ws:test-session", inbound.sessionKey());
        assertEquals("ping status", inbound.content());

        Map<String, WsContext> connections = gatewayWsConnections(gateway);
        assertSame(ctx, connections.get("ws-valid"));

        bus.close();
    }

    @Test
    void broadcastsToOpenSessionsOnly(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        RecordedWsContext open = createRecordedWsContext("open", true);
        RecordedWsContext closed = createRecordedWsContext("closed", false);

        Map<String, WsContext> connections = gatewayWsConnections(gateway);
        connections.put("open", open.context());
        connections.put("closed", closed.context());

        gateway.broadcast("hello");

        assertNotNull(open.response().get());
        assertNull(closed.response().get());
    }

    @Test
    void sendToSessionRespectsConnectionState(@TempDir Path tempDir) throws Exception {
        Config config = withTestPort(ConfigLoader.createDefault());
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        RecordedWsContext open = createRecordedWsContext("open", true);
        RecordedWsContext closed = createRecordedWsContext("closed", false);

        Map<String, WsContext> connections = gatewayWsConnections(gateway);
        connections.put("open", open.context());
        connections.put("closed", closed.context());

        gateway.sendToSession("open", "reply-one");
        assertNotNull(open.response().get());
        gateway.sendToSession("missing", "reply-two");
        gateway.sendToSession("closed", "reply-three");
        assertNull(closed.response().get());
    }

    @Test
    void broadcastSkipsNullSessionSafely(@TempDir Path tempDir) throws Exception {
        MessageBus bus = new MessageBus();
        gateway = new GatewayService(withTestPort(ConfigLoader.createDefault()), bus);

        RecordedWsContext open = createRecordedWsContext("open", true);
        RecordedWsContext closed = createRecordedWsContext("closed", false);
        RecordedWsContext nonOpen = createRecordedWsContext("null-session", false);

        Map<String, WsContext> connections = gatewayWsConnections(gateway);
        connections.put("open", open.context());
        connections.put("closed", closed.context());
        connections.put("null-session", nonOpen.context());

        assertDoesNotThrow(() -> gateway.broadcast("hello"));

        assertNotNull(open.response().get());
        assertNull(closed.response().get());
        bus.close();
    }

    @Test
    void sendToSessionSkipsNullOrClosedContextSafely(@TempDir Path tempDir) throws Exception {
        MessageBus bus = new MessageBus();
        gateway = new GatewayService(withTestPort(ConfigLoader.createDefault()), bus);

        RecordedWsContext open = createRecordedWsContext("open", true);
        RecordedWsContext closed = createRecordedWsContext("closed", false);
        RecordedWsContext nonOpen = createRecordedWsContext("null-session", false);

        Map<String, WsContext> connections = gatewayWsConnections(gateway);
        connections.put("open", open.context());
        connections.put("closed", closed.context());
        connections.put("null-session", nonOpen.context());

        assertDoesNotThrow(() -> gateway.sendToSession("open", "reply"));
        assertDoesNotThrow(() -> gateway.sendToSession("null-session", "ignored"));
        assertDoesNotThrow(() -> gateway.sendToSession("missing", "ignored"));
        assertDoesNotThrow(() -> gateway.sendToSession("closed", "ignored"));

        assertNotNull(open.response().get());
        assertNull(closed.response().get());
        bus.close();
    }

    @Test
    void webSocketConnectionsHaveUpperBound() throws Exception {
        MessageBus bus = new MessageBus();
        gateway = new GatewayService(withTestPort(ConfigLoader.createDefault()), bus);

        int maxConnections = gatewayMaxWebSocketConnections(gateway);
        for (int i = 0; i < maxConnections + 1; i++) {
            RecordedWsContext open = createRecordedWsContext("session-" + i, true);
            invokePrivateRegisterConnection(gateway, "session-" + i, open.context());
        }

        Map<String, WsContext> connections = gatewayWsConnections(gateway);
        assertEquals(maxConnections, connections.size());
        assertFalse(connections.containsKey("session-0"));
        assertTrue(connections.containsKey("session-" + maxConnections));
        bus.close();
    }

    @Test
    void webSocketConnectionsHonorsConfiguredUpperBound() throws Exception {
        MessageBus bus = new MessageBus();
        Config baseConfig = ConfigLoader.createDefault();
        Config.GatewayConfig customGatewayConfig = new Config.GatewayConfig(
            baseConfig.gateway().host(),
            availablePort(),
            baseConfig.gateway().auth(),
            baseConfig.gateway().rateLimit(),
            null,
            3,
            baseConfig.gateway().allowInsecureHttp(),
            baseConfig.gateway().trustProxy(),
            baseConfig.gateway().trustedHops(),
            baseConfig.gateway().bus()
        );
        gateway = new GatewayService(baseConfig.withGateway(customGatewayConfig), bus);

        int maxConnections = gatewayMaxWebSocketConnections(gateway);
        for (int i = 0; i < maxConnections + 1; i++) {
            RecordedWsContext open = createRecordedWsContext("configured-session-" + i, true);
            invokePrivateRegisterConnection(gateway, "configured-session-" + i, open.context());
        }

        Map<String, WsContext> connections = gatewayWsConnections(gateway);
        assertEquals(maxConnections, connections.size());
        assertFalse(connections.containsKey("configured-session-0"));
        assertTrue(connections.containsKey("configured-session-" + maxConnections));
        assertEquals(3, maxConnections);
        bus.close();
    }

    @Test
    void tlsModeStartsOnlySslConnector(@TempDir Path tempDir) throws Exception {
        Path keyStorePath = tempDir.resolve("gateway-test.p12");
        String password = "changeit";
        generateKeyStoreWithKeytool(keyStorePath, password);

        Config baseConfig = withTestPort(ConfigLoader.createDefault());
        Config.GatewayTls tls = new Config.GatewayTls(true, keyStorePath.toString(), password, password, "PKCS12", "TLSv1.3");
        Config.GatewayConfig hardenedGateway = new Config.GatewayConfig(
            baseConfig.gateway().host(),
            baseConfig.gateway().port(),
            baseConfig.gateway().auth(),
            baseConfig.gateway().rateLimit(),
            tls,
            baseConfig.gateway().maxWebSocketConnections(),
            baseConfig.gateway().allowInsecureHttp(),
            baseConfig.gateway().trustProxy(),
            baseConfig.gateway().trustedHops(),
            baseConfig.gateway().bus()
        );
        Config config = baseConfig.withGateway(hardenedGateway);

        MessageBus bus = new MessageBus();
        gateway = new GatewayService(config, bus);

        gateway.start();
        Thread.sleep(300);

        Connector[] connectors = gatewayConnectors(gateway);
        assertEquals(1, connectors.length);
        assertTrue(connectors[0] instanceof ServerConnector);
        ServerConnector connector = (ServerConnector) connectors[0];
        assertEquals(config.gateway().port(), connector.getPort());
        assertTrue(connector.getConnectionFactories().stream().anyMatch(cf -> cf instanceof SslConnectionFactory));

        bus.close();
    }

    private static void invokePrivateHandleWebSocketMessage(GatewayService gateway, WsContext ctx, Map<String, Object> payload)
        throws Exception {
        var method = GatewayService.class.getDeclaredMethod("handleWebSocketMessage", WsContext.class, Map.class);
        method.setAccessible(true);
        method.invoke(gateway, ctx, payload);
    }

    private static String invokePrivateStringMethod(
        GatewayService gateway,
        String methodName,
        Class<?> argumentType,
        Object argument
    ) throws Exception {
        var method = GatewayService.class.getDeclaredMethod(methodName, argumentType);
        method.setAccessible(true);
        return (String) method.invoke(gateway, argument);
    }

    private static Config withTestPort(Config config) {
        Config baseConfig = config == null ? Config.createDefault() : config;
        Config.GatewayConfig gateway = baseConfig.gateway();
        if (gateway == null) {
            return baseConfig;
        }

        int port = availablePort();
        return baseConfig.withGateway(new Config.GatewayConfig(
            gateway.host(),
            port,
            gateway.auth(),
            gateway.rateLimit()
        ));
    }

    private static int availablePort() {
        try (ServerSocket serverSocket = new ServerSocket(0)) {
            return serverSocket.getLocalPort();
        } catch (Exception e) {
            throw new RuntimeException("Unable to allocate a free TCP port for gateway tests", e);
        }
    }

    private static final class CollectingWebSocketListener implements WebSocket.Listener {
        private final LinkedBlockingQueue<String> incoming;
        private final StringBuilder pending;

        private CollectingWebSocketListener(LinkedBlockingQueue<String> incoming) {
            this.incoming = incoming;
            this.pending = new StringBuilder();
        }

        @Override
        public CompletableFuture<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            pending.append(data);
            if (last) {
                incoming.offer(pending.toString());
                pending.setLength(0);
            }
            webSocket.request(1);
            return CompletableFuture.completedFuture(null);
        }
    }

    private static RecordedWsContext createRecordedWsContext(String sessionId, boolean open) throws Exception {
        AtomicReference<String> sent = new AtomicReference<>();
        RemoteEndpoint remote = Mockito.mock(RemoteEndpoint.class);
        Session session = Mockito.mock(Session.class);

        when(session.isOpen()).thenReturn(open);
        when(session.getRemote()).thenReturn(remote);
        doAnswer(invocation -> {
            sent.set(invocation.getArgument(0));
            return null;
        }).when(remote).sendString(Mockito.anyString());

        WsContext ctx = new WsContext(sessionId, session) {};
        return new RecordedWsContext(ctx, sent);
    }

    private static RecordedWsContextWithSession createRecordedWsContextWithSession(String sessionId, boolean open) throws Exception {
        AtomicReference<String> sent = new AtomicReference<>();
        RemoteEndpoint remote = Mockito.mock(RemoteEndpoint.class);
        Session session = Mockito.mock(Session.class);

        when(session.isOpen()).thenReturn(open);
        when(session.getRemote()).thenReturn(remote);
        doAnswer(invocation -> {
            sent.set(invocation.getArgument(0));
            return null;
        }).when(remote).sendString(Mockito.anyString());

        WsContext ctx = new WsContext(sessionId, session) {};
        return new RecordedWsContextWithSession(ctx, sent, session);
    }

    private static WsContext createWsContextWithHeaders(Map<String, String> headers, String sessionId, Session session) {
        WsContext ctx = new WsContext(sessionId, session) {};

        Context upgradeCtx = Mockito.mock(Context.class);
        headers.forEach((name, value) -> when(upgradeCtx.header(name)).thenReturn(value));
        when(upgradeCtx.header(Mockito.anyString())).thenAnswer(invocation -> {
            String header = invocation.getArgument(0, String.class);
            return headers.get(header);
        });

        Lazy<Context> upgradeCtxLazy = new Lazy<>() {
            @Override
            public Context getValue() {
                return upgradeCtx;
            }

            @Override
            public boolean isInitialized() {
                return true;
            }
        };

        try {
            var field = WsContext.class.getDeclaredField("upgradeCtx$delegate");
            field.setAccessible(true);
            field.set(ctx, upgradeCtxLazy);
        } catch (Exception e) {
            throw new RuntimeException("Unable to configure websocket context upgrade context", e);
        }
        return ctx;
    }

    private static class RecordedWsContext {
        private final WsContext context;
        private final AtomicReference<String> response;

        private RecordedWsContext(WsContext context, AtomicReference<String> response) {
            this.context = context;
            this.response = response;
        }

        WsContext context() {
            return context;
        }

        AtomicReference<String> response() {
            return response;
        }
    }

    private static final class RecordedWsContextWithSession extends RecordedWsContext {
        private final Session session;

        private RecordedWsContextWithSession(WsContext context, AtomicReference<String> response, Session session) {
            super(context, response);
            this.session = session;
        }

        Session session() {
            return session;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, WsContext> gatewayWsConnections(GatewayService gateway) throws Exception {
        var field = GatewayService.class.getDeclaredField("wsConnections");
        field.setAccessible(true);
        return (Map<String, WsContext>) field.get(gateway);
    }

    private static Connector[] gatewayConnectors(GatewayService gateway) throws Exception {
        var appField = GatewayService.class.getDeclaredField("app");
        appField.setAccessible(true);
        Object app = appField.get(gateway);
        Object jettyServer = app.getClass().getMethod("jettyServer").invoke(app);
        Object server;
        try {
            server = jettyServer.getClass().getMethod("server").invoke(jettyServer);
        } catch (NoSuchMethodException e) {
            var serverField = jettyServer.getClass().getDeclaredField("server");
            serverField.setAccessible(true);
            server = serverField.get(jettyServer);
        }
        return ((org.eclipse.jetty.server.Server) server).getConnectors();
    }

    private static void generateKeyStoreWithKeytool(Path path, String password) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(
            "keytool",
            "-genkeypair",
            "-alias", "server",
            "-keyalg", "RSA",
            "-keystore", path.toString(),
            "-storetype", "PKCS12",
            "-storepass", password,
            "-keypass", password,
            "-dname", "CN=localhost",
            "-validity", "365",
            "-noprompt"
        );
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        String output = new String(proc.getInputStream().readAllBytes());
        int exit = proc.waitFor();
        if (exit != 0) {
            throw new RuntimeException("keytool failed with exit " + exit + ": " + output);
        }
    }

    private static void invokePrivateRegisterConnection(GatewayService gateway, String sessionId, WsContext ctx) throws Exception {
        var method = GatewayService.class.getDeclaredMethod("registerWebSocketConnection", String.class, WsContext.class);
        method.setAccessible(true);
        method.invoke(gateway, sessionId, ctx);
    }

    private static int gatewayMaxWebSocketConnections(GatewayService gateway) throws Exception {
        var field = GatewayService.class.getDeclaredField("maxWebSocketConnections");
        field.setAccessible(true);
        return (Integer) field.get(gateway);
    }

    private static void withMutedGatewayLogs(CheckedRunnable runnable) throws Exception {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        PrintStream mutedOutput = new PrintStream(sink);
        System.setOut(mutedOutput);
        System.setErr(mutedOutput);

        try {
            runnable.run();
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
            mutedOutput.close();
        }
    }

    private static Map<String, Object> parseHealthBody(String body) throws Exception {
        return JSON.readValue(body, new TypeReference<>() {});
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castToMap(Object value) {
        return (Map<String, Object>) value;
    }

    @FunctionalInterface
    private interface CheckedRunnable {
        void run() throws Exception;
    }
}

