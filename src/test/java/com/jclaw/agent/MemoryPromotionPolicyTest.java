package com.jclaw.agent;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemoryPromotionPolicyTest {

    @Test
    void promotesWhenCandidateSeenTwice() {
        MemoryPromotionPolicy policy = new MemoryPromotionPolicy(2);
        CandidateMemoryItem item = new CandidateMemoryItem(
            "gateway-docs",
            "project",
            "We usually put gateway docs under docs/gateway.",
            0.65,
            "project_habit",
            "inferred",
            "session-a",
            "2026-03-06T00:00:00Z",
            "2026-03-06T00:00:00Z",
            "2026-03-20T00:00:00Z",
            2,
            java.util.List.of("project")
        );

        assertTrue(policy.shouldPromote(item));
    }

    @Test
    void doesNotPromoteOneOffCandidate() {
        MemoryPromotionPolicy policy = new MemoryPromotionPolicy(2);
        CandidateMemoryItem item = new CandidateMemoryItem(
            "gateway-docs",
            "project",
            "We usually put gateway docs under docs/gateway.",
            0.65,
            "project_habit",
            "inferred",
            "session-a",
            "2026-03-06T00:00:00Z",
            "2026-03-06T00:00:00Z",
            "2026-03-20T00:00:00Z",
            1,
            java.util.List.of("project")
        );

        assertFalse(policy.shouldPromote(item));
    }

    @Test
    void identifiesResponseStylePreferenceConflict() {
        MemoryPromotionPolicy policy = new MemoryPromotionPolicy(2);
        List<StructuredMemoryItem> existing = List.of(
            new StructuredMemoryItem(
                "pref-concise",
                "preferences",
                "Remember that I prefer concise responses.",
                0.9,
                List.of("preferences")
            )
        );

        List<String> conflicts = policy.findConflictingDurableIds(
            existing,
            "preferences",
            "Remember that I prefer detailed responses."
        );

        assertEquals(List.of("pref-concise"), conflicts);
    }
}
