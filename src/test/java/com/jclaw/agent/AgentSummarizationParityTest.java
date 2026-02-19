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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

        Config config = Config.createDefault()
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    tempDir.toString(),
                    true,
                    "openai",
                    "test-model",
                    120,
                    0.7,
                    20
                )
            ));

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

    @Test
    void testLargeHistoryUsesTwoPartSummarizationAndMerge(@TempDir Path tempDir) throws Exception {
        AtomicInteger batchCalls = new AtomicInteger(0);
        AtomicInteger mergeCalls = new AtomicInteger(0);
        List<String> prompts = new ArrayList<>();

        LLMProvider provider = (messages, tools) -> {
            String prompt = extractSinglePrompt(messages);
            if (prompt == null) {
                return new LLMProvider.LLMResponse("ok", List.of(), "end_turn");
            }

            prompts.add(prompt);
            if (prompt.startsWith("Provide a concise summary of this conversation segment")) {
                int index = batchCalls.incrementAndGet();
                return new LLMProvider.LLMResponse("part-" + index + "-summary", List.of(), "end_turn");
            }
            if (prompt.startsWith("Merge these two conversation summaries into one cohesive summary")) {
                mergeCalls.incrementAndGet();
                return new LLMProvider.LLMResponse("merged-summary", List.of(), "end_turn");
            }
            return new LLMProvider.LLMResponse("ok", List.of(), "end_turn");
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), summaryConfig(tempDir, 8192), provider);
        SessionManager sessionManager = extractSessionManager(agent);
        String sessionKey = "cli:split-merge";

        for (int i = 0; i < 16; i++) {
            String role = (i % 2 == 0) ? "user" : "assistant";
            sessionManager.addMessage(sessionKey, new Message(role, "history message " + i));
        }

        invokeSummarizeSession(agent, sessionKey);

        assertEquals(2, batchCalls.get(), "Expected two summarizeBatch calls for split history");
        assertEquals(1, mergeCalls.get(), "Expected one merge call");
        assertEquals("merged-summary", sessionManager.getSummary(sessionKey));
        assertEquals(4, sessionManager.getMessages(sessionKey).size(), "Expected history truncation to keep last 4");
        assertTrue(
            prompts.stream().anyMatch(p -> p.startsWith("Merge these two conversation summaries into one cohesive summary")),
            "Expected merge prompt to be sent to provider"
        );
    }

    @Test
    void testOversizedMessagesAreOmittedAndSummaryGetsNote(@TempDir Path tempDir) throws Exception {
        AtomicReference<String> summaryPrompt = new AtomicReference<>("");

        LLMProvider provider = (messages, tools) -> {
            String prompt = extractSinglePrompt(messages);
            if (prompt == null) {
                return new LLMProvider.LLMResponse("ok", List.of(), "end_turn");
            }

            if (prompt.startsWith("Provide a concise summary of this conversation segment")) {
                summaryPrompt.set(prompt);
                return new LLMProvider.LLMResponse("base-summary", List.of(), "end_turn");
            }
            return new LLMProvider.LLMResponse("ok", List.of(), "end_turn");
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), summaryConfig(tempDir, 100), provider);
        SessionManager sessionManager = extractSessionManager(agent);
        String sessionKey = "cli:oversized";

        String oversized = "X".repeat(250); // estimateTokens/4 => 62 > contextWindow/2 (50)
        sessionManager.addMessage(sessionKey, new Message("user", "small-1"));
        sessionManager.addMessage(sessionKey, new Message("assistant", oversized));
        sessionManager.addMessage(sessionKey, new Message("user", "small-2"));
        sessionManager.addMessage(sessionKey, new Message("assistant", "tail-1"));
        sessionManager.addMessage(sessionKey, new Message("user", "tail-2"));
        sessionManager.addMessage(sessionKey, new Message("assistant", "tail-3"));
        sessionManager.addMessage(sessionKey, new Message("user", "tail-4"));

        invokeSummarizeSession(agent, sessionKey);

        String prompt = summaryPrompt.get();
        assertTrue(prompt.startsWith("Provide a concise summary of this conversation segment"));
        assertFalse(prompt.contains(oversized), "Oversized message should be omitted from summarizeBatch prompt");

        String summary = sessionManager.getSummary(sessionKey);
        assertTrue(summary.contains("base-summary"));
        assertTrue(summary.contains("[Note: Some oversized messages were omitted from this summary for efficiency.]"));
        assertEquals(4, sessionManager.getMessages(sessionKey).size(), "Expected history truncation to keep last 4");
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

    private static Config summaryConfig(Path workspace, int maxTokens) {
        return Config.createDefault()
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    workspace.toString(),
                    true,
                    "openai",
                    "test-model",
                    maxTokens,
                    0.7,
                    20
                )
            ));
    }

    private static String extractSinglePrompt(List<Message> messages) {
        if (messages == null || messages.size() != 1) {
            return null;
        }
        Message message = messages.getFirst();
        if (!"user".equals(message.role())) {
            return null;
        }
        return message.content() == null ? "" : message.content();
    }

    private static void invokeSummarizeSession(AgentLoop agent, String sessionKey) throws Exception {
        Method summarizeSession = AgentLoop.class.getDeclaredMethod("summarizeSession", String.class);
        summarizeSession.setAccessible(true);
        summarizeSession.invoke(agent, sessionKey);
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
