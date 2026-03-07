package com.jclaw.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemoryCaptureServiceTest {

    @Test
    void captureWritesStructuredItemAndDedupes(@TempDir java.nio.file.Path tempDir) throws Exception {
        StructuredMemoryStore store = new StructuredMemoryStore(tempDir.toString());
        MemoryCaptureService captureService = new MemoryCaptureService(store);

        captureService.capture("project", "Remember to rotate gateway token", 0.8, List.of("security"));
        captureService.capture("project", "Remember to rotate gateway token", 0.8, List.of("security"));

        assertEquals(1, store.topItems(10).size());
        assertEquals("Remember to rotate gateway token", store.topItems(10).getFirst().content());
    }

    @Test
    void captureFromConversationStoresPreferences(@TempDir java.nio.file.Path tempDir) throws Exception {
        StructuredMemoryStore store = new StructuredMemoryStore(tempDir.toString());
        MemoryCaptureService captureService = new MemoryCaptureService(store);

        boolean captured = captureService.captureFromConversation(
            "Remember that I prefer concise responses.",
            "Noted."
        );

        assertTrue(captured);
        assertEquals(1, store.topItems(10).size());
        assertEquals("preferences", store.topItems(10).getFirst().category());
    }

    @Test
    void captureFromConversationIgnoresTransientUseInstructions(@TempDir java.nio.file.Path tempDir) throws Exception {
        StructuredMemoryStore store = new StructuredMemoryStore(tempDir.toString());
        MemoryCaptureService captureService = new MemoryCaptureService(store);

        boolean captured = captureService.captureFromConversation(
            "Use git status before making changes.",
            "I will."
        );

        assertFalse(captured);
        assertEquals(0, store.topItems(10).size());
    }

    @Test
    void captureFromConversationStoresCandidateSeparately(@TempDir java.nio.file.Path tempDir) throws Exception {
        StructuredMemoryStore store = new StructuredMemoryStore(tempDir.toString());
        MemoryCaptureService captureService = new MemoryCaptureService(store);

        boolean captured = captureService.captureFromConversation(
            "We usually put gateway docs under docs/gateway.",
            "I will keep that in mind.",
            "session-a"
        );

        CandidateMemoryStore candidateStore = new CandidateMemoryStore(tempDir.toString());
        assertTrue(captured);
        assertEquals(0, store.topItems(10).size());
        assertEquals(1, candidateStore.list(10).size());
        assertEquals("session-a", candidateStore.list(10).getFirst().sourceSession());
        assertEquals("project_habit", candidateStore.list(10).getFirst().reason());
    }

    @Test
    void repeatedCandidatePromotesToDurable(@TempDir java.nio.file.Path tempDir) throws Exception {
        StructuredMemoryStore store = new StructuredMemoryStore(tempDir.toString());
        MemoryCaptureService captureService = new MemoryCaptureService(store);

        captureService.captureFromConversation(
            "We usually put gateway docs under docs/gateway.",
            "I will keep that in mind.",
            "session-a"
        );
        captureService.captureFromConversation(
            "We usually put gateway docs under docs/gateway.",
            "Still noted.",
            "session-b"
        );

        CandidateMemoryStore candidateStore = new CandidateMemoryStore(tempDir.toString());
        assertEquals(1, store.topItems(10).size());
        assertEquals("project", store.topItems(10).getFirst().category());
        assertEquals(0, candidateStore.list(10).size());
    }

    @Test
    void explicitDurableContradictionReplacesOlderPreference(@TempDir java.nio.file.Path tempDir) throws Exception {
        StructuredMemoryStore store = new StructuredMemoryStore(tempDir.toString());
        MemoryCaptureService captureService = new MemoryCaptureService(store);

        captureService.captureFromConversation(
            "Remember that I prefer concise responses.",
            "Noted.",
            "session-a"
        );
        captureService.captureFromConversation(
            "Remember that I prefer detailed responses.",
            "Updated.",
            "session-b"
        );

        assertEquals(1, store.topItems(10).size());
        assertTrue(store.topItems(10).getFirst().content().contains("detailed responses"));
        assertFalse(store.topItems(10).getFirst().content().contains("concise responses"));
    }

    @Test
    void captureDedupesExistingDurableItemOutsideTopItemsWindow(@TempDir java.nio.file.Path tempDir) throws Exception {
        StructuredMemoryStore store = new StructuredMemoryStore(tempDir.toString());
        MemoryCaptureService captureService = new MemoryCaptureService(store);

        captureService.capture("project", "Remember to rotate gateway token", 0.01, List.of("security"));
        for (int i = 0; i < 1005; i++) {
            captureService.capture("project", "Filler item " + i, 1.0 + i, List.of("filler"));
        }

        captureService.capture("project", "Remember to rotate gateway token", 0.8, List.of("security"));

        long matches = store.itemsByCategory("project").stream()
            .filter(item -> item.content().equals("Remember to rotate gateway token"))
            .count();
        assertEquals(1, matches);
    }

    @Test
    void contradictionReplacementFindsOlderDurableItemOutsideTopItemsWindow(@TempDir java.nio.file.Path tempDir) throws Exception {
        StructuredMemoryStore store = new StructuredMemoryStore(tempDir.toString());
        MemoryCaptureService captureService = new MemoryCaptureService(store);

        captureService.capture("preferences", "Remember that I prefer concise responses.", 0.01, List.of("preference"));
        for (int i = 0; i < 1005; i++) {
            captureService.capture("project", "Filler item " + i, 1.0 + i, List.of("filler"));
        }

        captureService.captureFromConversation(
            "Remember that I prefer detailed responses.",
            "Updated.",
            "session-b"
        );

        List<StructuredMemoryItem> preferences = store.itemsByCategory("preferences");
        assertEquals(1, preferences.size());
        assertTrue(preferences.getFirst().content().contains("detailed responses"));
    }
}
