// src/test/java/com/jclaw/session/SessionManagerTest.java
package com.jclaw.session;

import com.jclaw.util.JsonMappers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.Map;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SessionManagerTest {
    @Test
    void testCreateAndLoadSession(@TempDir Path tempDir) {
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
    void testSessionPersistence(@TempDir Path tempDir) throws Exception {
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
    void testTruncateHistoryKeepsTail(@TempDir Path tempDir) throws Exception {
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
    void testLoadLegacyArraySessionFile(@TempDir Path tempDir) throws Exception {
        Path sessionsDir = tempDir.resolve("sessions");
        Files.createDirectories(sessionsDir);

        var mapper = JsonMappers.json();
        mapper.writeValue(sessionsDir.resolve("legacy-session.json").toFile(), List.of(
            Map.of("role", "user", "content", "legacy user"),
            Map.of("role", "assistant", "content", "legacy assistant")
        ));

        SessionManager manager = new SessionManager(tempDir.toString());
        List<Message> messages = manager.getMessages("legacy-session");

        assertEquals(2, messages.size());
        assertEquals("legacy user", messages.get(0).content());
        assertEquals("legacy assistant", messages.get(1).content());
        assertEquals("", manager.getSummary("legacy-session"));
    }

    @Test
    void testMessageListReturnedIsDefensiveCopy(@TempDir Path tempDir) {
        SessionManager manager = new SessionManager(tempDir.toString());

        manager.addMessage("copy-session", new Message("user", "first"));

        List<Message> messages = manager.getMessages("copy-session");
        messages.clear();

        List<Message> fresh = manager.getMessages("copy-session");
        assertEquals(1, fresh.size());
        assertEquals("first", fresh.get(0).content());
    }

    @Test
    void testGetMessageCountReturnsFromMemoryAndDisk(@TempDir Path tempDir) throws Exception {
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
    void testSaveSessionSkipsEmptySessionWithoutCreatingFile(@TempDir Path tempDir) throws Exception {
        SessionManager manager = new SessionManager(tempDir.toString());
        Path expectedFile = tempDir.resolve("sessions").resolve("empty-session.json");

        manager.saveSession("empty-session");
        assertFalse(Files.exists(expectedFile));

        manager.addMessage("empty-session", new Message("user", "hello"));
        manager.setSummary("empty-session", null);
        manager.saveSession("empty-session");
        assertTrue(Files.exists(expectedFile));
    }

    @Test
    void testTruncateHistoryWithNonPositiveKeepValueClearsMessages(@TempDir Path tempDir) {
        SessionManager manager = new SessionManager(tempDir.toString());
        manager.addMessage("truncate-session", new Message("user", "u1"));
        manager.addMessage("truncate-session", new Message("assistant", "a1"));

        manager.truncateHistory("truncate-session", 0);
        assertEquals(0, manager.getMessageCount("truncate-session"));
    }

    @Test
    void testClearSessionRemovesFromMemoryAndDisk(@TempDir Path tempDir) throws Exception {
        SessionManager manager = new SessionManager(tempDir.toString());
        manager.addMessage("clear-session", new Message("user", "temp"));
        manager.saveSession("clear-session");
        Path expectedFile = tempDir.resolve("sessions").resolve("clear-session.json");
        assertTrue(Files.exists(expectedFile));

        manager.clearSession("clear-session");
        assertFalse(Files.exists(expectedFile));
        assertEquals(0, manager.getMessageCount("clear-session"));
    }

    @Test
    void testSetSummaryNullTreatsAsEmptyString(@TempDir Path tempDir) {
        SessionManager manager = new SessionManager(tempDir.toString());
        manager.setSummary("summary-session", null);

        assertEquals("", manager.getSummary("summary-session"));
    }

    @Test
    void testInvalidSessionFileFallsBackToFreshSession(@TempDir Path tempDir) throws Exception {
        Path sessionsDir = tempDir.resolve("sessions");
        Files.createDirectories(sessionsDir);
        Files.writeString(sessionsDir.resolve("bad-session.json"), "{ this is not valid json");

        SessionManager manager = new SessionManager(tempDir.toString());
        assertEquals(0, manager.getMessageCount("bad-session"));
        assertEquals(0, manager.getMessages("bad-session").size());
        assertEquals("", manager.getSummary("bad-session"));
    }

    @Test
    void testSessionKeyGetsSanitizedForStorage(@TempDir Path tempDir) throws Exception {
        SessionManager manager = new SessionManager(tempDir.toString());
        String sessionKey = "discord:room/1 with space";
        manager.addMessage(sessionKey, new Message("user", "hello"));
        manager.setSummary(sessionKey, "summary");
        manager.saveSession(sessionKey);

        assertTrue(Files.exists(tempDir.resolve("sessions").resolve("discord_room_1_with_space.json")));
        SessionManager reloaded = new SessionManager(tempDir.toString());
        List<Message> messages = reloaded.getMessages(sessionKey);
        assertEquals(1, messages.size());
        assertEquals("hello", messages.get(0).content());
        assertEquals("summary", reloaded.getSummary(sessionKey));
    }
}
