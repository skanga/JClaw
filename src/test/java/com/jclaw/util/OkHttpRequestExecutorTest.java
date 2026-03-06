package com.jclaw.util;

import okhttp3.Response;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OkHttpRequestExecutorTest {
    private MockWebServer server;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
    }

    @AfterEach
    void tearDown() throws IOException {
        server.shutdown();
    }

    @Test
    void getReturnsResponseBody() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));
        OkHttpRequestExecutor executor = new OkHttpRequestExecutor(OkHttpClients.shared());

        try (Response response = executor.get(server.url("/ping").toString(), Map.of("X-Test", "1"))) {
            assertEquals(200, response.code());
            assertEquals("ok", response.body().string());
            assertEquals("1", response.request().header("X-Test"));
        }
    }

    @Test
    void postJsonSendsBody() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(201).setBody("created"));
        OkHttpRequestExecutor executor = new OkHttpRequestExecutor(OkHttpClients.shared());

        try (Response response = executor.postJson(server.url("/echo").toString(), Map.of(), "{\"a\":1}")) {
            assertEquals(201, response.code());
            assertEquals("created", response.body().string());
        }
    }

    @Test
    void respectsCallTimeoutOverride() throws Exception {
        server.enqueue(new MockResponse()
            .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE));

        OkHttpRequestExecutor executor = new OkHttpRequestExecutor(OkHttpClients.shared());

        assertThrows(IOException.class, () -> executor.execute(
            new okhttp3.Request.Builder().url(server.url("/slow")).build(),
            Duration.ofMillis(50)
        ));
    }
}
