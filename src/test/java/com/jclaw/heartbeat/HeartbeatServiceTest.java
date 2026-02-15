package com.jclaw.heartbeat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class HeartbeatServiceTest {
    @Test
    void testHeartbeatServiceCreation(@TempDir Path tempDir) {
        HeartbeatService service = new HeartbeatService(
            tempDir.toString(),
            5,
            true,
            prompt -> "HEARTBEAT_OK"
        );
        assertNotNull(service);
    }

    @Test
    void testHeartbeatServiceStartStop(@TempDir Path tempDir) throws Exception {
        HeartbeatService service = new HeartbeatService(
            tempDir.toString(),
            5,
            true,
            prompt -> "HEARTBEAT_OK"
        );

        service.start();
        assertTrue(service.isRunning());

        service.stop();
        assertFalse(service.isRunning());
    }

    @Test
    void testHeartbeatExecution(@TempDir Path tempDir) throws Exception {
        // Create HEARTBEAT.md
        Path heartbeatFile = tempDir.resolve("HEARTBEAT.md");
        Files.writeString(heartbeatFile, "Check system status");

        AtomicInteger callCount = new AtomicInteger(0);
        HeartbeatService service = new HeartbeatService(
            tempDir.toString(),
            5,
            true,
            prompt -> {
                callCount.incrementAndGet();
                assertTrue(prompt.contains("Check system status"));
                return "OK";
            }
        );

        service.executeHeartbeat();
        assertEquals(1, callCount.get());
    }

    @Test
    void testHeartbeatDisabled(@TempDir Path tempDir) {
        HeartbeatService service = new HeartbeatService(
            tempDir.toString(),
            5,
            false,
            prompt -> "HEARTBEAT_OK"
        );

        service.start();
        assertFalse(service.isRunning());
    }
}
