package com.jclaw.tools;

import com.sun.net.httpserver.HttpServer;
import com.jclaw.runtime.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.*;

class WebFetchToolTest {
    @Test
    void registersNetworkExecutorShutdownHook() throws Exception {
        WebFetchTool tool = new WebFetchTool(50000);
        Thread shutdownHook = WebFetchTool.shutdownHookForTesting();
        assertEquals("jclaw-webfetch-executor-shutdown", shutdownHook.getName());
        assertTrue(WebFetchTool.activeInstancesForTesting().contains(tool));
        assertTrue(Runtime.getRuntime().removeShutdownHook(shutdownHook), "shutdown hook should be registered");
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        tool.shutdown();
        assertFalse(WebFetchTool.activeInstancesForTesting().contains(tool));
    }

    @Test
    void testWebFetchToolCreation() {
        WebFetchTool tool = new WebFetchTool(50000);
        assertEquals("web_fetch", tool.name());
        assertTrue(tool.description().contains("Fetch a URL"));
    }

    @Test
    void testWebFetchRequiresUrl() {
        WebFetchTool tool = new WebFetchTool(50000);
        Map<String, Object> args = Map.of();
        ToolResult result = tool.execute(args);

        assertFalse(!result.isError());
        assertTrue(result.forLLM().contains("url is required"));
    }

    @Test
    void testWebFetchInvalidUrl() {
        WebFetchTool tool = new WebFetchTool(50000);
        Map<String, Object> args = Map.of("url", "not-a-url");
        ToolResult result = tool.execute(args);

        assertFalse(!result.isError());
    }

    @Test
    void testWebFetchRejectsNonHttp() {
        WebFetchTool tool = new WebFetchTool(50000);
        Map<String, Object> args = Map.of("url", "file:///etc/passwd");
        ToolResult result = tool.execute(args);

        assertFalse(!result.isError());
        assertTrue(result.forLLM().contains("only http/https"));
    }

    @Test
    void testWebFetchToolFetchesHtmlContent() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/html", exchange -> {
            byte[] body = """
                <html><body><h1>Title</h1><script>alert('x')</script><p>  body   text </p></body></html>
                """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();

        try {
            WebFetchTool tool = new WebFetchTool(50000);
            Map<String, Object> args = Map.of("url", "http://localhost:" + server.getAddress().getPort() + "/html");
            ToolResult result = tool.execute(args);

            assertFalse(result.isError());
            assertTrue(result.forLLM().contains("extractor: text"));
            assertTrue(result.forLLM().contains("Title"));
            assertFalse(result.forLLM().contains("script"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testWebFetchToolFetchesJsonContent() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/json", exchange -> {
            byte[] body = """
                {"hello":"world","nested":{"x":1}}
                """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();

        try {
            WebFetchTool tool = new WebFetchTool(50000);
            Map<String, Object> args = Map.of("url", "http://localhost:" + server.getAddress().getPort() + "/json");
            ToolResult result = tool.execute(args);

            assertFalse(result.isError());
            assertTrue(result.forLLM().contains("extractor: json"));
            assertTrue(result.forLLM().contains("\"hello\" : \"world\""));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testWebFetchToolFallsBackToRawWhenJsonParsingFails() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/json", exchange -> {
            byte[] body = "not-json".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();

        try {
            WebFetchTool tool = new WebFetchTool(50000);
            Map<String, Object> args = Map.of("url", "http://localhost:" + server.getAddress().getPort() + "/json");
            ToolResult result = tool.execute(args);

            assertFalse(result.isError());
            assertTrue(result.forLLM().contains("extractor: raw"));
            assertTrue(result.forLLM().contains("not-json"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testWebFetchToolTruncatesLongTextContent() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/long", exchange -> {
            String bodyText = "<html><body>" + "a".repeat(120) + "</body></html>";
            byte[] body = bodyText.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();

        try {
            WebFetchTool tool = new WebFetchTool(50000);
            Map<String, Object> args = Map.of(
                "url", "http://localhost:" + server.getAddress().getPort() + "/long",
                "maxChars", 101
            );
            ToolResult result = tool.execute(args);

            assertFalse(result.isError());
            assertTrue(result.forLLM().contains("truncated: true"));
            assertTrue(result.forLLM().contains("extractor: text"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testWebFetchToolRejectsInvalidMaxCharsWithFallbackDefault() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/invalid-max", exchange -> {
            byte[] body = "<html><body>short-body</body></html>".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();

        try {
            WebFetchTool tool = new WebFetchTool(50000);
            Map<String, Object> args = Map.of(
                "url", "http://localhost:" + server.getAddress().getPort() + "/invalid-max",
                "maxChars", 50
            );
            ToolResult result = tool.execute(args);

            assertFalse(result.isError());
            assertFalse(result.forLLM().contains("truncated: true"));
            assertTrue(result.forLLM().contains("short-body"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testWebFetchToolHandlesNonSuccessResponseAsError() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/error", exchange -> {
            byte[] body = "bad".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();

        try {
            WebFetchTool tool = new WebFetchTool(50000);
            Map<String, Object> args = Map.of("url", "http://localhost:" + server.getAddress().getPort() + "/error");
            ToolResult result = tool.execute(args);

            assertTrue(result.isError());
            assertTrue(result.forLLM().contains("request failed: HTTP 503"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testWebFetchToolFetchesRawBinaryAsFallback() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/raw", exchange -> {
            byte[] body = "plain-text ".repeat(20).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/plain");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();

        try {
            WebFetchTool tool = new WebFetchTool(50000);
            Map<String, Object> args = Map.of(
                "url", "http://localhost:" + server.getAddress().getPort() + "/raw",
                "maxChars", 101
            );
            ToolResult result = tool.execute(args);

            assertFalse(result.isError());
            assertTrue(result.forLLM().contains("extractor: raw"));
            assertTrue(result.forLLM().contains("truncated: true"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testWebFetchToolRespectsCancellationContext() {
        WebFetchTool tool = new WebFetchTool(50000);
        ExecutionContext context = ExecutionContext.cancellable();
        context.cancel("cancel-for-test");

        Map<String, Object> args = Map.of("url", "http://localhost:1");
        ToolResult result = tool.execute(args, context);

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("fetch cancelled: cancel-for-test"));
    }

}
