package com.jclaw.agent;

import com.jclaw.config.Config;
import com.jclaw.providers.LLMProvider;
import com.jclaw.session.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AgentTokenEstimationParityTest {

    @Test
    void testEstimateTokensUsesCodePointsForSupplementaryCjk(@TempDir Path tempDir) throws Exception {
        AgentLoop agent = new AgentLoop(tempDir.toString(), minimalConfig(tempDir), noOpProvider());

        String supplementaryCjk = "\uD840\uDC00".repeat(3); // U+20000 repeated
        assertEquals(6, supplementaryCjk.length(), "UTF-16 length should include surrogate pairs");

        Method estimateString = AgentLoop.class.getDeclaredMethod("estimateTokens", String.class);
        estimateString.setAccessible(true);
        int runeCount = (int) estimateString.invoke(agent, supplementaryCjk);
        assertEquals(3, runeCount, "Token base count must be code point (rune) count");

        Method estimateMessages = AgentLoop.class.getDeclaredMethod("estimateTokens", List.class);
        estimateMessages.setAccessible(true);
        int estimatedTokens = (int) estimateMessages.invoke(agent, List.of(new Message("user", supplementaryCjk)));
        assertEquals(1, estimatedTokens, "List estimator should match Go rune-count heuristic (runes/3)");
    }

    private static Config minimalConfig(Path workspace) {
        return Config.createDefault()
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    workspace.toString(),
                    true,
                    "openai",
                    "test-model",
                    256,
                    0.7,
                    20
                )
            ));
    }

    private static LLMProvider noOpProvider() {
        return (messages, tools) -> new LLMProvider.LLMResponse("ok", List.of(), "end_turn");
    }
}
