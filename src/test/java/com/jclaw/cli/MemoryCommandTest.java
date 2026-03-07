package com.jclaw.cli;

import com.jclaw.agent.CandidateMemoryItem;
import com.jclaw.agent.CandidateMemoryStore;
import com.jclaw.agent.StructuredMemoryItem;
import com.jclaw.agent.StructuredMemoryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemoryCommandTest {

    @Test
    void runCandidatesListsStoredCandidates(@TempDir Path tempDir) throws Exception {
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
            1,
            List.of("project")
        ));

        String output = capture(() -> MemoryCommand.run(new String[] {"memory", "candidates", tempDir.toString()}));
        assertTrue(output.contains("Candidate memories:"));
        assertTrue(output.contains("gateway-docs"));
    }

    @Test
    void runExplainShowsCandidateReason(@TempDir Path tempDir) throws Exception {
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
            1,
            List.of("project")
        ));

        String output = capture(() -> MemoryCommand.run(new String[] {"memory", "explain", "gateway-docs", tempDir.toString()}));
        assertTrue(output.contains("Candidate memory: gateway-docs"));
        assertTrue(output.contains("reason: project_habit"));
    }

    @Test
    void runForgetRemovesDurableMemory(@TempDir Path tempDir) throws Exception {
        StructuredMemoryStore store = new StructuredMemoryStore(tempDir.toString());
        store.put(new StructuredMemoryItem("pref-1", "preferences", "I prefer concise responses.", 0.85, List.of("preferences")));

        String output = capture(() -> MemoryCommand.run(new String[] {"memory", "forget", "pref-1", tempDir.toString()}));
        assertTrue(output.contains("Forgot durable memory: pref-1"));
        assertEquals(null, store.findById("pref-1"));
    }

    @Test
    void runCleanupRemovesExpiredCandidateMemories(@TempDir Path tempDir) throws Exception {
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

        String output = capture(() -> MemoryCommand.run(new String[] {"memory", "cleanup", tempDir.toString()}));

        assertTrue(output.contains("Removed expired candidate memories: 1"));
        assertEquals(0, store.list(10).size());
    }

    private String capture(CheckedRunnable runnable) throws Exception {
        PrintStream previous = System.out;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out));
            runnable.run();
        } finally {
            System.setOut(previous);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    @FunctionalInterface
    private interface CheckedRunnable {
        void run() throws Exception;
    }
}
