// src/test/java/com/jclaw/session/SessionManagerTest.java
package com.jclaw.session;

import com.jclaw.util.JsonMappers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.time.Duration;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Map;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class SessionManagerTest {
    @Test
    void createAndLoadSession(@TempDir Path tempDir) {
        SessionManager manager = new SessionManager(tempDir.toString());

        manager.addMessage("test-session", new Message("user", "Hello"));
        manager.addMessage("test-session", new Message("assistant", "Hi there"));

        List<Message> messages = manager.getMessages("test-session");
        assertEquals(2, messages.size());
        assertEquals("user", messages.get(0).role());
        assertEquals("Hello", messages.get(0).content());
        assertEquals("assistant", messages.get(1).role());
    }

    @Test
    void inMemorySessionsAreEvictedToDiskWhenLimitExceeded(@TempDir Path tempDir) throws Exception {
        SessionManager manager = new SessionManager(tempDir.toString(), 3);

        manager.addMessage("session-0", new Message("user", "zero"));
        Thread.sleep(5);
        manager.addMessage("session-1", new Message("user", "one"));
        Thread.sleep(5);
        manager.addMessage("session-2", new Message("user", "two"));
        Thread.sleep(5);
        manager.addMessage("session-3", new Message("user", "three"));
        Thread.sleep(5);
        manager.addMessage("session-4", new Message("user", "four"));

        Path sessionsDir = tempDir.resolve("sessions");
        assertTrue(Files.exists(sessionsDir.resolve(SessionManager.sessionFilename("session-0"))));
        assertTrue(Files.exists(sessionsDir.resolve(SessionManager.sessionFilename("session-1"))));

        SessionManager reloaded = new SessionManager(tempDir.toString());
        assertEquals(1, reloaded.getMessages("session-0").size());
        assertEquals("zero", reloaded.getMessages("session-0").get(0).content());
    }

    @Test
    void idleSessionsAreEvictedToDisk(@TempDir Path tempDir) throws Exception {
        SessionManager manager = new SessionManager(tempDir.toString(), 100, Duration.ofMillis(25));

        manager.addMessage("old-session", new Message("user", "old"));
        Thread.sleep(40);
        manager.addMessage("active-session", new Message("user", "active"));

        Path sessionsDir = tempDir.resolve("sessions");
        assertTrue(Files.exists(sessionsDir.resolve(SessionManager.sessionFilename("old-session"))));

        SessionManager reloaded = new SessionManager(tempDir.toString());
        assertEquals(1, reloaded.getMessages("old-session").size());
        assertEquals("old", reloaded.getMessages("old-session").get(0).content());
        assertEquals(1, reloaded.getMessages("active-session").size());
    }

    @Test
    void sessionPersistence(@TempDir Path tempDir) throws Exception {
        SessionManager manager1 = new SessionManager(tempDir.toString());
        manager1.addMessage("persist-session", new Message("user", "Test"));
        manager1.setSummary("persist-session", "summary-text");
        manager1.saveSession("persist-session");

        SessionManager manager2 = new SessionManager(tempDir.toString());
        List<Message> messages = manager2.getMessages("persist-session");
        assertEquals(1, messages.size());
        assertEquals("Test", messages.get(0).content());
        assertEquals("summary-text", manager2.getSummary("persist-session"));
    }

    @Test
    void concurrentGetMessagesReadsAndWritesForMissingSessionDoNotCorruptState(@TempDir Path tempDir) throws Exception {
        SessionManager manager = new SessionManager(tempDir.toString());
        String sessionKey = "concurrent-load-session";

        int writers = 16;
        int readers = 16;
        int messagesPerWriter = 3;
        ExecutorService executor = Executors.newFixedThreadPool(writers + readers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();

        for (int w = 0; w < writers; w++) {
            final int writerId = w;
            futures.add(executor.submit(() -> {
                start.await();
                for (int m = 0; m < messagesPerWriter; m++) {
                    manager.addMessage(sessionKey, new Message("writer-" + writerId, "msg-" + m));
                }
                return null;
            }));
        }

        for (int r = 0; r < readers; r++) {
            futures.add(executor.submit(() -> {
                start.await();
                for (int i = 0; i < 5; i++) {
                    manager.getMessages(sessionKey);
                }
                return null;
            }));
        }

        start.countDown();

        for (Future<?> future : futures) {
            future.get(5, TimeUnit.SECONDS);
        }

        executor.shutdown();
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));

        int expectedMessages = writers * messagesPerWriter;
        assertEquals(expectedMessages, manager.getMessageCount(sessionKey));
        assertEquals(expectedMessages, manager.getMessages(sessionKey).size());

        manager.saveSession(sessionKey);
        SessionManager reloaded = new SessionManager(tempDir.toString());
        assertEquals(expectedMessages, reloaded.getMessageCount(sessionKey));
    }

    @Test
    void concurrentGetSummaryReadsForMissingSessionDoesNotCorruptState(@TempDir Path tempDir) throws Exception {
        SessionManager manager = new SessionManager(tempDir.toString());
        String sessionKey = "concurrent-summary-session";

        int writers = 12;
        int readers = 12;
        int messagesPerWriter = 2;
        ExecutorService executor = Executors.newFixedThreadPool(writers + readers + 1);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();

        for (int w = 0; w < writers; w++) {
            final int writerId = w;
            futures.add(executor.submit(() -> {
                start.await();
                for (int m = 0; m < messagesPerWriter; m++) {
                    manager.addMessage(sessionKey, new Message("writer-" + writerId, "msg-" + m));
                }
                return null;
            }));
        }

        futures.add(executor.submit(() -> {
            start.await();
            manager.setSummary(sessionKey, "final-summary");
            return null;
        }));

        for (int r = 0; r < readers; r++) {
            futures.add(executor.submit(() -> {
                start.await();
                for (int i = 0; i < 8; i++) {
                    assertNotNull(manager.getSummary(sessionKey));
                }
                return null;
            }));
        }

        start.countDown();

        for (Future<?> future : futures) {
            future.get(5, TimeUnit.SECONDS);
        }

        executor.shutdown();
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));

        int expectedMessages = writers * messagesPerWriter;
        assertEquals(expectedMessages, manager.getMessageCount(sessionKey));
        assertEquals("final-summary", manager.getSummary(sessionKey));
    }

    @Test
    void truncateHistoryKeepsTail(@TempDir Path tempDir) throws Exception {
        SessionManager manager = new SessionManager(tempDir.toString());
        manager.addMessage("truncate-session", new Message("user", "u1"));
        manager.addMessage("truncate-session", new Message("assistant", "a1"));
        manager.addMessage("truncate-session", new Message("user", "u2"));
        manager.addMessage("truncate-session", new Message("assistant", "a2"));
        manager.addMessage("truncate-session", new Message("user", "u3"));

        manager.truncateHistory("truncate-session", 2);
        List<Message> truncated = manager.getMessages("truncate-session");

        assertEquals(2, truncated.size());
        assertEquals("assistant", truncated.get(0).role());
        assertEquals("a2", truncated.get(0).content());
        assertEquals("user", truncated.get(1).role());
        assertEquals("u3", truncated.get(1).content());

        manager.saveSession("truncate-session");
        SessionManager reloaded = new SessionManager(tempDir.toString());
        List<Message> persisted = reloaded.getMessages("truncate-session");
        assertEquals(2, persisted.size());
        assertEquals("a2", persisted.get(0).content());
        assertEquals("u3", persisted.get(1).content());
    }

    @Test
    void keylessLegacyArrayRequiresExplicitRecovery(@TempDir Path tempDir) throws Exception {
        Path sessionsDir = tempDir.resolve("sessions");
        Files.createDirectories(sessionsDir);

        var mapper = JsonMappers.json();
        mapper.writeValue(sessionsDir.resolve("legacy-session.json").toFile(), List.of(
            Map.of("role", "user", "content", "legacy user"),
            Map.of("role", "assistant", "content", "legacy assistant")
        ));

        SessionManager manager = new SessionManager(tempDir.toString());
        List<Message> messages = manager.getMessages("legacy-session");

        assertTrue(messages.isEmpty());
        assertTrue(Files.exists(sessionsDir.resolve("legacy-session.json")));
        assertEquals("", manager.getSummary("legacy-session"));
    }

    @Test
    void messageListReturnedIsDefensiveCopy(@TempDir Path tempDir) {
        SessionManager manager = new SessionManager(tempDir.toString());

        manager.addMessage("copy-session", new Message("user", "first"));

        List<Message> messages = manager.getMessages("copy-session");
        messages.clear();

        List<Message> fresh = manager.getMessages("copy-session");
        assertEquals(1, fresh.size());
        assertEquals("first", fresh.get(0).content());
    }

    @Test
    void getMessageCountReturnsFromMemoryAndDisk(@TempDir Path tempDir) throws Exception {
        SessionManager manager = new SessionManager(tempDir.toString());
        assertEquals(0, manager.getMessageCount("missing-session"));

        manager.addMessage("count-session", new Message("user", "one"));
        manager.addMessage("count-session", new Message("assistant", "two"));
        assertEquals(2, manager.getMessageCount("count-session"));

        manager.saveSession("count-session");
        SessionManager reloaded = new SessionManager(tempDir.toString());
        assertEquals(2, reloaded.getMessageCount("count-session"));
    }

    @Test
    void saveSessionSkipsEmptySessionWithoutCreatingFile(@TempDir Path tempDir) throws Exception {
        SessionManager manager = new SessionManager(tempDir.toString());
        Path expectedFile = tempDir.resolve("sessions").resolve(SessionManager.sessionFilename("empty-session"));

        manager.saveSession("empty-session");
        assertFalse(Files.exists(expectedFile));

        manager.addMessage("empty-session", new Message("user", "hello"));
        manager.setSummary("empty-session", null);
        manager.saveSession("empty-session");
        assertTrue(Files.exists(expectedFile));
    }

    @Test
    void truncateHistoryWithNonPositiveKeepValueClearsMessages(@TempDir Path tempDir) {
        SessionManager manager = new SessionManager(tempDir.toString());
        manager.addMessage("truncate-session", new Message("user", "u1"));
        manager.addMessage("truncate-session", new Message("assistant", "a1"));

        manager.truncateHistory("truncate-session", 0);
        assertEquals(0, manager.getMessageCount("truncate-session"));
    }

    @Test
    void clearSessionRemovesFromMemoryAndDisk(@TempDir Path tempDir) throws Exception {
        SessionManager manager = new SessionManager(tempDir.toString());
        manager.addMessage("clear-session", new Message("user", "temp"));
        manager.saveSession("clear-session");
        Path expectedFile = tempDir.resolve("sessions").resolve(SessionManager.sessionFilename("clear-session"));
        assertTrue(Files.exists(expectedFile));

        manager.clearSession("clear-session");
        assertFalse(Files.exists(expectedFile));
        assertEquals(0, manager.getMessageCount("clear-session"));
    }

    @Test
    void setSummaryNullTreatsAsEmptyString(@TempDir Path tempDir) {
        SessionManager manager = new SessionManager(tempDir.toString());
        manager.setSummary("summary-session", null);

        assertEquals("", manager.getSummary("summary-session"));
    }

    @Test
    void invalidSessionFileFallsBackToFreshSession(@TempDir Path tempDir) throws Exception {
        Path sessionsDir = tempDir.resolve("sessions");
        Files.createDirectories(sessionsDir);
        Files.writeString(sessionsDir.resolve("bad-session.json"), "{ this is not valid json");

        SessionManager manager = new SessionManager(tempDir.toString());
        assertEquals(0, manager.getMessageCount("bad-session"));
        assertEquals(0, manager.getMessages("bad-session").size());
        assertEquals("", manager.getSummary("bad-session"));
    }

    @Test
    void sessionKeyGetsSanitizedForStorage(@TempDir Path tempDir) throws Exception {
        SessionManager manager = new SessionManager(tempDir.toString());
        String sessionKey = "discord:room/1 with space";
        manager.addMessage(sessionKey, new Message("user", "hello"));
        manager.setSummary(sessionKey, "summary");
        manager.saveSession(sessionKey);

        assertTrue(Files.exists(tempDir.resolve("sessions").resolve(SessionManager.sessionFilename(sessionKey))));
        SessionManager reloaded = new SessionManager(tempDir.toString());
        List<Message> messages = reloaded.getMessages(sessionKey);
        assertEquals(1, messages.size());
        assertEquals("hello", messages.get(0).content());
        assertEquals("summary", reloaded.getSummary(sessionKey));
    }
}
