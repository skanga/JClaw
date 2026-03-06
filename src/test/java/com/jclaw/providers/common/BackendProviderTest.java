package com.jclaw.providers.common;

import com.jclaw.providers.LLMProvider;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import com.jclaw.tools.ToolResult;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class BackendProviderTest {
    @Test
    void registersBackendExecutorShutdownHook() throws Exception {
        Thread shutdownHook = BackendProvider.shutdownHookForTesting();
        assertEquals("jclaw-common-backend-executor-shutdown", shutdownHook.getName());
        BackendProvider provider = new BackendProvider(
            (request, context) -> new ProviderResponse("ok", List.of(), "end_turn"),
            "gpt-4o-mini",
            Map.of()
        );
        assertTrue(BackendProvider.activeInstancesForTesting().contains(provider));
        assertTrue(Runtime.getRuntime().removeShutdownHook(shutdownHook), "shutdown hook should be registered");
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        BackendProvider.shutdownExecutor();
        assertFalse(BackendProvider.activeInstancesForTesting().contains(provider));
    }

    @Test
    void generateNormalizesRequestInvokesBackendAndMapsResponse() {
        CapturingBackendGenerator backend = new CapturingBackendGenerator(request -> new ProviderResponse(
            "Tool time",
            List.of(new ToolCall("call_1", "read_file", Map.of("path", "README.md"))),
            "tool_calls"
        ));
        BackendProvider provider = new BackendProvider(
            backend,
            "gpt-4o-mini",
            Map.of("max_tokens", 2048, "temperature", 0.1)
        );

        LLMProvider.LLMResponse response = provider.generate(
            List.of(
                new Message("system", "You are concise"),
                new Message("user", "Read README.md")
            ),
            List.of(readFileTool()),
            ExecutionContext.none()
        );

        assertEquals(1, backend.invocationCount.get());
        assertNotNull(backend.lastRequest);
        assertEquals("gpt-4o-mini", backend.lastRequest.model());
        assertEquals(2, backend.lastRequest.messages().size());
        assertEquals("system", backend.lastRequest.messages().getFirst().role());
        assertEquals(1, backend.lastRequest.tools().size());
        assertEquals("read_file", backend.lastRequest.tools().getFirst().name());

        assertEquals("Tool time", response.content());
        assertEquals("tool_calls", response.stopReason());
        assertEquals(1, response.toolCalls().size());
        assertEquals("read_file", response.toolCalls().getFirst().name());
        assertEquals("README.md", response.toolCalls().getFirst().arguments().get("path"));
    }

    @Test
    void generateReturnsDeterministicErrorWhenContextAlreadyCancelled() {
        CapturingBackendGenerator backend = new CapturingBackendGenerator(request -> new ProviderResponse("ok", List.of(), "end_turn"));
        BackendProvider provider = new BackendProvider(backend, "gpt-4o-mini", Map.of());
        ExecutionContext context = ExecutionContext.cancellable();
        context.cancel("pre-cancelled");

        LLMProvider.LLMResponse response = provider.generate(
            List.of(new Message("user", "hello")),
            List.of(),
            context
        );

        assertEquals(0, backend.invocationCount.get());
        assertEquals("error", response.stopReason());
        assertTrue(response.toolCalls().isEmpty());
        assertTrue(response.content().toLowerCase().contains("cancel"));
    }

    @Test
    void generateReturnsDeterministicErrorWhenCancelledDuringBackendCall() {
        CapturingBackendGenerator backend = new CapturingBackendGenerator(request -> {
            Thread.sleep(5_000);
            return new ProviderResponse("late", List.of(), "end_turn");
        });
        BackendProvider provider = new BackendProvider(backend, "gpt-4o-mini", Map.of());
        ExecutionContext context = ExecutionContext.withTimeout(Duration.ofMillis(30));

        long start = System.nanoTime();
        LLMProvider.LLMResponse response = provider.generate(
            List.of(new Message("user", "hello")),
            List.of(),
            context
        );
        long elapsedMs = Duration.ofNanos(System.nanoTime() - start).toMillis();

        assertEquals("error", response.stopReason());
        assertTrue(response.toolCalls().isEmpty());
        assertTrue(response.content().toLowerCase().contains("cancel"));
        assertTrue(elapsedMs < 1_500, "expected cancellation before backend sleep completed, elapsedMs=" + elapsedMs);
    }

    @Test
    void generateMapsBackendExceptionsToErrorResponse() {
        CapturingBackendGenerator backend = new CapturingBackendGenerator(request -> {
            throw new IllegalStateException("backend exploded");
        });
        BackendProvider provider = new BackendProvider(backend, "gpt-4o-mini", Map.of());

        LLMProvider.LLMResponse response = provider.generate(
            List.of(new Message("user", "hello")),
            List.of(),
            ExecutionContext.none()
        );

        assertEquals(1, backend.invocationCount.get());
        assertEquals("error", response.stopReason());
        assertTrue(response.toolCalls().isEmpty());
        assertTrue(response.content().contains("backend exploded"));
    }

    private static Tool readFileTool() {
        return new Tool() {
            @Override
            public String name() {
                return "read_file";
            }

            @Override
            public String description() {
                return "Read file contents";
            }

            @Override
            public Map<String, Object> parameters() {
                return Map.of(
                    "type", "object",
                    "properties", Map.of(
                        "path", Map.of("type", "string")
                    ),
                    "required", List.of("path")
                );
            }

            @Override
            public ToolResult execute(Map<String, Object> args) {
                return ToolResult.success("ok");
            }
        };
    }

    private interface BackendBehavior {
        ProviderResponse invoke(ProviderRequest request) throws Exception;
    }

    private static final class CapturingBackendGenerator implements BackendGenerator {
        private final BackendBehavior behavior;
        private final AtomicInteger invocationCount = new AtomicInteger();
        private volatile ProviderRequest lastRequest;

        private CapturingBackendGenerator(BackendBehavior behavior) {
            this.behavior = behavior;
        }

        @Override
        public ProviderResponse generate(ProviderRequest request, ExecutionContext context) throws Exception {
            invocationCount.incrementAndGet();
            lastRequest = request;
            return behavior.invoke(request);
        }
    }

}
