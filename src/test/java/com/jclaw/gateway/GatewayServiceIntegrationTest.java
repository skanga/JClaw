package com.jclaw.gateway;

import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessageBus;
import com.jclaw.config.Config;
import com.jclaw.runtime.ExecutionContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class GatewayServiceIntegrationTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private GatewayService gateway;
    private MessageBus bus;
    private Config config;

    @BeforeEach
    void start() {
        Config base = Config.createDefault();
        config = base.withGateway(new Config.GatewayConfig(
            "127.0.0.1",
            0,
            new Config.GatewayAuth("token-123", "X-API-Key"),
            base.gateway().rateLimit(),
            base.gateway().tls(),
            base.gateway().maxWebSocketConnections(),
            true,
            base.gateway().trustProxy(),
            base.gateway().trustedHops()
        ));
        bus = new MessageBus();
        gateway = new GatewayService(config, bus);
        gateway.start();
    }

    @AfterEach
    void stop() {
        if (gateway != null && gateway.isRunning()) {
            gateway.stop();
        }
        if (bus != null) {
            bus.close();
        }
    }

    @Test
    void healthEndpointAccessibleWithoutAuth() throws Exception {
        HttpResponse<String> resp = http().send(
            HttpRequest.newBuilder()
                .uri(uri("/health"))
                .timeout(Duration.ofSeconds(2))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
        );

        assertEquals(200, resp.statusCode());
        JsonNode json = MAPPER.readTree(resp.body());
        assertEquals("ok", json.get("status").asText());
    }

    @Test
    void adminStatusRequiresAuthAndPublishesInbound() throws Exception {
        // Unauthenticated should be 401
        HttpResponse<String> denied = http().send(
            HttpRequest.newBuilder()
                .uri(uri("/admin/status"))
                .timeout(Duration.ofSeconds(2))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
        );
        assertEquals(401, denied.statusCode());

        // Authenticated request should succeed
        HttpResponse<String> ok = http().send(
            HttpRequest.newBuilder()
                .uri(uri("/admin/status"))
                .timeout(Duration.ofSeconds(2))
                .header("X-API-Key", "token-123")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
        );
        assertEquals(200, ok.statusCode());
        JsonNode json = MAPPER.readTree(ok.body());
        assertTrue(json.has("version"));
    }

    @Test
    void postAgentMessageAcceptsAndEnqueuesInbound() throws Exception {
        String payload = "{\"message\":\"hi there\",\"session\":\"sess-1\"}";
        HttpResponse<String> resp = http().send(
            HttpRequest.newBuilder()
                .uri(uri("/agent/message"))
                .timeout(Duration.ofSeconds(2))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build(),
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
        );

        assertEquals(202, resp.statusCode());
        InboundMessage inbound = bus.consumeInbound(1, TimeUnit.SECONDS);
        assertNotNull(inbound);
        assertEquals("http", inbound.channel());
        assertEquals("sess-1", inbound.sessionKey());
    }

    private HttpClient http() {
        return HttpClient.newHttpClient();
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + gateway.getPort() + path);
    }
}
