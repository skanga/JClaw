package com.jclaw.cli;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Coordinates startup and shutdown actions with idempotent, ordered shutdown.
 */
public final class StartupShutdownCoordinator {
    private static final Logger log = LoggerFactory.getLogger(StartupShutdownCoordinator.class);
    private static final Duration SHUTDOWN_ACTION_TIMEOUT = Duration.ofSeconds(10);

    private final String label;
    private final Deque<Runnable> shutdownActions;
    private final AtomicBoolean shuttingDown;

    public StartupShutdownCoordinator(String label) {
        this.label = label == null || label.isBlank() ? "service" : label;
        this.shutdownActions = new ArrayDeque<>();
        this.shuttingDown = new AtomicBoolean();
    }

    public void register(Runnable shutdownAction) {
        if (shutdownAction == null) {
            return;
        }
        synchronized (shutdownActions) {
            // Register in a stack discipline; later-registered resources are torn down first.
            shutdownActions.addLast(shutdownAction);
        }
    }

    public void shutdown() {
        if (!shuttingDown.compareAndSet(false, true)) {
            return;
        }

        while (true) {
            Runnable action;
            synchronized (shutdownActions) {
                // LIFO shutdown prevents parent resources from being closed before children.
                action = shutdownActions.pollLast();
            }
            if (action == null) {
                break;
            }
            runWithTimeout(action);
        }
    }

    private void runWithTimeout(Runnable action) {
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> future = executor.submit(action);
            try {
                future.get(SHUTDOWN_ACTION_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                future.cancel(true);
                log.warn("[{}] shutdown action timed out after {}s; continuing shutdown", label, SHUTDOWN_ACTION_TIMEOUT.toSeconds());
            } catch (ExecutionException e) {
                log.warn("[{}] shutdown action failed", label, e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("[{}] shutdown action interrupted", label);
            }
        }
    }
}
