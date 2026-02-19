package com.jclaw.providers.unified;

import com.jclaw.providers.LLMProvider;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class UnifiedBackendProvider implements LLMProvider {
    private static final Set<UnifiedBackendProvider> ACTIVE_INSTANCES = ConcurrentHashMap.newKeySet();
    private static final Thread BACKEND_EXECUTOR_SHUTDOWN_HOOK = new Thread(
        UnifiedBackendProvider::shutdownExecutor,
        "jclaw-unified-backend-executor-shutdown"
    );
    private static final long EXECUTOR_SHUTDOWN_TIMEOUT_SECONDS = 5L;

    static {
        Runtime.getRuntime().addShutdownHook(BACKEND_EXECUTOR_SHUTDOWN_HOOK);
    }

    private final UnifiedProviderBackend backend;
    private final String model;
    private final Map<String, Object> options;
    private final ExecutorService backendExecutor;
    private final AtomicBoolean shutdown = new AtomicBoolean();

    public UnifiedBackendProvider(UnifiedProviderBackend backend, String model, Map<String, Object> options) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.model = model == null ? "" : model;
        this.options = options == null ? Map.of() : Map.copyOf(options);
        this.backendExecutor = createBackendExecutor();
        ACTIVE_INSTANCES.add(this);
    }

    @Override
    public LLMResponse generate(List<Message> messages, List<Tool> tools) {
        return generate(messages, tools, ExecutionContext.none());
    }

    @Override
    public LLMResponse generate(List<Message> messages, List<Tool> tools, ExecutionContext context) {
        ExecutionContext effectiveContext = context == null ? ExecutionContext.none() : context;

        try {
            effectiveContext.throwIfCancelled();
            UnifiedProviderRequest request = toRequest(messages, tools);
            Future<UnifiedProviderResponse> callFuture = backendExecutor.submit(
                () -> backend.generate(request, effectiveContext)
            );
            UnifiedProviderResponse response = waitForResponse(callFuture, effectiveContext);
            return toLLMResponse(response);
        } catch (CancellationException e) {
            String detail = detailMessage(e, "request cancelled");
            return new LLMResponse("Error: request cancelled: " + detail, List.of(), "error");
        } catch (Exception e) {
            String detail = detailMessage(e, e.getClass().getSimpleName());
            return new LLMResponse("Error: " + detail, List.of(), "error");
        }
    }

    private UnifiedProviderRequest toRequest(List<Message> messages, List<Tool> tools) {
        return new UnifiedProviderRequest(
            MessageToolMapper.toRequestMessages(messages),
            MessageToolMapper.toRequestTools(tools),
            model,
            options
        );
    }

    private static LLMResponse toLLMResponse(UnifiedProviderResponse response) {
        if (response == null) {
            return new LLMResponse("", List.of(), "end_turn");
        }

        List<ToolCall> toolCalls = MessageToolMapper.toProviderToolCalls(response.toolCalls());
        String stopReason = StopReasonMapper.normalize(response.stopReason(), response.toolCalls());
        return new LLMResponse(response.content(), toolCalls, stopReason, response.usage());
    }

    private static UnifiedProviderResponse waitForResponse(Future<UnifiedProviderResponse> callFuture, ExecutionContext context) {
        while (true) {
            context.throwIfCancelled();
            long remainingMs = context.remainingMillis();
            long waitMs = remainingMs == Long.MAX_VALUE ? 200L : Math.max(1L, Math.min(200L, remainingMs));

            try {
                return callFuture.get(waitMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
                if (context.isCancelled()) {
                    callFuture.cancel(true);
                    throw new CancellationException(context.cancellationReason());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                callFuture.cancel(true);
                throw new CancellationException("thread interrupted");
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException runtimeException) {
                    throw runtimeException;
                }
                throw new RuntimeException(cause);
            }
        }
    }

    private static String detailMessage(Exception e, String fallback) {
        String detail = e.getMessage();
        if (detail == null || detail.isBlank()) {
            return fallback;
        }
        return detail;
    }

    public static void shutdownExecutor() {
        shutdownAllExecutors();
    }

    static Thread shutdownHookForTesting() {
        return BACKEND_EXECUTOR_SHUTDOWN_HOOK;
    }

    static Set<UnifiedBackendProvider> activeInstancesForTesting() {
        return Set.copyOf(ACTIVE_INSTANCES);
    }

    private static void shutdownAllExecutors() {
        for (UnifiedBackendProvider provider : Set.copyOf(ACTIVE_INSTANCES)) {
            provider.shutdownInternal();
        }
        ACTIVE_INSTANCES.clear();
    }

    private void shutdownInternal() {
        if (!shutdown.compareAndSet(false, true)) {
            return;
        }

        ACTIVE_INSTANCES.remove(this);
        backendExecutor.shutdown();
        try {
            if (!backendExecutor.awaitTermination(EXECUTOR_SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                backendExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            backendExecutor.shutdownNow();
        }
    }

    private static ExecutorService createBackendExecutor() {
        AtomicInteger threadCounter = new AtomicInteger(1);
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "jclaw-unified-backend-" + threadCounter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
        return Executors.newCachedThreadPool(threadFactory);
    }
}
