package com.jclaw.skills;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SkillManifestLoaderTest {

    @Test
    void parsesJsonManifest() throws Exception {
        SkillManifest manifest = new SkillManifestLoader().parse("manifest.json", """
            {
              "name": "weather",
              "description": "Weather helper",
              "version": "1.0.0",
              "capabilities": ["read", "network"]
            }
            """);

        assertEquals("weather", manifest.name());
        assertEquals("1.0.0", manifest.version());
        assertEquals(java.util.Set.of("read", "network"), manifest.capabilities());
    }

    @Test
    void rejectsManifestWithUnsupportedCapability() {
        IOException error = assertThrows(IOException.class, () -> new SkillManifestLoader().parse("manifest.json", """
            {
              "name": "weather",
              "description": "Weather helper",
              "version": "1.0.0",
              "capabilities": ["teleport"]
            }
            """));

        assertEquals("manifest.json has unsupported capability 'teleport'", error.getMessage());
    }

    @Test
    void rejectsYamlManifestFormat() {
        IOException error = assertThrows(IOException.class, () -> new SkillManifestLoader().parse("manifest.yaml", """
            name: weather
            description: Weather helper
            version: 1.0.0
            capabilities:
              - read
            """));

        assertEquals("manifest.yaml must be JSON", error.getMessage());
    }
}
