package com.jclaw.tools;

import com.jclaw.skills.SkillsLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UseSkillToolTest {

    @Test
    void loadsSkillContentAndCapabilities(@TempDir Path tempDir) throws Exception {
        Path skillDir = tempDir.resolve("skills").resolve("weather");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("manifest.json"), """
            {
              "name": "weather",
              "description": "Weather helper",
              "version": "1.0.0",
              "capabilities": ["read", "network"]
            }
            """);
        Files.writeString(skillDir.resolve("SKILL.md"), """
            ---
            name: weather
            description: Weather helper
            ---
            Use the weather API carefully.
            """);

        UseSkillTool tool = new UseSkillTool(new SkillsLoader(tempDir.toString(), null, null));
        ToolResult result = tool.execute(Map.of("skill", "weather"));

        assertFalse(result.isError());
        assertTrue(result.forLLM().contains("weather"));
        assertTrue(result.forLLM().contains("read"));
        assertTrue(result.forLLM().contains("network"));
        assertTrue(result.forLLM().contains("Use the weather API carefully."));
        assertEquals("weather", result.metadata().get("skill"));
        assertEquals(List.of("network", "read"), result.metadata().get("capabilities"));
    }

    @Test
    void returnsErrorForMissingSkill(@TempDir Path tempDir) {
        UseSkillTool tool = new UseSkillTool(new SkillsLoader(tempDir.toString(), null, null));

        ToolResult result = tool.execute(Map.of("skill", "missing"));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("not found"));
    }
}
