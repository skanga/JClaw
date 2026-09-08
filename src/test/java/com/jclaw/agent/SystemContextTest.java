package com.jclaw.agent;

import com.jclaw.agent.ContextBuilder;
import com.jclaw.agent.context.TrustPolicy;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import com.jclaw.providers.LLMProvider;
import com.jclaw.session.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

class SystemContextTest {

    @Test
    void agentBuildsSystemContextWithBootstrapSkillsAndMemory(@TempDir Path tempDir) throws Exception {
        // Bootstrap files
        Files.writeString(tempDir.resolve("AGENT.md"), "# Agent bootstrap\nFollow workspace policy.");
        Files.writeString(tempDir.resolve("SOUL.md"), "# Soul\nCore values.");
        Files.writeString(tempDir.resolve("USER.md"), "# User\nKnown preferences.");
        Files.writeString(tempDir.resolve("IDENTITY.md"), "# Identity\nYou are JClaw.");

        // Skill
        Path skillDir = tempDir.resolve("skills").resolve("weather");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("SKILL.md"), """
            ---
            name: weather
            description: Get weather info
            ---

            Use this skill to fetch weather data.
            """);

        // Long-term memory
        Path memoryDir = tempDir.resolve("memory");
        Files.createDirectories(memoryDir);
        Files.writeString(memoryDir.resolve("MEMORY.md"), "Remember the user timezone is PST.");

        // Recent daily note
        String today = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        String month = today.substring(0, 6);
        Path dailyDir = memoryDir.resolve(month);
        Files.createDirectories(dailyDir);
        Files.writeString(dailyDir.resolve(today + ".md"), "# " + today + "\nDid a deployment.");

        AtomicReference<List<Message>> captured = new AtomicReference<>();
        LLMProvider provider = (messages, tools) -> {
            captured.set(messages);
            return new LLMProvider.LLMResponse("ok", List.of(), "end_turn");
        };

