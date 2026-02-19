package com.jclaw.agent;

import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import com.jclaw.providers.LLMProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AgentLoopTest {
    @Test
    void testAgentLoopCreation(@TempDir Path tempDir) {
        Config config = ConfigLoader.createDefault();
        // Create mock provider
        LLMProvider mockProvider = (messages, tools) ->
            new LLMProvider.LLMResponse("Test response", List.of(), "end_turn");

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, mockProvider);
        assertNotNull(agent);
    }
}
