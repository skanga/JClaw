package com.jclaw.cli;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates startup and shutdown actions with idempotent, ordered shutdown.
 */
public final class StartupShutdownCoordinator {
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
                action = shutdownActions.pollLast();
            }
            if (action == null) {
                break;
            }
            try {
                action.run();
            } catch (Exception e) {
                System.err.printf("[%s] shutdown action failed: %s%n", label, e.getMessage());
            }
        }
    }
}
