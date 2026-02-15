package com.jclaw.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class ConfigLoaderTest {
    @Test
    void testLoadConfig(@TempDir Path tempDir) throws Exception {
        Path configFile = tempDir.resolve("config.json");
        Files.writeString(configFile, """
            {
              "agents": {
                "defaults": {
                  "workspace": "/tmp/workspace",
                  "model": "claude-3-5-sonnet-20241022",
                  "max_tokens": 8192
                }
              }
            }
            """);

        Config config = ConfigLoader.load(configFile);
        assertNotNull(config);
        assertEquals("/tmp/workspace", config.agents().defaults().workspace());
        assertEquals("claude-3-5-sonnet-20241022", config.agents().defaults().model());
        assertEquals(8192, config.agents().defaults().maxTokens());
    }

    @Test
    void testDefaultConfig() {
        Config config = ConfigLoader.createDefault();
        assertNotNull(config);
        assertTrue(config.agents().defaults().workspace().contains(".jclaw"));
    }
}
