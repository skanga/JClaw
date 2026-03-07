package com.jclaw.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.time.Instant;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CandidateMemoryStoreTest {

    @Test
    void storesAndListsCandidateMemory(@TempDir Path tempDir) throws Exception {
        CandidateMemoryStore store = new CandidateMemoryStore(tempDir.toString());
        store.put(new CandidateMemoryItem(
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
            List.of("project")
        ));

        List<CandidateMemoryItem> items = store.list(10);
        assertEquals(1, items.size());
        assertEquals("session-a", items.getFirst().sourceSession());
        assertEquals("project_habit", items.getFirst().reason());
    }

    @Test
    void removeExpiredDeletesOnlyExpiredCandidates(@TempDir Path tempDir) throws Exception {
        CandidateMemoryStore store = new CandidateMemoryStore(tempDir.toString());
        store.put(new CandidateMemoryItem(
            "expired",
            "project",
            "Old candidate",
            0.65,
            "project_habit",
            "inferred",
            "session-a",
            "2026-03-06T00:00:00Z",
            "2026-03-06T00:00:00Z",
            "2026-03-07T00:00:00Z",
            List.of("project")
        ));
        store.put(new CandidateMemoryItem(
            "active",
            "project",
            "Fresh candidate",
            0.65,
            "project_habit",
            "inferred",
            "session-b",
            "2026-03-06T00:00:00Z",
            "2026-03-06T00:00:00Z",
            "2026-03-20T00:00:00Z",
            List.of("project")
        ));

        int removed = store.removeExpired(Instant.parse("2026-03-08T00:00:00Z"));

        assertEquals(1, removed);
        assertEquals(1, store.list(10).size());
        assertEquals("active", store.list(10).getFirst().id());
    }
}
