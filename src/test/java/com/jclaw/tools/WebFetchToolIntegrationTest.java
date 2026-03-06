package com.jclaw.tools;

import com.jclaw.runtime.ExecutionContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WebFetchToolIntegrationTest {

    private HttpServer server;
    private String baseUrl;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/ok", exchange -> respond(exchange, 200, "Hello ok"));
        server.createContext("/error", exchange -> respond(exchange, 500, "Boom"));
        server.createContext("/slow", exchange -> {
            try {
                Thread.sleep(200);
            } catch (InterruptedException ignored) {
            }
            respond(exchange, 200, "too slow");
        });
        server.start();
        baseUrl = "http://localhost:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void fetchSuccessReturnsContentAndExtractorLabel() {
        WebFetchTool tool = new WebFetchTool(2000, true);
        ToolResult result = tool.execute(Map.of("url", baseUrl + "/ok"));
        tool.shutdown();

        assertFalse(result.isError());
        assertTrue(result.forLLM().contains("Fetched"));
        assertTrue(result.forLLM().contains("Hello ok"));
    }

    @Test
    void fetchHandlesHttpErrors() {
        WebFetchTool tool = new WebFetchTool(2000, true);
        ToolResult result = tool.execute(Map.of("url", baseUrl + "/error"));
        tool.shutdown();

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("HTTP 500"));
    }

    @Test
    void fetchRespectsExecutionContextTimeout() {
        WebFetchTool tool = new WebFetchTool(2000, true);
        ExecutionContext context = ExecutionContext.withTimeout(Duration.ofMillis(50));

        ToolResult result = tool.execute(Map.of("url", baseUrl + "/slow"), context);
        tool.shutdown();

        assertTrue(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("deadline"));
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes();
        exchange.getResponseHeaders().add("Content-Type", "text/plain");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
