package com.jclaw.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructuredMemoryStoreTest {

    @Test
    void exposesWorkspacePath(@TempDir Path tempDir) {
        StructuredMemoryStore store = new StructuredMemoryStore(tempDir.toString());

        assertEquals(tempDir.toAbsolutePath().normalize().toString(), store.workspacePath());
    }

    @Test
    void storesAndRanksStructuredItems(@TempDir Path tempDir) throws Exception {
        StructuredMemoryStore store = new StructuredMemoryStore(tempDir.toString());
        store.put(new StructuredMemoryItem("item-1", "project", "Release checklist", 0.9, List.of("release", "ops")));
        store.put(new StructuredMemoryItem("item-2", "project", "Low salience note", 0.2, List.of("misc")));

        List<StructuredMemoryItem> ranked = store.topItems(5);

        assertEquals(2, ranked.size());
        assertEquals("item-1", ranked.getFirst().id());
        assertTrue(store.categorySummary("project").contains("Release checklist"));
    }
}
