package com.jclaw.state;

import com.jclaw.Main;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

class StateManagerTest {
    @Test
    void testStateManagerCreation(@TempDir Path tempDir) {
        StateManager manager = new StateManager(tempDir.toString());
        assertNotNull(manager);
    }

    @Test
    void testSetAndGetLastChannel(@TempDir Path tempDir) throws IOException {
        StateManager manager = new StateManager(tempDir.toString());

        manager.setLastChannel("telegram:123456");
        assertEquals("telegram:123456", manager.getLastChannel());
    }

    @Test
    void testSetAndGetLastChatID(@TempDir Path tempDir) throws IOException {
        StateManager manager = new StateManager(tempDir.toString());

        manager.setLastChatID("chat789");
        assertEquals("chat789", manager.getLastChatID());
    }

    @Test
    void testStatePersistence(@TempDir Path tempDir) throws IOException {
        // Create manager and set state
        StateManager manager1 = new StateManager(tempDir.toString());
        manager1.setLastChannel("discord:user123");
        manager1.setLastChatID("chat456");

        // Create new manager (should load persisted state)
        StateManager manager2 = new StateManager(tempDir.toString());
        assertEquals("discord:user123", manager2.getLastChannel());
        assertEquals("chat456", manager2.getLastChatID());
    }

    @Test
    void testTimestampUpdates(@TempDir Path tempDir) throws Exception {
        StateManager manager = new StateManager(tempDir.toString());

        Instant before = Instant.now();
        Thread.sleep(10); // Small delay

        manager.setLastChannel("test:123");

        Instant timestamp = manager.getTimestamp();
        assertNotNull(timestamp);
        assertTrue(timestamp.isAfter(before));
    }

    @Test
    void testInternalChannelsExcludedFromStateRecordingMethod() throws Exception {
        Method method = Main.class.getDeclaredMethod("shouldRecordLastChannel", String.class);
        method.setAccessible(true);

        assertFalse((Boolean) method.invoke(null, "cli"));
        assertFalse((Boolean) method.invoke(null, "system"));
        assertFalse((Boolean) method.invoke(null, "subagent"));
        assertTrue((Boolean) method.invoke(null, "telegram"));
        assertTrue((Boolean) method.invoke(null, "discord"));
    }

}