        Config config = ConfigLoader.createDefault();
        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);

        agent.processDirect("hello", "discord:room-123");

        List<Message> messages = captured.get();
        assertNotNull(messages);
        assertFalse(messages.isEmpty());
        assertTrue(messages.stream().anyMatch(m -> "system".equals(m.role())), "System message should be present");

        Message system = messages.get(0);
        assertTrue("system".equals(system.role()), "First message should be system context");
        assertTrue(system.content().contains("## AGENT.md"), "Bootstrap AGENT.md should be included");
        assertTrue(system.content().contains("## SOUL.md"), "Bootstrap SOUL.md should be included");
        assertTrue(system.content().contains("## USER.md"), "Bootstrap USER.md should be included");
        assertTrue(system.content().contains("## IDENTITY.md"), "Bootstrap IDENTITY.md should be included");
        assertTrue(system.content().contains("<skills>"), "Skills summary should be included");
        assertTrue(system.content().contains("<name>weather</name>"), "Skill metadata should be present");
        assertTrue(system.content().contains("call the use_skill tool"), "System prompt should instruct explicit skill activation");
        assertTrue(system.content().contains("Long-term Memory"), "Long-term memory section should be present");
        assertTrue(system.content().contains("Recent Daily Notes"), "Recent daily notes should be present");
        assertTrue(system.content().contains("## Current Session"), "Current session section should be present");
        assertTrue(system.content().contains("Channel: discord"), "Session channel should be included");
        assertTrue(system.content().contains("Chat ID: room-123"), "Session chat id should be included");

        // Session persistence should not include synthetic system prompt
        String sessionJson = Files.readString(tempDir.resolve("sessions").resolve(com.jclaw.session.SessionManager.sessionFilename("discord:room-123")));
        assertFalse(sessionJson.contains("\"role\":\"system\""));
    }

    @Test
    void systemContextIncludesStructuredMemory(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("AGENT.md"), "# Agent bootstrap\nFollow workspace policy.");
        StructuredMemoryStore store = new StructuredMemoryStore(tempDir.toString());
        store.put(new StructuredMemoryItem("item-1", "project", "Gateway token rotation", 0.95, List.of("security")));

        ContextBuilder builder = new ContextBuilder(tempDir.toString(), null);
        List<Message> messages = builder.buildMessages(List.of(), "hello", "cli:default");

        assertFalse(messages.isEmpty());
        assertTrue(messages.getFirst().content().contains("Structured Memory"));
        assertTrue(messages.getFirst().content().contains("Gateway token rotation"));
    }

    @Test
    void permissiveTrustPolicy_producesIdenticalStructure(@TempDir Path tempDir) throws Exception {
        // With a permissive policy, buildMessages() should produce the same structure as
        // with default construction (backward-compatibility regression).
        Files.writeString(tempDir.resolve("AGENT.md"), "# Agent\nFollow workspace policy.");
        Path memoryDir = tempDir.resolve("memory");
        Files.createDirectories(memoryDir);
        Files.writeString(memoryDir.resolve("MEMORY.md"), "Remember user timezone is PST.");

        var defaultBuilder = new ContextBuilder(tempDir.toString(), null);
        var permissiveBuilder = new ContextBuilder(tempDir.toString(), null, TrustPolicy.permissive());

        List<Message> history = List.of();
        var defaultMessages  = defaultBuilder.buildMessages(history, "hi", "cli:default");
        var permissiveMessages = permissiveBuilder.buildMessages(history, "hi", "cli:default");

        assertEquals(defaultMessages.size(), permissiveMessages.size(),
                "Permissive policy must produce same number of messages as default");
        for (int i = 0; i < defaultMessages.size(); i++) {
            assertEquals(defaultMessages.get(i).role(), permissiveMessages.get(i).role(),
                    "Message " + i + " role must match");
            assertEquals(defaultMessages.get(i).content(), permissiveMessages.get(i).content(),
                    "Message " + i + " content must match");
        }
    }

    @Test
    void trustFiltering_excludesLowTrustMemory(@TempDir Path tempDir) throws Exception {
        // Write a memory file
        Path memoryDir = tempDir.resolve("memory");
        Files.createDirectories(memoryDir);
        Files.writeString(memoryDir.resolve("MEMORY.md"), "Super secret memory.");

        // Set minimum trust above default memory trust (0.7)
        var policy = new TrustPolicy(0.8, Map.of(), Map.of(), 0.85, 0.7, Set.of(), Set.of());
        var builder = new ContextBuilder(tempDir.toString(), null, policy);

        var messages = builder.buildMessages(List.of(), "hi", "cli:default");
        assertFalse(messages.isEmpty());

        Message system = messages.get(0);
        assertEquals("system", system.role());
        // Memory trust is 0.7 which is below threshold 0.8 — should be excluded
        assertFalse(system.content().contains("Super secret memory."),
                "Memory below trust threshold should be excluded from system prompt");
    }

    @Test
    void trustFiltering_excludesByProvenance(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("SOUL.md"), "# Soul\nCore values for SOUL.");
        Path memoryDir = tempDir.resolve("memory");
        Files.createDirectories(memoryDir);
        Files.writeString(memoryDir.resolve("MEMORY.md"), "Some memory.");

        // Exclude the SOUL.md bootstrap file by provenance
        var policy = new TrustPolicy(0.0, Map.of(), Map.of(), 0.85, 0.7,
                Set.of("bootstrap_file:SOUL.md"), Set.of());
        var builder = new ContextBuilder(tempDir.toString(), null, policy);

        var messages = builder.buildMessages(List.of(), "hi", "cli:default");
        Message system = messages.get(0);
        assertFalse(system.content().contains("## SOUL.md"),
                "SOUL.md excluded by provenance rule should not appear in system prompt");
    }

    // -----------------------------------------------------------------------
    // Edge-case tests: null/empty inputs to ContextBuilder
    // -----------------------------------------------------------------------

    @Test
    void buildMessages_withNullHistory_doesNotThrow(@TempDir Path tempDir) {
        var builder = new ContextBuilder(tempDir.toString(), null);
        var messages = assertDoesNotThrow(
                () -> builder.buildMessages(null, "hello", "cli:default"));
        assertFalse(messages.isEmpty());
        assertEquals("system", messages.get(0).role());
        Message userMsg = messages.get(messages.size() - 1);
        assertEquals("user", userMsg.role());
        assertEquals("hello", userMsg.content());
    }

    @Test
    void buildMessages_withNullCurrentMessage_producesEmptyUserMessage(@TempDir Path tempDir) {
        var builder = new ContextBuilder(tempDir.toString(), null);
        // null currentMessage is replaced with "" inside buildContextParts
        var messages = builder.buildMessages(List.of(), (String) null, "cli:default");
        Message userMsg = messages.get(messages.size() - 1);
        assertEquals("user", userMsg.role());
        assertEquals("", userMsg.content(), "null currentMessage must produce empty-string user message");
    }

    @Test
    void buildMessages_withNullSessionKey_noSessionMetadata(@TempDir Path tempDir) {
        var builder = new ContextBuilder(tempDir.toString(), null);
        var messages = assertDoesNotThrow(
                () -> builder.buildMessages(List.of(), "hi", null));
        assertFalse(messages.isEmpty());
        // No session metadata — system message must not contain "## Current Session"
        Message system = messages.get(0);
        assertFalse(system.content().contains("## Current Session"),
                "null sessionKey must not produce session metadata block");
    }

    @Test
    void buildMessages_withBlankSessionKey_noSessionMetadata(@TempDir Path tempDir) {
        var builder = new ContextBuilder(tempDir.toString(), null);
        var messages = builder.buildMessages(List.of(), "hi", "   ");
        Message system = messages.get(0);
        assertFalse(system.content().contains("## Current Session"),
                "blank sessionKey must not produce session metadata block");
    }

    @Test
    void buildMessages_withMalformedSessionKey_noSessionMetadata(@TempDir Path tempDir) {
        var builder = new ContextBuilder(tempDir.toString(), null);
        // No colon → parseSession returns null
        var messages = builder.buildMessages(List.of(), "hi", "nodot");
        Message system = messages.get(0);
        assertFalse(system.content().contains("## Current Session"),
                "sessionKey without colon must not produce session metadata block");

        // Colon at position 0 → separator <= 0 → null
        var messages2 = builder.buildMessages(List.of(), "hi", ":value");
        assertFalse(messages2.get(0).content().contains("## Current Session"),
                "sessionKey starting with colon must not produce session metadata block");

        // Colon at last position → separator >= length-1 → null
        var messages3 = builder.buildMessages(List.of(), "hi", "channel:");
        assertFalse(messages3.get(0).content().contains("## Current Session"),
                "sessionKey ending with colon must not produce session metadata block");
    }

    @Test
    void buildMessages_withNullSummary_noSummarySection(@TempDir Path tempDir) {
        var builder = new ContextBuilder(tempDir.toString(), null);
        // Use the 4-arg overload (history, summary, currentMessage, sessionKey)
        var messages = builder.buildMessages(List.of(), null, "hi", "cli:default");
        Message system = messages.get(0);
        assertFalse(system.content().contains("Summary of Previous Conversation"),
                "null summary must not produce a summary section in the system prompt");
    }

    @Test
    void buildMessages_withBlankSummary_noSummarySection(@TempDir Path tempDir) {
        var builder = new ContextBuilder(tempDir.toString(), null);
        var messages = builder.buildMessages(List.of(), "   ", "hi", "cli:default");
        Message system = messages.get(0);
        assertFalse(system.content().contains("Summary of Previous Conversation"),
                "blank summary must not produce a summary section in the system prompt");
    }

    @Test
    void buildMessages_orphanedLeadingToolMessages_areStripped(@TempDir Path tempDir) {
        var builder = new ContextBuilder(tempDir.toString(), null);
        // History: [tool, tool, user, assistant] — first two are orphaned tool messages
        List<Message> history = List.of(
                new Message("tool", "tool-result-1"),
                new Message("tool", "tool-result-2"),
                new Message("user", "real user message"),
                new Message("assistant", "real assistant reply")
        );
        var messages = builder.buildMessages(history, "hi", "cli:default");
        // The two orphaned tool messages must not appear; the two real messages must be present
        long userCount = messages.stream().filter(m -> "user".equals(m.role())).count();
        long toolCount = messages.stream().filter(m -> "tool".equals(m.role())).count();
        // Only one user message in history survives + the current "hi" = 2 user messages
        assertEquals(2, userCount, "should have history user message + current user message");
        assertEquals(0, toolCount, "orphaned leading tool messages must be stripped");
    }

    @Test
    void buildMessages_allToolHistory_strippedCompletely(@TempDir Path tempDir) {
        var builder = new ContextBuilder(tempDir.toString(), null);
        // All history messages are tool role — all are orphans
        List<Message> history = List.of(
                new Message("tool", "only-tool-1"),
                new Message("tool", "only-tool-2")
        );
        var messages = builder.buildMessages(history, "hi", "cli:default");
        // No tool messages should remain; only system + user("hi")
        long toolCount = messages.stream().filter(m -> "tool".equals(m.role())).count();
        assertEquals(0, toolCount, "all-tool history must be stripped completely");
        assertEquals("user", messages.get(messages.size() - 1).role());
        assertEquals("hi", messages.get(messages.size() - 1).content());
    }

    @Test
    void buildMessages_withEmptyHistoryAndSummary_producesSystemAndUserOnly(@TempDir Path tempDir) {
        var builder = new ContextBuilder(tempDir.toString(), null);
        var messages = builder.buildMessages(List.of(), "", 0, "prompt", "cli:default");
        // Exactly 2 messages: system + user
        assertEquals(2, messages.size(),
                "empty history and no summary should produce system + user only");
        assertEquals("system", messages.get(0).role());
        assertEquals("user", messages.get(1).role());
        assertEquals("prompt", messages.get(1).content());
    }
}
