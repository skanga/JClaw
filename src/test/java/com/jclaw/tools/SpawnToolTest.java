package com.jclaw.tools;

import com.jclaw.providers.LLMProvider;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SpawnToolTest {

    @Test
    void testSpawnToolCreation() {
        LLMProvider mockProvider = (messages, tools) ->
            new LLMProvider.LLMResponse("Task completed", List.of(), "end_turn");

        ToolRegistry registry = new ToolRegistry();
        SpawnTool spawn = new SpawnTool(mockProvider, registry);

        assertEquals("spawn", spawn.name());
        assertTrue(spawn.description().contains("subagent"));
    }

    @Test
    void testSpawnExecution() throws Exception {
        LLMProvider mockProvider = (messages, tools) ->
            new LLMProvider.LLMResponse("Task completed", List.of(), "end_turn");

        ToolRegistry registry = new ToolRegistry();
        SpawnTool spawn = new SpawnTool(mockProvider, registry);

        Map<String, Object> args = Map.of(
            "task", "Test task",
            "label", "test"
        );

        ToolResult result = spawn.execute(args);

        assertTrue(result.isSuccess());
        assertTrue(result.content().contains("Spawned subagent"));
        assertTrue(result.content().contains("test"));

        // Wait a bit for async execution
        Thread.sleep(100);

        // Verify task was created
        List<SpawnTool.SubagentTask> tasks = spawn.getAllTasks();
        assertEquals(1, tasks.size());

        spawn.shutdown();
    }

    @Test
    void testSpawnRequiresTask() {
        LLMProvider mockProvider = (messages, tools) ->
            new LLMProvider.LLMResponse("OK", List.of(), "end_turn");

        ToolRegistry registry = new ToolRegistry();
        SpawnTool spawn = new SpawnTool(mockProvider, registry);

        Map<String, Object> args = Map.of();
        ToolResult result = spawn.execute(args);

        assertFalse(result.isSuccess());
        assertTrue(result.content().contains("task is required"));

        spawn.shutdown();
    }
}
