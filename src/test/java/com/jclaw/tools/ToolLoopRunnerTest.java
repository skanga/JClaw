package com.jclaw.tools;

import com.jclaw.providers.LLMProvider;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ToolLoopRunnerTest {

    @Test
    void testReturnsProviderTextWhenNoToolCalls() {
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
    void testProviderErrorStopReasonRaisesRuntimeException() {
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
    void testMissingToolReturnsToolErrorToLoop() {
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
    void testToolExecutionFailureIsConvertedToErrorMessage() {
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
    void testMaxIterationsFallbackWhenNoFinalResponse() {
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
    void testCancellationStopsIterationImmediately() {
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
}

