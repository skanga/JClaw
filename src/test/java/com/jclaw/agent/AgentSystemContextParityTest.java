package com.jclaw.agent;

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
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentSystemContextParityTest {

    @Test
    void testAgentBuildsSystemContextWithBootstrapSkillsAndMemory(@TempDir Path tempDir) throws Exception {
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
        assertTrue(system.content().contains("Long-term Memory"), "Long-term memory section should be present");
        assertTrue(system.content().contains("Recent Daily Notes"), "Recent daily notes should be present");
        assertTrue(system.content().contains("## Current Session"), "Current session section should be present");
        assertTrue(system.content().contains("Channel: discord"), "Session channel should be included");
        assertTrue(system.content().contains("Chat ID: room-123"), "Session chat id should be included");

        // Session persistence should not include synthetic system prompt
        String sessionJson = Files.readString(tempDir.resolve("sessions").resolve("discord_room-123.json"));
        assertFalse(sessionJson.contains("\"role\":\"system\""));
    }
}
