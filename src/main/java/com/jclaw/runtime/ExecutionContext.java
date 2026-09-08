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
    private final com.jclaw.security.ActionBudget actionBudget;
    private final java.util.Set<String> capabilities;
    private final String activeSkill;

    private ExecutionContext(ExecutionContext parent, Long deadlineNanoTime, boolean createCancellationState) {
        this.parent = parent;
        this.deadlineNanoTime = deadlineNanoTime == null ? 0L : deadlineNanoTime;
        this.hasDeadline = deadlineNanoTime != null;
        this.cancelled = createCancellationState ? new AtomicBoolean(false) : null;
        this.cancelReason = createCancellationState ? new AtomicReference<>("") : null;
        this.actionBudget = parent == null ? null : parent.actionBudget;
        this.capabilities = parent == null ? null : parent.capabilities;
        this.activeSkill = parent == null ? null : parent.activeSkill;
    }

    private ExecutionContext(ExecutionContext parent, com.jclaw.security.ActionBudget budget,
                             java.util.Set<String> capabilities, String skill) {
        this.parent = parent;
        this.cancelled = null;
        this.cancelReason = null;
        this.deadlineNanoTime = 0;
        this.hasDeadline = false;
        this.actionBudget = budget;
        this.capabilities = capabilities == null ? null : java.util.Set.copyOf(capabilities);
        this.activeSkill = skill;
    }

    /** Start a new root request while preserving the caller's cancellation/deadline. */
    public ExecutionContext request() {
        return new ExecutionContext(this, new com.jclaw.security.ActionBudget(), capabilities, activeSkill);
    }

    public ExecutionContext ensureRequest() {
        return actionBudget == null ? request() : this;
    }

    /** Narrow a per-call scope; child tasks inherit this immutable ceiling. */
    public ExecutionContext withCapabilities(java.util.Set<String> requested, String skill) {
        java.util.Set<String> effective = requested;
        if (capabilities != null) {
            effective = new java.util.HashSet<>(capabilities);
            if (requested != null) effective.retainAll(requested);
        }
        return new ExecutionContext(this, actionBudget, effective, skill == null ? activeSkill : skill);
    }

    public com.jclaw.security.ActionBudget actionBudget() { return actionBudget; }
    public java.util.Set<String> capabilities() { return capabilities; }
    public String activeSkill() { return activeSkill; }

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
