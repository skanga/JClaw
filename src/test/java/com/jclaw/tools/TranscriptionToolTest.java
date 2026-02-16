package com.jclaw.tools;

import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.HashMap;
import static org.junit.jupiter.api.Assertions.*;

class TranscriptionToolTest {

    @Test
    void testTranscriptionToolCreation() {
        TranscriptionTool tool = new TranscriptionTool("test-api-key");
        assertNotNull(tool);
        assertEquals("transcribe_audio", tool.name());
    }

    @Test
    void testGetDescription() {
        TranscriptionTool tool = new TranscriptionTool("test-api-key");
        String description = tool.description();

        assertNotNull(description);
        assertTrue(description.contains("Transcribe"));
        assertTrue(description.contains("Groq"));
    }

    @Test
    void testGetParametersSchema() {
        TranscriptionTool tool = new TranscriptionTool("test-api-key");
        Map<String, Object> params = tool.parameters();

        assertNotNull(params);
        assertTrue(params.containsKey("properties"));
        Object propertiesValue = params.get("properties");

        Map<String, Object> properties = new HashMap<>();
        if (propertiesValue instanceof Map<?, ?> rawProperties) {
            rawProperties.forEach((key, value) -> {
                if (key instanceof String keyStr) {
                    properties.put(keyStr, value);
                }
            });
        } else {
            fail("Expected properties to be a Map, but got: " + propertiesValue);
        }

        assertTrue(properties.containsKey("file_path"));
        assertTrue(properties.containsKey("language"));
        assertTrue(properties.containsKey("prompt"));
    }

    @Test
    void testExecuteWithMissingFile() {
        TranscriptionTool tool = new TranscriptionTool("test-api-key");
        Map<String, Object> args = Map.of("file_path", "/nonexistent/file.mp3");

        ToolResult result = tool.execute(args);

        assertNotNull(result);
        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("not found"));
    }
}
