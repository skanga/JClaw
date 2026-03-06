package com.jclaw.runtime;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Lightweight cooperative cancellation context. Contexts can be cancelled explicitly
 * and/or via deadline timeout.
 */
public final class ExecutionContext {
    private static final ExecutionContext NONE = new ExecutionContext(null, null, false);

    private final ExecutionContext parent;
    private final AtomicBoolean cancelled;
    private final AtomicReference<String> cancelReason;
    private final long deadlineNanoTime;
    private final boolean hasDeadline;

    private ExecutionContext(ExecutionContext parent, Long deadlineNanoTime, boolean createCancellationState) {
        this.parent = parent;
        this.deadlineNanoTime = deadlineNanoTime == null ? 0L : deadlineNanoTime;
        this.hasDeadline = deadlineNanoTime != null;
        this.cancelled = createCancellationState ? new AtomicBoolean(false) : null;
        this.cancelReason = createCancellationState ? new AtomicReference<>("") : null;
    }

    /**
     * Non-cancellable baseline context.
     */
    public static ExecutionContext none() {
        return NONE;
    }

    /**
     * Cancellable root context without deadline.
     */
    public static ExecutionContext cancellable() {
        return new ExecutionContext(null, null, true);
    }

    /**
     * Cancellable root context with timeout.
     */
    public static ExecutionContext withTimeout(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        long timeoutNanos = timeout.toNanos();
        if (timeoutNanos <= 0) {
            timeoutNanos = 1;
        }
        // Use the smallest positive timeout to avoid creating an immediate-expired deadline.
        long deadline = System.nanoTime() + timeoutNanos;
        return new ExecutionContext(null, deadline, true);
    }

    /**
     * Create cancellable child context inheriting cancellation and deadline semantics.
     */
    public ExecutionContext child() {
        Long inheritedDeadline = effectiveDeadlineNanoTime();
        return new ExecutionContext(this, inheritedDeadline, true);
    }

    /**
     * Create cancellable child context with additional timeout.
     */
    public ExecutionContext childWithTimeout(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        long timeoutNanos = timeout.toNanos();
        if (timeoutNanos <= 0) {
            timeoutNanos = 1;
        }
        long localDeadline = System.nanoTime() + timeoutNanos;
        Long inherited = effectiveDeadlineNanoTime();
        long selectedDeadline = inherited == null ? localDeadline : Math.min(inherited, localDeadline);
        return new ExecutionContext(this, selectedDeadline, true);
    }

    /**
     * Cancel this context with a reason.
     */
    public void cancel(String reason) {
        if (cancelled == null) {
            return;
        }
        if (cancelled.compareAndSet(false, true)) {
            cancelReason.set(reason == null ? "" : reason);
        }
    }

    /**
     * Cancel this context with a default reason.
     */
    public void cancel() {
        cancel("cancelled");
    }

    public boolean isCancelled() {
        if (Thread.currentThread().isInterrupted()) {
            return true;
        }
        if (cancelled != null && cancelled.get()) {
            return true;
        }
        // Deadline expiry and parent cancellation are also honored, enabling hierarchical
        // cancellation behavior without requiring every component to propagate signals manually.
        if (hasDeadline && System.nanoTime() >= deadlineNanoTime) {
            return true;
        }
        return parent != null && parent.isCancelled();
    }

    public String cancellationReason() {
        if (Thread.currentThread().isInterrupted()) {
            return "thread interrupted";
        }
        if (cancelled != null && cancelled.get()) {
            String localReason = cancelReason.get();
            return localReason == null || localReason.isBlank() ? "cancelled" : localReason;
        }
        if (hasDeadline && System.nanoTime() >= deadlineNanoTime) {
            return "deadline exceeded";
        }
        if (parent != null && parent.isCancelled()) {
            return parent.cancellationReason();
        }
        return "";
    }

    public long remainingMillis() {
        Long deadline = effectiveDeadlineNanoTime();
        if (deadline == null) {
            return Long.MAX_VALUE;
        }
        long remainingNanos = deadline - System.nanoTime();
        if (remainingNanos <= 0) {
            return 0;
        }
        return remainingNanos / 1_000_000L;
    }

    public void throwIfCancelled() {
        if (isCancelled()) {
            String reason = cancellationReason();
            if (reason == null || reason.isBlank()) {
                reason = "cancelled";
            }
            throw new CancellationException(reason);
        }
    }

    private Long effectiveDeadlineNanoTime() {
        Long local = hasDeadline ? deadlineNanoTime : null;
        if (parent == null) {
            return local;
        }
        Long inherited = parent.effectiveDeadlineNanoTime();
        if (local == null) {
            return inherited;
        }
        if (inherited == null) {
            return local;
        }
        return Math.min(local, inherited);
    }
}
