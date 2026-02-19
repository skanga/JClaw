package com.jclaw.state;

import com.jclaw.cli.GatewayCommand;
import com.jclaw.util.JsonMappers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
    void testInternalChannelsExcludedFromStateRecordingMethod() {
        assertFalse(GatewayCommand.shouldRecordLastChannel("cli"));
        assertFalse(GatewayCommand.shouldRecordLastChannel("system"));
        assertFalse(GatewayCommand.shouldRecordLastChannel("subagent"));
        assertTrue(GatewayCommand.shouldRecordLastChannel("telegram"));
        assertTrue(GatewayCommand.shouldRecordLastChannel("discord"));
    }

    @Test
    void testConcurrentWritesAreSafeAndPersistable(@TempDir Path tempDir) throws Exception {
        StateManager m1 = new StateManager(tempDir.toString());
        StateManager m2 = new StateManager(tempDir.toString());

        var pool = Executors.newFixedThreadPool(8);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 100; i++) {
                final int index = i;
                futures.add(pool.submit((Callable<Void>) () -> {
                    if (index % 2 == 0) {
                        m1.setLastChannel("channel-" + index);
                    } else {
                        m2.setLastChatID("chat-" + index);
                    }
                    return null;
                }));
            }

            for (Future<?> future : futures) {
                future.get(2, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdown();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }

        StateManager reader = new StateManager(tempDir.toString());
        assertNotNull(reader.getLastChannel());
        assertNotNull(reader.getLastChatID());

        Path stateFile = tempDir.resolve("state").resolve("state.json");
        String rawState = Files.readString(stateFile);
        var mapper = JsonMappers.json();
        Map<?, ?> parsed = mapper.readValue(rawState, Map.class);
        assertTrue(parsed.containsKey("last_channel"));
        assertTrue(parsed.containsKey("last_chat_id"));
    }

}
