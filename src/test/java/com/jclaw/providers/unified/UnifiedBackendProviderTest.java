package com.jclaw.providers.unified;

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

class UnifiedBackendProviderTest {
    @Test
    void registersBackendExecutorShutdownHook() throws Exception {
        Thread shutdownHook = UnifiedBackendProvider.shutdownHookForTesting();
        assertEquals("jclaw-unified-backend-executor-shutdown", shutdownHook.getName());
        UnifiedBackendProvider provider = new UnifiedBackendProvider(
            (request, context) -> new UnifiedProviderResponse("ok", List.of(), "end_turn"),
            "gpt-4o-mini",
            Map.of()
        );
        assertTrue(UnifiedBackendProvider.activeInstancesForTesting().contains(provider));
        assertTrue(Runtime.getRuntime().removeShutdownHook(shutdownHook), "shutdown hook should be registered");
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        UnifiedBackendProvider.shutdownExecutor();
        assertFalse(UnifiedBackendProvider.activeInstancesForTesting().contains(provider));
    }

    @Test
    void generateNormalizesRequestInvokesBackendAndMapsResponse() {
        CapturingBackend backend = new CapturingBackend(request -> new UnifiedProviderResponse(
            "Tool time",
            List.of(new UnifiedToolCall("call_1", "read_file", Map.of("path", "README.md"))),
            "tool_calls"
        ));
        UnifiedBackendProvider provider = new UnifiedBackendProvider(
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
        CapturingBackend backend = new CapturingBackend(request -> new UnifiedProviderResponse("ok", List.of(), "end_turn"));
        UnifiedBackendProvider provider = new UnifiedBackendProvider(backend, "gpt-4o-mini", Map.of());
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
        CapturingBackend backend = new CapturingBackend(request -> {
            Thread.sleep(5_000);
            return new UnifiedProviderResponse("late", List.of(), "end_turn");
        });
        UnifiedBackendProvider provider = new UnifiedBackendProvider(backend, "gpt-4o-mini", Map.of());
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
        CapturingBackend backend = new CapturingBackend(request -> {
            throw new IllegalStateException("backend exploded");
        });
        UnifiedBackendProvider provider = new UnifiedBackendProvider(backend, "gpt-4o-mini", Map.of());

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
        UnifiedProviderResponse invoke(UnifiedProviderRequest request) throws Exception;
    }

    private static final class CapturingBackend implements UnifiedProviderBackend {
        private final BackendBehavior behavior;
        private final AtomicInteger invocationCount = new AtomicInteger();
        private volatile UnifiedProviderRequest lastRequest;

        private CapturingBackend(BackendBehavior behavior) {
            this.behavior = behavior;
        }

        @Override
        public UnifiedProviderResponse generate(UnifiedProviderRequest request, ExecutionContext context) throws Exception {
            invocationCount.incrementAndGet();
            lastRequest = request;
            return behavior.invoke(request);
        }
    }

}
