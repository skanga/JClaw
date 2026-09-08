package com.jclaw.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ReviewMemoryRegressionTest {
    @TempDir Path root;

    @Test void differentCandidateSuffixesCannotPromoteEachOther() throws Exception {
        var durable = new StructuredMemoryStore(root.toString());
        var capture = new MemoryCaptureService(durable);
        String prefix = "We usually " + "a".repeat(90);
        capture.captureFromConversation(prefix + " first", "noted", "one");
        capture.captureFromConversation(prefix + " second", "noted", "two");
        var candidates = new CandidateMemoryStore(root.toString());
        assertEquals(2, candidates.list(10).size());
        assertTrue(durable.topItems(10).isEmpty());
        capture.captureFromConversation(prefix + " first", "noted", "three");
        assertEquals(prefix + " first", durable.topItems(10).getFirst().content());
        assertEquals(prefix + " second", candidates.list(10).getFirst().content());
    }

    @Test void candidateCreationAndRefreshUseInjectedClock() throws Exception {
        var store = new StructuredMemoryStore(root.toString());
        Clock first = Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), ZoneOffset.UTC);
        Clock second = Clock.offset(first, Duration.ofDays(1));
        String content = "We usually put documentation under docs.";
        new MemoryCaptureService(store,root.toString(),new MemoryClassifier(),new MemoryPromotionPolicy(3),first)
            .captureFromConversation(content,"noted","one");
        new MemoryCaptureService(store,root.toString(),new MemoryClassifier(),new MemoryPromotionPolicy(3),second)
            .captureFromConversation(content,"noted","two");
        var item = new CandidateMemoryStore(root.toString()).list(10).getFirst();
        assertEquals(first.instant().toString(),item.createdAt());
        assertEquals(second.instant().toString(),item.lastSeenAt());
        assertEquals(second.instant().plus(Duration.ofDays(14)).toString(),item.expiresAt());
        assertEquals(2,item.promotionCount());
    }

    @Test void occupiedHashIdWithDifferentContentIsNotTreatedAsDuplicate() throws Exception {
        var store = new StructuredMemoryStore(root.toString());
        var capture = new MemoryCaptureService(store);
        capture.capture("general","original",0.9,List.of());
        String id = store.topItems(1).getFirst().id();
        store.put(new StructuredMemoryItem(id,"general","different",0.9,List.of()));
        assertThrows(java.io.IOException.class, () -> capture.capture("general","original",0.9,List.of()));
        assertEquals("different",store.findById(id).content());
    }

    @Test void concurrentCapturesAcrossServicesDoNotDuplicateIdentity() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> tasks = new ArrayList<>();
            for (int i=0;i<20;i++) tasks.add(pool.submit(() -> {
                new MemoryCaptureService(new StructuredMemoryStore(root.toString())).capture("general","Same fact",0.9,List.of());
                return null;
            }));
            for (var task : tasks) task.get(10,TimeUnit.SECONDS);
        }
        var items = new StructuredMemoryStore(root.toString()).topItems(10);
        assertEquals(1,items.size());
        assertTrue(items.getFirst().id().startsWith("v2-"));
    }
}
