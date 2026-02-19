package com.jclaw.tools;

import com.jclaw.providers.LLMProvider;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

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

        assertTrue(!result.isError());
        assertTrue(result.forLLM().contains("Spawned subagent"));
        assertTrue(result.forLLM().contains("test"));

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

        assertFalse(!result.isError());
        assertTrue(result.forLLM().contains("task is required"));

        spawn.shutdown();
    }

    @Test
    void testSpawnRejectsNonStringTask() {
        LLMProvider mockProvider = (messages, tools) ->
            new LLMProvider.LLMResponse("OK", List.of(), "end_turn");

        ToolRegistry registry = new ToolRegistry();
        SpawnTool spawn = new SpawnTool(mockProvider, registry);
        ToolResult result = spawn.execute(Map.of("task", Map.of("name", "test")));

        assertFalse(!result.isError());
        assertTrue(result.forLLM().contains("task is required"));

        spawn.shutdown();
    }

    @Test
    void testCompletionCallbackInvoked() throws Exception {
        LLMProvider mockProvider = (messages, tools) ->
            new LLMProvider.LLMResponse("Subagent done", List.of(), "end_turn");

        ToolRegistry registry = new ToolRegistry();
        SpawnTool spawn = new SpawnTool(mockProvider, registry);
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<ToolResult> completion = new AtomicReference<>();

        spawn.setCompletionCallback((task, result) -> {
            completion.set(result);
            latch.countDown();
        });

        ToolResult result = spawn.execute(Map.of("task", "Test task", "label", "t1"));
        assertTrue(result.async());

        assertTrue(latch.await(2, TimeUnit.SECONDS), "Expected async completion callback");
        assertNotNull(completion.get());
        assertFalse(completion.get().isError());
        assertTrue(completion.get().forUser().contains("completed"));

        spawn.shutdown();
    }

    @Test
    void testContextIsolationAcrossConcurrentSpawnCalls() throws Exception {
        LLMProvider mockProvider = (messages, tools) ->
            new LLMProvider.LLMResponse("done", List.of(), "end_turn");

        ToolRegistry registry = new ToolRegistry();
        SpawnTool spawn = new SpawnTool(mockProvider, registry);
        CountDownLatch threadBReady = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        AtomicReference<String> taskA = new AtomicReference<>();
        AtomicReference<String> taskB = new AtomicReference<>();
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            executor.submit(() -> {
                try {
                    spawn.setContext("telegram", "chat-a");
                    assertTrue(threadBReady.await(1, TimeUnit.SECONDS));
                    ToolResult result = spawn.execute(Map.of("task", "task-a"));
                    taskA.set((String) result.metadata().get("task_id"));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                } finally {
                    done.countDown();
                }
            });

            executor.submit(() -> {
                try {
                    spawn.setContext("discord", "chat-b");
                    threadBReady.countDown();
                    ToolResult result = spawn.execute(Map.of("task", "task-b"));
                    taskB.set((String) result.metadata().get("task_id"));
                } finally {
                    done.countDown();
                }
            });

            assertTrue(done.await(2, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }

        assertNotNull(taskA.get());
        assertNotNull(taskB.get());

        SpawnTool.SubagentTask subagentTaskA = spawn.getTask(taskA.get());
        SpawnTool.SubagentTask subagentTaskB = spawn.getTask(taskB.get());
        assertNotNull(subagentTaskA);
        assertNotNull(subagentTaskB);
        assertEquals("telegram", subagentTaskA.originChannel);
        assertEquals("chat-a", subagentTaskA.originChatId);
        assertEquals("discord", subagentTaskB.originChannel);
        assertEquals("chat-b", subagentTaskB.originChatId);

        spawn.shutdown();
    }

    @Test
    void testConcurrentSpawnTasksKeepMessageToolContextIsolated() throws Exception {
        LLMProvider provider = (messages, tools) -> {
            boolean hasToolResult = messages.stream().anyMatch(m -> "tool".equals(m.role()));
            if (hasToolResult) {
                return new LLMProvider.LLMResponse("done", List.of(), "end_turn");
            }

            String task = messages.stream()
                .filter(m -> "user".equals(m.role()))
                .map(m -> m.content() == null ? "" : m.content())
                .findFirst()
                .orElse("unknown");

            return new LLMProvider.LLMResponse(
                "sending notify",
                List.of(new LLMProvider.ToolCall(
                    "call-" + task,
                    "message",
                    Map.of("content", "notify-" + task)
                )),
                "tool_calls"
            );
        };

        ToolRegistry registry = new ToolRegistry();
        MessageTool messageTool = new MessageTool();
        registry.register(messageTool);

        SpawnTool spawn = new SpawnTool(provider, registry);
        ConcurrentHashMap<String, String> sentByContent = new ConcurrentHashMap<>();
        CountDownLatch sends = new CountDownLatch(2);
        spawn.setMessageSendCallback((channel, chatId, content) -> {
            sentByContent.put(content, channel + ":" + chatId);
            sends.countDown();
        });

        CountDownLatch threadBReady = new CountDownLatch(1);
        CountDownLatch executed = new CountDownLatch(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            executor.submit(() -> {
                try {
                    spawn.setContext("telegram", "chat-a");
                    assertTrue(threadBReady.await(1, TimeUnit.SECONDS));
                    ToolResult result = spawn.execute(Map.of("task", "task-a"));
                    assertTrue(result.async());
                } catch (Exception e) {
                    throw new RuntimeException(e);
                } finally {
                    executed.countDown();
                }
            });

            executor.submit(() -> {
                try {
                    spawn.setContext("discord", "chat-b");
                    threadBReady.countDown();
                    ToolResult result = spawn.execute(Map.of("task", "task-b"));
                    assertTrue(result.async());
                } finally {
                    executed.countDown();
                }
            });

            assertTrue(executed.await(2, TimeUnit.SECONDS));
            assertTrue(sends.await(3, TimeUnit.SECONDS), "Expected both subagent message sends");
        } finally {
            executor.shutdownNow();
            spawn.shutdown();
        }

        assertEquals("telegram:chat-a", sentByContent.get("notify-task-a"));
        assertEquals("discord:chat-b", sentByContent.get("notify-task-b"));
    }

    @Test
    void testSpawnTreatsProviderErrorAsFailure() throws Exception {
        LLMProvider provider = (messages, tools) ->
            new LLMProvider.LLMResponse("Error: provider unavailable", List.of(), "error");

        ToolRegistry registry = new ToolRegistry();
        SpawnTool spawn = new SpawnTool(provider, registry);
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<ToolResult> completion = new AtomicReference<>();
        AtomicReference<SpawnTool.SubagentTask> completedTask = new AtomicReference<>();

        try {
            spawn.setCompletionCallback((task, result) -> {
                completedTask.set(task);
                completion.set(result);
                latch.countDown();
            });

            ToolResult start = spawn.execute(Map.of("task", "failing-task"));
            assertTrue(start.async());

            assertTrue(latch.await(3, TimeUnit.SECONDS), "Expected spawn completion callback");
            assertNotNull(completion.get());
            assertTrue(completion.get().isError(), "Provider errors must surface as failed spawn tasks");
            assertNotNull(completedTask.get());
            assertEquals("failed", completedTask.get().status);
        } finally {
            spawn.shutdown();
        }
    }
}
