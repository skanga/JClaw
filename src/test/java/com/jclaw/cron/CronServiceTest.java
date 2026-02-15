package com.jclaw.cron;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class CronServiceTest {
    @Test
    void testCronServiceCreation(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron.json");
        AtomicInteger counter = new AtomicInteger(0);

        CronService service = new CronService(storePath.toString(), job -> {
            counter.incrementAndGet();
            return "executed";
        });

        assertNotNull(service);
    }

    @Test
    void testAddJob(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron.json");
        CronService service = new CronService(storePath.toString(), job -> "ok");

        CronJob job = service.addJob(
            "test-job",
            "Test Message",
            null,
            true,
            2, // 2 seconds from now
            null,
            null,
            true // delete after run
        );

        assertNotNull(job);
        assertEquals("test-job", job.name());
        assertTrue(job.enabled());
    }

    @Test
    void testListJobs(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron.json");
        CronService service = new CronService(storePath.toString(), job -> "ok");

        service.addJob("job1", "Message 1", null, true, 10, null, null, false);
        service.addJob("job2", "Message 2", null, true, 20, null, null, false);

        List<CronJob> jobs = service.listJobs();
        assertEquals(2, jobs.size());
    }

    @Test
    void testRemoveJob(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron.json");
        CronService service = new CronService(storePath.toString(), job -> "ok");

        CronJob job = service.addJob("job1", "Message 1", null, true, 10, null, null, false);
        assertTrue(service.removeJob(job.id()));

        List<CronJob> jobs = service.listJobs();
        assertEquals(0, jobs.size());
    }
}
