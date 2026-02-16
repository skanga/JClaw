package com.jclaw.agent;

import com.jclaw.config.Config;
import com.jclaw.providers.LLMProvider;
import com.jclaw.session.Message;
import com.jclaw.session.SessionManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentSummarizationParityTest {

    @Test
    void testConversationSummaryInjectedAndHistoryTruncated(@TempDir Path tempDir) throws Exception {
        AtomicInteger summaryCalls = new AtomicInteger(0);
        AtomicReference<List<Message>> lastConversationCall = new AtomicReference<>();

        LLMProvider provider = (messages, tools) -> {
            if (isSummaryPrompt(messages)) {
                summaryCalls.incrementAndGet();
                return new LLMProvider.LLMResponse("summary: user asked for status updates", List.of(), "end_turn");
            }

            lastConversationCall.set(List.copyOf(messages));
            return new LLMProvider.LLMResponse("ok", List.of(), "end_turn");
        };

        Config config = new Config(
            new Config.AgentsConfig(
                new Config.AgentDefaults(
                    tempDir.toString(),
                    true,
                    "openai",
                    "test-model",
                    120,
                    0.7,
                    20
                )
            ),
            null,
            null,
            null,
            null,
            null,
            null
        );

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        SessionManager sessionManager = extractSessionManager(agent);
        String sessionKey = "telegram:room-1";
        String largePayload = "This is a deliberately long message to trigger context truncation and summary generation parity checks.";

        for (int i = 0; i < 6; i++) {
            agent.processDirect("turn " + i + " " + largePayload, sessionKey);
        }

        waitForSummaryAndTruncation(sessionManager, sessionKey, Duration.ofSeconds(5));

        assertTrue(summaryCalls.get() > 0, "Expected summarization provider call");

        agent.processDirect("after-summary-turn", sessionKey);
        List<Message> captured = lastConversationCall.get();
        assertNotNull(captured);
        assertTrue(captured.size() <= 6, "Expected bounded prompt history after truncation");

        Message system = captured.get(0);
        assertEquals("system", system.role());
        assertTrue(system.content().contains("## Summary of Previous Conversation"));
        assertTrue(system.content().contains("summary: user asked for status updates"));
    }

    private static boolean isSummaryPrompt(List<Message> messages) {
        if (messages == null || messages.size() != 1) {
            return false;
        }
        Message message = messages.get(0);
        if (!"user".equals(message.role())) {
            return false;
        }
        String content = message.content();
        return content != null && content.contains("Provide a concise summary of this conversation segment");
    }

    private static void waitForSummaryAndTruncation(SessionManager manager, String sessionKey, Duration timeout)
        throws InterruptedException {
        Instant deadline = Instant.now().plus(timeout);

        while (Instant.now().isBefore(deadline)) {
            if (!manager.getSummary(sessionKey).isBlank() && manager.getMessages(sessionKey).size() <= 4) {
                return;
            }
            Thread.sleep(50);
        }

        throw new AssertionError("Timed out waiting for session summary/truncation");
    }

    private static SessionManager extractSessionManager(AgentLoop agent) {
        try {
            Field field = AgentLoop.class.getDeclaredField("sessionManager");
            field.setAccessible(true);
            return (SessionManager) field.get(agent);
        } catch (Exception e) {
            throw new AssertionError("Failed to access AgentLoop session manager", e);
        }
    }
}
