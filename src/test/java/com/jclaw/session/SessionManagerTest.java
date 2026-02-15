// src/test/java/com/jclaw/session/SessionManagerTest.java
package com.jclaw.session;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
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
    void testSessionPersistence(@TempDir Path tempDir) {
        SessionManager manager1 = new SessionManager(tempDir.toString());
        manager1.addMessage("persist-session", new Message("user", "Test"));
        manager1.saveSession("persist-session");

        SessionManager manager2 = new SessionManager(tempDir.toString());
        List<Message> messages = manager2.getMessages("persist-session");
        assertEquals(1, messages.size());
        assertEquals("Test", messages.get(0).content());
    }
}
