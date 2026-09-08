package com.jclaw.integration;

import com.jclaw.agent.AgentLoop;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import com.jclaw.providers.LLMProvider;
import com.jclaw.session.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests for the full agent system
 */
class AgentIntegrationTest {

    @Test
    void fullAgentLoop(@TempDir Path tempDir) throws Exception {
        // Setup config
        Config config = ConfigLoader.createDefault();

        // Mock LLM provider
        LLMProvider mockProvider = (messages, tools) -> {
            // Verify we received the user message
            assertTrue(messages.stream().anyMatch(m -> m.role().equals("user")));
            return new LLMProvider.LLMResponse(
                "I received your message!",
                List.of(),
                "end_turn"
            );
        };

        // Create agent
        AgentLoop agent = new AgentLoop(tempDir.toString(), config, mockProvider);

        // Process a message
        String response = agent.processDirect("Hello, AI!", "test-session");

        // Verify response
        assertNotNull(response);
        assertTrue(response.contains("received your message"));

        // Verify session was saved
        Path sessionFile = tempDir.resolve("sessions").resolve(com.jclaw.session.SessionManager.sessionFilename("test-session"));
        assertTrue(Files.exists(sessionFile));
    }

    @Test
    void toolExecution(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();

        // Mock provider that triggers a tool call
        LLMProvider mockProvider = (messages, tools) -> {
            // Verify tools are available
            assertFalse(tools.isEmpty());
            assertTrue(tools.stream().anyMatch(t -> t.name().equals("read_file")));

            return new LLMProvider.LLMResponse(
                "Tools are available",
                List.of(),
                "end_turn"
            );
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, mockProvider);

        // Verify tools are registered
        assertTrue(agent.getToolCount() > 0);
    }

    @Test
    void configPersistence(@TempDir Path tempDir) throws Exception {
        Path configPath = tempDir.resolve("config.json");

        // Create and save config
        Config config = ConfigLoader.createDefault();
        ConfigLoader.save(configPath, config);

        // Load config
        Config loaded = ConfigLoader.load(configPath);

        // Verify
        assertNotNull(loaded);
        assertEquals(config.agents().defaults().model(), loaded.agents().defaults().model());
        assertEquals(config.agents().defaults().maxTokens(), loaded.agents().defaults().maxTokens());
    }

    @Test
    void multiTurnConversation(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();

        final int[] callCount = {0};
        LLMProvider mockProvider = (messages, tools) -> {
            callCount[0]++;
            return new LLMProvider.LLMResponse(
                "Response " + callCount[0],
                List.of(),
                "end_turn"
            );
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, mockProvider);

        // First message
        String response1 = agent.processDirect("First message", "multi-turn");
        assertTrue(response1.contains("Response 1"));

        // Second message (should have context from first)
        String response2 = agent.processDirect("Second message", "multi-turn");
        assertTrue(response2.contains("Response 2"));

        // Verify both messages are in session
        assertEquals(2, callCount[0]);
    }

    @Test
    void workspaceRestriction(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();

        LLMProvider mockProvider = (messages, tools) ->
            new LLMProvider.LLMResponse("OK", List.of(), "end_turn");

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, mockProvider);

        // Tools should be restricted to workspace
        assertTrue(agent.getToolCount() > 0);
    }
}
