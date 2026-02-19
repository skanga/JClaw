package com.jclaw.gateway;

import com.jclaw.bus.MessageBus;
import com.jclaw.bus.InboundMessage;
import com.jclaw.Main;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.javalin.websocket.WsContext;
import org.mockito.Mockito;
import org.eclipse.jetty.websocket.api.RemoteEndpoint;
import org.eclipse.jetty.websocket.api.Session;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GatewayServiceTest {

    private GatewayService gateway;

    @AfterEach
    void tearDown() {
        if (gateway != null && gateway.isRunning()) {
            gateway.stop();
        }
    }

    @Test
    void testGatewayCreation(@TempDir Path tempDir) {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);

        assertNotNull(gateway);
        bus.close();
    }

    @Test
    void testGatewayStartStop(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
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
    void testGatewayStartCalledTwiceIsIdempotent(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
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
    void testGatewayStopWithoutStartIsSafe() {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.stop();
        assertFalse(gateway.isRunning());
        bus.close();
    }

    @Test
    void testHealthEndpoint(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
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
        assertTrue(response.body().contains("ok"));
        bus.close();
    }

    @Test
    void testAgentStatusAndVersionEndpoints(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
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
    void testAgentMessageEndpointPublishesInbound(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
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
    void testAgentMessageEndpointReturnsBadRequestWhenMessageMissing(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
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
    void testAgentMessageEndpointRejectsMissingAuthToken(@TempDir Path tempDir) throws Exception {
        Config baseConfig = ConfigLoader.createDefault();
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
    void testAgentMessageEndpointAcceptsXApiKeyHeader(@TempDir Path tempDir) throws Exception {
        Config baseConfig = ConfigLoader.createDefault();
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
    void testAgentMessageEndpointAcceptsBearerAuthorizationHeader(@TempDir Path tempDir) throws Exception {
        Config baseConfig = ConfigLoader.createDefault();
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
    void testWebSocketMessageDroppedWhenInboundQueueFull(@TempDir Path tempDir) throws Exception {
        MessageBus bus = new MessageBus(1);
        Config config = ConfigLoader.createDefault();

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
    void testStopClosesActiveWebSocketSessions(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        RecordedWsContextWithSession open = createRecordedWsContextWithSession("open", true);
        RecordedWsContextWithSession closed = createRecordedWsContextWithSession("closed", false);

        ConcurrentHashMap<String, WsContext> connections = gatewayWsConnections(gateway);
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
    void testAgentMessageEndpointReturnsServerErrorForInvalidJson(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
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
                assertEquals(500, response.statusCode());
                assertTrue(response.body().contains("error"));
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
    void testWebSocketMessageWithoutMessageReturnsError(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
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
    void testWebSocketMessageWithoutAuthHeaderReturnsUnauthorized(@TempDir Path tempDir) throws Exception {
        Config baseConfig = ConfigLoader.createDefault();
        Config.GatewayConfig gatewayConfig = new Config.GatewayConfig(
            baseConfig.gateway().host(),
            baseConfig.gateway().port(),
            new Config.GatewayAuth("ws-token", "X-API-Key"),
            baseConfig.gateway().rateLimit()
        );
        Config config = baseConfig.withGateway(gatewayConfig);
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        HttpClient client = HttpClient.newHttpClient();
        LinkedBlockingQueue<String> incoming = new LinkedBlockingQueue<>();
        WebSocket.Listener listener = new WebSocket.Listener() {
            private String pending = "";

            @Override
            public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                pending += data;
                if (last) {
                    incoming.offer(pending);
                    pending = "";
                }
                return WebSocket.Listener.super.onText(webSocket, data, last);
            }
        };

        CompletableFuture<WebSocket> future = client.newWebSocketBuilder().buildAsync(
            URI.create("ws://localhost:" + gateway.getPort() + "/ws"),
            listener
        );
        WebSocket ws = future.get(2, TimeUnit.SECONDS);
        try {
            assertNotNull(incoming.poll(2, TimeUnit.SECONDS));

            ws.sendText("{\"type\":\"message\",\"session\":\"ws:unauth\",\"message\":\"hi\"}", true)
                .get(1, TimeUnit.SECONDS);

            String response = incoming.poll(2, TimeUnit.SECONDS);
            assertNotNull(response);
            assertTrue(response.contains("\"type\":\"error\""));
            assertTrue(response.contains("unauthorized"));
            assertNull(bus.consumeInbound(500, TimeUnit.MILLISECONDS));
        } finally {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(1, TimeUnit.SECONDS);
        }

        bus.close();
    }

    @Test
    void testWebSocketPingMessageReturnsPong(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        HttpClient client = HttpClient.newHttpClient();
        LinkedBlockingQueue<String> incoming = new LinkedBlockingQueue<>();

        WebSocket.Listener listener = new WebSocket.Listener() {
            private String pending = "";

            @Override
            public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                pending += data;
                if (last) {
                    incoming.offer(pending);
                    pending = "";
                }
                return WebSocket.Listener.super.onText(webSocket, data, last);
            }
        };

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
    void testWebSocketMessagePublishesInboundAndCachesContext(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        RecordedWsContext recorded = createRecordedWsContext("ws-valid", true);
        WsContext ctx = recorded.context();

        Map<String, Object> payload = Map.of(
            "session", "ws:test-session",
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

        ConcurrentHashMap<String, WsContext> connections = gatewayWsConnections(gateway);
        assertSame(ctx, connections.get("ws-valid"));

        bus.close();
    }

    @Test
    void testBroadcastsToOpenSessionsOnly(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        RecordedWsContext open = createRecordedWsContext("open", true);
        RecordedWsContext closed = createRecordedWsContext("closed", false);

        ConcurrentHashMap<String, WsContext> connections = gatewayWsConnections(gateway);
        connections.put("open", open.context());
        connections.put("closed", closed.context());

        gateway.broadcast("hello");

        assertNotNull(open.response().get());
        assertNull(closed.response().get());
    }

    @Test
    void testSendToSessionRespectsConnectionState(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        MessageBus bus = new MessageBus();

        gateway = new GatewayService(config, bus);
        gateway.start();
        Thread.sleep(300);

        RecordedWsContext open = createRecordedWsContext("open", true);
        RecordedWsContext closed = createRecordedWsContext("closed", false);

        ConcurrentHashMap<String, WsContext> connections = gatewayWsConnections(gateway);
        connections.put("open", open.context());
        connections.put("closed", closed.context());

        gateway.sendToSession("open", "reply-one");
        assertNotNull(open.response().get());
        gateway.sendToSession("missing", "reply-two");
        gateway.sendToSession("closed", "reply-three");
        assertNull(closed.response().get());
    }

    private static void invokePrivateHandleWebSocketMessage(GatewayService gateway, WsContext ctx, Map<String, Object> payload)
        throws Exception {
        var method = GatewayService.class.getDeclaredMethod("handleWebSocketMessage", WsContext.class, Map.class);
        method.setAccessible(true);
        method.invoke(gateway, ctx, payload);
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
    private static ConcurrentHashMap<String, WsContext> gatewayWsConnections(GatewayService gateway) throws Exception {
        var field = GatewayService.class.getDeclaredField("wsConnections");
        field.setAccessible(true);
        return (ConcurrentHashMap<String, WsContext>) field.get(gateway);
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

    @FunctionalInterface
    private interface CheckedRunnable {
        void run() throws Exception;
    }
}
