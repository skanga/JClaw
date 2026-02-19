package com.jclaw.providers.backends.http;

import com.jclaw.runtime.ExecutionContext;
import com.sun.net.httpserver.HttpServer;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Field;
import java.net.Proxy;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class HttpJsonClientTest {
    @Test
    void registersHttpExecutorShutdownHook() throws Exception {
        Thread shutdownHook = HttpJsonClient.shutdownHookForTesting();
        assertEquals("jclaw-http-json-client-executor-shutdown", shutdownHook.getName());
        HttpJsonClient client = new HttpJsonClient();
        assertTrue(HttpJsonClient.activeInstancesForTesting().contains(client));
        assertTrue(Runtime.getRuntime().removeShutdownHook(shutdownHook), "shutdown hook should be registered");
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        HttpJsonClient.shutdownExecutor();
        assertFalse(HttpJsonClient.activeInstancesForTesting().contains(client));
    }


    @Test
    void constructsOkHttpClientWithConfiguredProxy() throws Exception {
        HttpJsonClient client = new HttpJsonClient("http://127.0.0.1:8088");

        Proxy proxy = extractProxy(client);
        assertNotNull(proxy);
        assertEquals(Proxy.Type.HTTP, proxy.type());
        InetSocketAddress address = assertInstanceOf(InetSocketAddress.class, proxy.address());
        assertEquals("127.0.0.1", address.getHostString());
        assertEquals(8088, address.getPort());
    }

    @Test
    void ignoresInvalidProxyConfigAndUsesDirectConnection() throws Exception {
        HttpJsonClient client = new HttpJsonClient("://not-valid");
        assertNull(extractProxy(client));
    }

    @Test
    void postJsonParsesJsonBodyAndSendsHeaders() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        AtomicReference<String> authHeader = new AtomicReference<>();
        AtomicReference<String> requestMethod = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();

        server.createContext("/chat/completions", exchange -> {
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestMethod.set(exchange.getRequestMethod());
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = """
                {"ok":true,"id":"42"}
                """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(response);
            }
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            HttpJsonClient client = new HttpJsonClient(new OkHttpClient.Builder().build());

            var response = client.postJson(
                "http://localhost:" + port + "/chat/completions",
                Map.of("Authorization", "Bearer token"),
                Map.of("hello", "world"),
                ExecutionContext.none()
            );

            assertEquals(true, response.get("ok").asBoolean());
            assertEquals("42", response.get("id").asText());
            assertEquals("Bearer token", authHeader.get());
            assertEquals("POST", requestMethod.get());
            assertEquals("{\"hello\":\"world\"}", body.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void postJsonThrowsOnHttpError() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/error", exchange -> {
            byte[] response = "bad".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503, response.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(response);
            }
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            HttpJsonClient client = new HttpJsonClient(new OkHttpClient.Builder().build());

            RuntimeException error = assertThrows(RuntimeException.class, () ->
                client.postJson(
                    "http://localhost:" + port + "/error",
                    null,
                    Map.of("ping", 1),
                    ExecutionContext.none()
                )
            );
            assertTrue(error.getMessage().contains("HTTP 503"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void postJsonAcceptsNullContextAndNullPayload() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        AtomicReference<String> requestBody = new AtomicReference<>();
        AtomicReference<String> contentType = new AtomicReference<>();

        server.createContext("/empty", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            byte[] response = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(response);
            }
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            HttpJsonClient client = new HttpJsonClient(new okhttp3.OkHttpClient.Builder().build());

            var response = client.postJson(
                "http://localhost:" + port + "/empty",
                Map.of(),
                null,
                null
            );

            assertEquals(true, response.get("ok").asBoolean());
            assertEquals("{}", requestBody.get());
            assertEquals("application/json; charset=utf-8", contentType.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void postJsonFiltersInvalidHeaders() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        AtomicReference<String> authHeader = new AtomicReference<>();
        AtomicReference<String> blankHeader = new AtomicReference<>();

        server.createContext("/headers", exchange -> {
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            blankHeader.set(exchange.getRequestHeaders().getFirst(" "));
            byte[] response = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(response);
            }
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            HttpJsonClient client = new HttpJsonClient(new okhttp3.OkHttpClient.Builder().build());

            Map<String, String> headers = new HashMap<>();
            headers.put("Authorization", "Bearer token");
            headers.put("", "ignored");
            headers.put(" ", "ignored");
            headers.put(null, "ignored");

            client.postJson(
                "http://localhost:" + port + "/headers",
                headers,
                Map.of("x", "y"),
                ExecutionContext.none()
            );

            assertEquals("Bearer token", authHeader.get());
            assertNull(blankHeader.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void postJsonRespectsCanceledContext() {
        HttpJsonClient client = new HttpJsonClient(new OkHttpClient.Builder().build());
        ExecutionContext context = ExecutionContext.cancellable();
        context.cancel("unit-test");

        assertThrows(RuntimeException.class,
            () -> client.postJson("http://localhost:65500", null, Map.of("x", 1), context)
        );
    }

    private static Proxy extractProxy(HttpJsonClient client) throws Exception {
        Field clientField = HttpJsonClient.class.getDeclaredField("client");
        clientField.setAccessible(true);
        Object okHttpClient = clientField.get(client);
        return (Proxy) okHttpClient.getClass().getMethod("proxy").invoke(okHttpClient);
    }

}
