package com.jclaw.skills;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillsLoaderCapabilityTest {

    @Test
    void findSkillParsesYamlCapabilityList(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Path skillDir = workspace.resolve("skills").resolve("weather");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("SKILL.md"), """
            ---
            name: weather
            description: Weather helper
            capabilities:
              - read
              - network
            ---
            Use the weather APIs.
            """);

        SkillsLoader loader = new SkillsLoader(workspace.toString(), null, null);
        LoadedSkill skill = loader.findSkill("weather").orElseThrow();

        assertEquals(Set.of("read", "network"), skill.capabilities());
        assertTrue(skill.content().contains("Use the weather APIs."));
    }

    @Test
    void buildSkillsSummaryIncludesCapabilities(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Path skillDir = workspace.resolve("skills").resolve("ops");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("SKILL.md"), """
            ---
            {"name":"ops","description":"Operations helper","capabilities":["read","shell"]}
            ---
            Run operations tasks.
            """);

        SkillsLoader loader = new SkillsLoader(workspace.toString(), null, null);
        String summary = loader.buildSkillsSummary();

        assertTrue(summary.contains("<capabilities>"));
        assertTrue(summary.contains("read"));
        assertTrue(summary.contains("shell"));
    }
}
