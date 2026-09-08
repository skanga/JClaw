package com.jclaw.security;

import java.util.EnumMap;
import java.util.Locale;

/** Request-owned ledger shared by child tasks; never indexed by a routing/session key. */
public final class ActionBudget {
    private int total;
    private final EnumMap<ActionType, Integer> counts = new EnumMap<>(ActionType.class);

    public synchronized String reserve(ActionType type, ActionPolicy.BudgetPolicy policy) {
        // Attempts count, including denied attempts; total/type reservations are atomic.
        total++;
        int count = counts.merge(type, 1, Integer::sum);
        if (total > policy.maxActionsPerSession()) return "request action budget exceeded";
        String key = type.name().toLowerCase(Locale.ROOT);
        Integer max = policy.maxActionsPerType().get(key);
        return max != null && count > max ? key + " budget exceeded" : null;
    }
}
