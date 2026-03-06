package com.jclaw.cron;

import com.jclaw.runtime.ExecutionContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.Level;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CronServiceTargetedTest {
    private CronService service;

    @AfterEach
    void cleanup() {
        if (service != null) {
            service.shutdown();
        }
    }

    @Test
    void addJobAndRunEverySchedulesAndPersists(@TempDir Path tempDir) throws Exception {
        Path store = tempDir.resolve("cron/jobs.json");
        AtomicInteger runs = new AtomicInteger();
        service = new NoAclCronService(store.toString(), job -> {
            runs.incrementAndGet();
            return "ok";
        });

        CronJob job = service.addJob(
            "heartbeat",
            "ping",
            null,
            true,
            null,
            null,
            null,
            1,
            null,
            false
        );

        service.start();
        Thread.sleep(1200); // allow at least one interval
        service.shutdown();

        assertTrue(job.enabled());
        assertTrue(runs.get() >= 1);
        assertTrue(Files.exists(store));
        String json = Files.readString(store);
        assertTrue(json.contains("heartbeat"));
    }

    @Test
    void calculateNextCronThrowsOnInvalidExpr(@TempDir Path tempDir) {
        service = new NoAclCronService(tempDir.resolve("cron/jobs.json").toString(), job -> "");
        Level original = silenceLogger("com.jclaw.cron.CronService");
        try {
            assertThrows(IllegalArgumentException.class, () ->
                service.addJob("cron", "msg", null, true, null, null, null, null, "* * * *", false)
            );
        } finally {
            restoreLogger("com.jclaw.cron.CronService", original);
        }
    }

    private static class NoAclCronService extends CronService {
        NoAclCronService(String storePath, JobHandler onJob) {
            super(storePath, onJob);
        }

        // Overrides not possible because method is private; instead rely on writable temp dir
    }

    private static Level silenceLogger(String name) {
        Logger logger = (Logger) LoggerFactory.getLogger(name);
        Level original = logger.getLevel();
        logger.setLevel(Level.OFF);
        return original;
    }

    private static void restoreLogger(String name, Level original) {
        Logger logger = (Logger) LoggerFactory.getLogger(name);
        logger.setLevel(original);
    }
}
