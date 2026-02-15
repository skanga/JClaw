package com.jclaw.skills;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SkillsLoaderTest {

    @Test
    void testSkillsLoaderCreation(@TempDir Path tempDir) {
        SkillsLoader loader = new SkillsLoader(
            tempDir.toString(),
            tempDir.resolve("global").toString(),
            tempDir.resolve("builtin").toString()
        );
        assertNotNull(loader);
    }

    @Test
    void testListSkillsEmpty(@TempDir Path tempDir) {
        SkillsLoader loader = new SkillsLoader(
            tempDir.toString(),
            tempDir.resolve("global").toString(),
            tempDir.resolve("builtin").toString()
        );

        List<SkillInfo> skills = loader.listSkills();
        assertEquals(0, skills.size());
    }

    @Test
    void testListSkillsFromWorkspace(@TempDir Path tempDir) throws Exception {
        // Create workspace skill
        Path skillDir = tempDir.resolve("skills").resolve("test-skill");
        Files.createDirectories(skillDir);

        String skillContent = """
            ---
            name: test-skill
            description: A test skill
            ---

            # Test Skill

            This is a test skill.
            """;

        Files.writeString(skillDir.resolve("SKILL.md"), skillContent);

        SkillsLoader loader = new SkillsLoader(
            tempDir.toString(),
            tempDir.resolve("global").toString(),
            tempDir.resolve("builtin").toString()
        );

        List<SkillInfo> skills = loader.listSkills();
        assertEquals(1, skills.size());
        assertEquals("test-skill", skills.get(0).name());
        assertEquals("workspace", skills.get(0).source());
        assertEquals("A test skill", skills.get(0).description());
    }

    @Test
    void testLoadSkill(@TempDir Path tempDir) throws Exception {
        Path skillDir = tempDir.resolve("skills").resolve("github");
        Files.createDirectories(skillDir);

        String skillContent = """
            ---
            name: github
            description: GitHub integration
            ---

            # GitHub Skill

            Use this skill to interact with GitHub.
            """;

        Files.writeString(skillDir.resolve("SKILL.md"), skillContent);

        SkillsLoader loader = new SkillsLoader(tempDir.toString(), null, null);

        String content = loader.loadSkill("github");
        assertNotNull(content);
        assertFalse(content.contains("---")); // Frontmatter stripped
        assertTrue(content.contains("GitHub Skill"));
    }

    @Test
    void testSkillPriority(@TempDir Path tempDir) throws Exception {
        // Create workspace skill
        Path workspaceSkill = tempDir.resolve("skills").resolve("test");
        Files.createDirectories(workspaceSkill);
        Files.writeString(workspaceSkill.resolve("SKILL.md"),
            "---\nname: test\ndescription: Workspace version\n---\nWorkspace");

        // Create global skill
        Path globalSkill = tempDir.resolve("global").resolve("skills").resolve("test");
        Files.createDirectories(globalSkill);
        Files.writeString(globalSkill.resolve("SKILL.md"),
            "---\nname: test\ndescription: Global version\n---\nGlobal");

        SkillsLoader loader = new SkillsLoader(
            tempDir.toString(),
            tempDir.resolve("global").toString(),
            null
        );

        // Should load workspace version (higher priority)
        String content = loader.loadSkill("test");
        assertTrue(content.contains("Workspace"));
        assertFalse(content.contains("Global"));

        // Should list only workspace version
        List<SkillInfo> skills = loader.listSkills();
        assertEquals(1, skills.size());
        assertEquals("workspace", skills.get(0).source());
    }

    @Test
    void testBuildSkillsSummary(@TempDir Path tempDir) throws Exception {
        Path skillDir = tempDir.resolve("skills").resolve("weather");
        Files.createDirectories(skillDir);

        Files.writeString(skillDir.resolve("SKILL.md"),
            "---\nname: weather\ndescription: Get weather info\n---\nContent");

        SkillsLoader loader = new SkillsLoader(tempDir.toString(), null, null);

        String summary = loader.buildSkillsSummary();
        assertTrue(summary.contains("<skills>"));
        assertTrue(summary.contains("<name>weather</name>"));
        assertTrue(summary.contains("<description>Get weather info</description>"));
        assertTrue(summary.contains("<source>workspace</source>"));
    }
}
