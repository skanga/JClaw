package com.jclaw.providers.backends.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.jclaw.runtime.ExecutionContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class HttpJsonClientTest {
    private HttpServer server;
    private String baseUrl;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        baseUrl = "http://localhost:" + server.getAddress().getPort();
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void postJsonSuccessParsesBody() throws Exception {
        server.createContext("/ok", jsonResponse(200, "{\"ok\":true}"));
        HttpJsonClient client = new HttpJsonClient();

        JsonNode node = client.postJson(baseUrl + "/ok", Map.of("X-Test", "1"), Map.of("hello", "world"), ExecutionContext.none());

        assertTrue(node.get("ok").asBoolean());
    }

    @Test
    void postJsonRetriesOn429ThenSucceeds() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        server.createContext("/retry", exchange -> {
            int attempt = calls.incrementAndGet();
            if (attempt == 1) {
                exchange.getResponseHeaders().add("Retry-After", "0");
                respond(exchange, 429, "too many requests");
            } else {
                respond(exchange, 200, "{\"ok\":true}");
            }
        });

        HttpJsonClient client = new HttpJsonClient();
        JsonNode node = client.postJson(baseUrl + "/retry", null, Map.of(), ExecutionContext.withTimeout(Duration.ofSeconds(2)));

        assertEquals(2, calls.get());
        assertTrue(node.get("ok").asBoolean());
    }

    @Test
    void postJsonRespectsCancellation() {
        ExecutionContext context = ExecutionContext.cancellable();
        context.cancel("stop");
        HttpJsonClient client = new HttpJsonClient();

        assertThrows(Exception.class, () ->
            client.postJson(baseUrl + "/cancel", null, Map.of(), context)
        );
    }

    @Test
    void postJsonParsesSseStreamAndSynthesizesOutput() throws Exception {
        server.createContext("/sse", exchange -> {
            String body = String.join("\n",
                "data: {\"type\":\"response.output_text.delta\",\"delta\":\"Hello\"}",
                "data: {\"type\":\"response.output_text.delta\",\"delta\":\" world\"}",
                "data: {\"type\":\"response.completed\"}",
                "data: [DONE]"
            );
            respond(exchange, 200, body);
        });

        HttpJsonClient client = new HttpJsonClient();
        JsonNode node = client.postJson(baseUrl + "/sse", null, Map.of(), ExecutionContext.withTimeout(Duration.ofSeconds(2)));

        JsonNode output = node.path("output").get(0).path("content").get(0);
        assertEquals("output_text", output.path("type").asText());
        assertEquals("Hello world", output.path("text").asText());
        assertEquals("completed", node.path("status").asText());
    }

    @Test
    void postJsonStopsAfterMaxRetriesFor502() {
        AtomicInteger calls = new AtomicInteger();
        server.createContext("/fail", exchange -> {
            calls.incrementAndGet();
            respond(exchange, 502, "upstream busy");
        });

        HttpJsonClient client = new HttpJsonClient();
        RuntimeException error = assertThrows(RuntimeException.class, () ->
            client.postJson(baseUrl + "/fail", null, Map.of(), ExecutionContext.withTimeout(Duration.ofSeconds(3)))
        );

        assertTrue(error.getMessage().contains("HTTP 502"));
        assertEquals(3, calls.get(), "should exhaust max retry attempts");
    }

    @Test
    void postJsonDoesNotRetryNonRetryableStatus() {
        AtomicInteger calls = new AtomicInteger();
        server.createContext("/bad", exchange -> {
            calls.incrementAndGet();
            respond(exchange, 400, "bad request");
        });

        HttpJsonClient client = new HttpJsonClient();
        assertThrows(RuntimeException.class, () ->
            client.postJson(baseUrl + "/bad", null, Map.of(), ExecutionContext.withTimeout(Duration.ofSeconds(2)))
        );

        assertEquals(1, calls.get(), "non-retryable status should not be retried");
    }

    @Test
    void parseRetryAfterHeaderParsesSecondsAndDate() throws Exception {
        var parse = HttpJsonClient.class.getDeclaredMethod("parseRetryAfterHeader", String.class);
        parse.setAccessible(true);
        long ms = (long) parse.invoke(null, "3");
        assertEquals(3000L, ms);

        String date = Instant.now().plusSeconds(2).toString();
        long dateMs = (long) parse.invoke(null, date);
        assertTrue(dateMs > 0 && dateMs <= 5000, "expected positive delay parsed from HTTP-date");
    }

    @Test
    void resolveRetryDelayPrefersHeaderAndCaps() throws Exception {
        Request req = new Request.Builder().url("http://localhost/").build();
        Response res = new Response.Builder()
            .code(429)
            .message("too many")
            .protocol(Protocol.HTTP_1_1)
            .request(req)
            .body(ResponseBody.create("{}", MediaType.get("application/json")))
            .addHeader("Retry-After", "5") // 5s but should cap to 2000ms
            .build();

        var resolve = HttpJsonClient.class.getDeclaredMethod("resolveRetryDelay", Response.class, int.class);
        resolve.setAccessible(true);
        long delay = (long) resolve.invoke(null, res, 2);
        assertEquals(2000L, delay);
    }

    @Test
    void resolveRetryDelayFallsBackToExponential() throws Exception {
        var resolve = HttpJsonClient.class.getDeclaredMethod("resolveRetryDelay", Response.class, int.class);
        resolve.setAccessible(true);
        long delay = (long) resolve.invoke(null, null, 3);
        assertEquals(1000L, delay); // 250 * 2^(3-1)
    }

    @Test
    void parseJsonResponseHandlesSseCompletedOutput() throws Exception {
        String body = String.join("\n",
            "data: {\"response\":{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"hi\"}]}]}}",
            "data: [DONE]"
        );

        JsonNode node = (JsonNode) invokePrivate(new HttpJsonClient(), "parseJsonResponse", body);
        assertEquals("completed", node.path("status").asText());
        assertEquals("hi", node.path("output").get(0).path("content").get(0).path("text").asText());
    }

    @Test
    void waitForResponseUnwrapsExecutionException() throws Exception {
        HttpJsonClient client = new HttpJsonClient();
        var method = HttpJsonClient.class.getDeclaredMethod("waitForResponse", okhttp3.Call.class, Future.class, ExecutionContext.class);
        method.setAccessible(true);

        okhttp3.Call call = mock(okhttp3.Call.class);
        Future<Response> future = new Future<>() {
            @Override public boolean cancel(boolean mayInterruptIfRunning) { return false; }
            @Override public boolean isCancelled() { return false; }
            @Override public boolean isDone() { return true; }
            @Override public Response get() throws ExecutionException { throw new ExecutionException(new IllegalStateException("boom")); }
            @Override public Response get(long timeout, TimeUnit unit) throws ExecutionException, TimeoutException { throw new ExecutionException(new IllegalStateException("boom")); }
        };

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> {
            try {
                method.invoke(client, call, future, ExecutionContext.none());
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof RuntimeException re) throw re;
                throw new RuntimeException(e.getCause());
            }
        });
        assertEquals("boom", ex.getMessage());
    }

    @Test
    void sleepForRetryRespectsCancelledContext() throws Exception {
        ExecutionContext ctx = ExecutionContext.cancellable();
        ctx.cancel("stop");
        var method = HttpJsonClient.class.getDeclaredMethod("sleepForRetry", ExecutionContext.class, long.class);
        method.setAccessible(true);
        assertThrows(CancellationException.class, () -> {
            try {
                method.invoke(null, ctx, 100L);
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof CancellationException ce) throw ce;
                throw new RuntimeException(e.getCause());
            }
        });
    }

    @Test
    void appendStreamTextHandlesOutputTextEvents() throws Exception {
        String body = String.join("\n",
            "data: {\"type\":\"response.output_text\",\"text\":\"Hello\"}",
            "data: {\"type\":\"response.output_text.delta\",\"delta\":\" world\"}"
        );
        JsonNode node = (JsonNode) invokePrivate(new HttpJsonClient(), "parseJsonResponse", body);
        assertEquals("Hello world", node.path("output").get(0).path("content").get(0).path("text").asText());
    }

    @Test
    void shutdownExecutorClearsActiveInstances() {
        HttpJsonClient c1 = new HttpJsonClient();
        HttpJsonClient c2 = new HttpJsonClient();

        assertTrue(HttpJsonClient.activeInstancesForTesting().size() >= 2);

        HttpJsonClient.shutdownExecutor();

        assertEquals(0, HttpJsonClient.activeInstancesForTesting().size());

        // ensure new client can still be created after shutdown
        HttpJsonClient c3 = new HttpJsonClient();
        assertEquals(1, HttpJsonClient.activeInstancesForTesting().size());
        HttpJsonClient.shutdownExecutor();
    }

    private static HttpHandler jsonResponse(int status, String body) {
        return exchange -> respond(exchange, status, body);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes();
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static Object invokePrivate(HttpJsonClient target, String name, Object... args) throws Exception {
        Class<?>[] types = java.util.Arrays.stream(args).map(Object::getClass).toArray(Class[]::new);
        var method = HttpJsonClient.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, args);
    }
}
