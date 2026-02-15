package com.jclaw.gateway;

import com.jclaw.agent.AgentLoop;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import com.jclaw.providers.LLMProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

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
        LLMProvider mockProvider = (messages, tools) ->
            new LLMProvider.LLMResponse("OK", List.of(), "end_turn");

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, mockProvider);
        gateway = new GatewayService(config, agent);

        assertNotNull(gateway);
    }

    @Test
    void testGatewayStartStop(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        LLMProvider mockProvider = (messages, tools) ->
            new LLMProvider.LLMResponse("OK", List.of(), "end_turn");

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, mockProvider);
        gateway = new GatewayService(config, agent);

        gateway.start();
        assertTrue(gateway.isRunning());

        // Give it a moment to fully start
        Thread.sleep(500);

        gateway.stop();
        assertFalse(gateway.isRunning());
    }

    @Test
    void testHealthEndpoint(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        LLMProvider mockProvider = (messages, tools) ->
            new LLMProvider.LLMResponse("OK", List.of(), "end_turn");

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, mockProvider);
        gateway = new GatewayService(config, agent);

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
    }
}
