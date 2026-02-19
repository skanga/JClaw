package com.jclaw.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;
import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.*;

class TranscriptionToolTest {
    private static final String API_KEY = "test-api-key";

    @Test
    void testTranscriptionToolCreation(@TempDir Path workspace) {
        TranscriptionTool tool = new TranscriptionTool(API_KEY, workspace.toString());
        assertNotNull(tool);
        assertEquals("transcribe_audio", tool.name());
    }

    @Test
    void testGetDescription(@TempDir Path workspace) {
        TranscriptionTool tool = new TranscriptionTool(API_KEY, workspace.toString());
        String description = tool.description();

        assertNotNull(description);
        assertTrue(description.contains("Transcribe"));
        assertTrue(description.contains("Groq"));
    }

    @Test
    void testGetParametersSchema(@TempDir Path workspace) {
        TranscriptionTool tool = new TranscriptionTool(API_KEY, workspace.toString());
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
    void testExecuteWithMissingFile(@TempDir Path workspace) {
        TranscriptionTool tool = new TranscriptionTool(API_KEY, workspace.toString());
        Map<String, Object> args = Map.of("file_path", "nonexistent/file.mp3");

        ToolResult result = tool.execute(args);

        assertNotNull(result);
        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("not found"));
    }

    @Test
    void testExecuteRejectsPathTraversal(@TempDir Path workspace) {
        TranscriptionTool tool = new TranscriptionTool(API_KEY, workspace.toString(), true);
        Map<String, Object> args = Map.of("file_path", "../outside.mp3");

        ToolResult result = tool.execute(args);

        assertTrue(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("outside"));
    }

    @Test
    void testExecuteRejectsAbsolutePathWhenRestricted(@TempDir Path workspace) {
        TranscriptionTool tool = new TranscriptionTool(API_KEY, workspace.toString(), true);
        Map<String, Object> args = Map.of("file_path", workspace.resolveSibling("outside.mp3"));

        ToolResult result = tool.execute(args);

        assertTrue(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("absolute"));
    }

    @Test
    void registersNetworkExecutorShutdownHook() throws Exception {
        TranscriptionTool tool = new TranscriptionTool(API_KEY, "workspace");
        Thread shutdownHook = TranscriptionTool.shutdownHookForTesting();
        assertEquals("jclaw-transcription-executor-shutdown", shutdownHook.getName());
        assertTrue(TranscriptionTool.activeInstancesForTesting().contains(tool));
        assertTrue(Runtime.getRuntime().removeShutdownHook(shutdownHook), "shutdown hook should be registered");
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        tool.shutdown();
        assertFalse(TranscriptionTool.activeInstancesForTesting().contains(tool));
    }
}
