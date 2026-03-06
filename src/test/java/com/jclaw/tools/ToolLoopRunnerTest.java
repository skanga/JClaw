package com.jclaw.tools;

import com.jclaw.providers.LLMProvider;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.util.AuditLogger;
import com.jclaw.util.JsonMappers;
import org.junit.jupiter.api.Test;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ToolLoopRunnerTest {
    private static final ObjectMapper MAPPER = JsonMappers.json();

    @Test
    void returnsProviderTextWhenNoToolCalls() {
        ToolRegistry registry = new ToolRegistry();
        LLMProvider provider = (messages, tools) ->
            new LLMProvider.LLMResponse("completed", List.of(), "end_turn");

        ToolLoopRunner.Result result = ToolLoopRunner.run(
            provider,
            registry,
            List.of(new Message("user", "hello")),
            3,
            "telegram",
            "chat-a"
        );

        assertEquals("completed", result.content());
        assertEquals(1, result.iterations());
    }

    @Test
    void providerErrorStopReasonRaisesRuntimeException() {
        ToolRegistry registry = new ToolRegistry();
        LLMProvider provider = (messages, tools) ->
            new LLMProvider.LLMResponse("provider failed", List.of(), "error");

        RuntimeException ex = assertThrows(RuntimeException.class, () ->
            ToolLoopRunner.run(
                provider,
                registry,
                List.of(new Message("user", "hello")),
                3,
                "telegram",
                "chat-a"
            )
        );

        assertEquals("provider failed", ex.getMessage());
    }

    @Test
    void missingToolReturnsToolErrorToLoop() {
        AtomicInteger calls = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        LLMProvider provider = (messages, tools) -> {
            if (calls.getAndIncrement() == 0) {
                return new LLMProvider.LLMResponse(
                    "call missing tool",
                    List.of(new LLMProvider.ToolCall("call-id", "missing", Map.of("payload", "test"))),
                    "tool_calls"
                );
            }
            return new LLMProvider.LLMResponse("after tool", List.of(), "end_turn");
        };

        ToolLoopRunner.Result result = ToolLoopRunner.run(
            provider,
            registry,
            List.of(new Message("user", "start")),
            2,
            "discord",
            "chat-b"
        );

        assertEquals("after tool", result.content());
        assertEquals(2, result.iterations());
        assertEquals(2, calls.get());
    }

    @Test
    void toolExecutionFailureIsConvertedToErrorMessage() {
        ToolRegistry registry = new ToolRegistry();
        Tool failingTool = new Tool() {
            @Override
            public String name() {
                return "failing";
            }

            @Override
            public String description() {
                return "tool that always throws";
            }

            @Override
            public Map<String, Object> parameters() {
                return Map.of();
            }

            @Override
            public ToolResult execute(Map<String, Object> args) {
                throw new RuntimeException("explode");
            }
        };
        registry.register(failingTool);

        AtomicInteger calls = new AtomicInteger();
        LLMProvider provider = (messages, tools) -> {
            if (calls.getAndIncrement() == 0) {
                return new LLMProvider.LLMResponse(
                    "needs failing tool",
                    List.of(new LLMProvider.ToolCall("call-id", "failing", Map.of("arg", "value"))),
                    "tool_calls"
                );
            }
            return new LLMProvider.LLMResponse("recovered", List.of(), "end_turn");
        };

        ToolLoopRunner.Result result = ToolLoopRunner.run(
            provider,
            registry,
            List.of(new Message("user", "start")),
            2,
            "telegram",
            "chat-c"
        );

        assertEquals("recovered", result.content());
        assertEquals(2, result.iterations());
        assertEquals(2, calls.get());
    }

    @Test
    void maxIterationsFallbackWhenNoFinalResponse() {
        ToolRegistry registry = new ToolRegistry();
        Tool looping = new Tool() {
            @Override
            public String name() {
                return "loop";
            }

            @Override
            public String description() {
                return "always returns empty";
            }

            @Override
            public Map<String, Object> parameters() {
                return Map.of();
            }

            @Override
            public ToolResult execute(Map<String, Object> args) {
                return ToolResult.success("looped");
            }
        };
        registry.register(looping);

        LLMProvider provider = (messages, tools) ->
            new LLMProvider.LLMResponse(
                "need more context",
                List.of(new LLMProvider.ToolCall("tool-1", "loop", Map.of())),
                "tool_calls"
            );

        ToolLoopRunner.Result result = ToolLoopRunner.run(
            provider,
            registry,
            List.of(new Message("user", "start")),
            2,
            "telegram",
            "chat-d"
        );

        assertEquals("Subagent reached max iterations without final response.", result.content());
        assertEquals(2, result.iterations());
    }

    @Test
    void cancellationStopsIterationImmediately() {
        ToolRegistry registry = new ToolRegistry();
        ExecutionContext context = ExecutionContext.cancellable();
        context.cancel("manual cancel");

        LLMProvider provider = (messages, tools) ->
            new LLMProvider.LLMResponse("should not run", List.of(), "end_turn");

        assertThrows(CancellationException.class, () ->
            ToolLoopRunner.run(
                provider,
                registry,
                List.of(new Message("user", "cancelled")),
                1,
                "cli",
                "direct",
                context
            )
        );
    }

    @Test
    void toolLoopRunnerWritesAuditEntryPerToolCall(@TempDir Path tempDir) throws Exception {
        Path auditFile = tempDir.resolve(".jclaw/tool-audit.jsonl");
        ToolRegistry registry = new ToolRegistry(new AuditLogger(auditFile, 120));
        AtomicInteger calls = new AtomicInteger();
        registry.register(new Tool() {
            @Override
            public String name() {
                return "audit_loop_tool";
            }

            @Override
            public String description() {
                return "tool used to validate audit trail";
            }

            @Override
            public Map<String, Object> parameters() {
                return Map.of("type", "object");
            }

            @Override
            public ToolResult execute(Map<String, Object> args) {
                calls.incrementAndGet();
                return ToolResult.success("ok " + calls.get());
            }
        });

        LLMProvider provider = new LLMProvider() {
            private int step = 0;

            @Override
            public LLMResponse generate(List<Message> messages, List<Tool> tools) {
                step++;
                if (step <= 2) {
                    return new LLMResponse(
                        "continue",
                        List.of(new LLMProvider.ToolCall("call-" + step, "audit_loop_tool", Map.of())),
                        "tool_calls"
                    );
                }
                return new LLMResponse("done", List.of(), "end_turn");
            }
        };

        ToolLoopRunner.Result result = ToolLoopRunner.run(
            provider,
            registry,
            List.of(new Message("user", "start")),
            3,
            "telegram",
            "chat-a"
        );

        assertEquals("done", result.content());
        assertEquals(2, calls.get());
        List<String> lines = Files.readAllLines(auditFile);
        assertEquals(2, lines.size());

        JsonNode first = MAPPER.readTree(lines.get(0));
        JsonNode second = MAPPER.readTree(lines.get(1));

        assertEquals("telegram:chat-a", first.path("session_key").asText());
        assertEquals("audit_loop_tool", first.path("tool").asText());
        assertEquals("call-1", first.path("call_id").asText());
        assertTrue(first.path("duration_ms").asLong() >= 0);
        assertTrue(first.path("success").asBoolean());
        assertTrue(first.path("error").isNull());
        assertTrue(first.has("timestamp"));

        assertEquals("telegram:chat-a", second.path("session_key").asText());
        assertEquals("call-2", second.path("call_id").asText());
    }
}

