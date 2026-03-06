package com.jclaw.cron;

import com.jclaw.agent.AgentLoop;
import com.jclaw.cli.AgentCommand;
import com.jclaw.config.Config;
import com.jclaw.providers.LLMProvider;
import com.jclaw.tools.Tool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class CronServiceTest {
    @Test
    void cronServiceCreation(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron.json");
        AtomicInteger counter = new AtomicInteger(0);

        CronService service = new CronService(storePath.toString(), job -> {
            counter.incrementAndGet();
            return "executed";
        });

        assertNotNull(service);
    }

    @Test
    void addCronJob(@TempDir Path tempDir) {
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
    void listCronJobs(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron.json");
        CronService service = new CronService(storePath.toString(), job -> "ok");

        service.addJob("job1", "Message 1", null, true, 10, null, null, false);
        service.addJob("job2", "Message 2", null, true, 20, null, null, false);

        List<CronJob> jobs = service.listJobs();
        assertEquals(2, jobs.size());
    }

    @Test
    void removeCronJob(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron.json");
        CronService service = new CronService(storePath.toString(), job -> "ok");

        CronJob job = service.addJob("job1", "Message 1", null, true, 10, null, null, false);
        assertTrue(service.removeJob(job.id()));

        List<CronJob> jobs = service.listJobs();
        assertEquals(0, jobs.size());
    }

    @Test
    void cronExpressionWorks(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron.json");
        CronService service = new CronService(storePath.toString(), job -> "ok");

        // Add a job with cron expression: "*/5 * * * *" (every 5 minutes)
        CronJob job = service.addJob(
            "cron-job",
            "Cron Message",
            null,
            true,
            null, // no at
            null, // no every
            "*/5 * * * *", // cron expression
            false
        );

        assertNotNull(job);
        assertEquals("cron-job", job.name());
        assertEquals("cron", job.schedule().kind());
        assertEquals("*/5 * * * *", job.schedule().expr());
        assertNotNull(job.state().nextRunAtMs());
        assertTrue(job.state().nextRunAtMs() > System.currentTimeMillis());
    }

    @Test
    void cronExpressionDailyAt9AM(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron.json");
        CronService service = new CronService(storePath.toString(), job -> "ok");

        // Add a job with cron expression: "0 9 * * *" (daily at 9 AM)
        CronJob job = service.addJob(
            "daily-9am",
            "Daily Message",
            null,
            true,
            null,
            null,
            "0 9 * * *",
            false
        );

        assertNotNull(job);
        assertEquals("cron", job.schedule().kind());
        assertNotNull(job.state().nextRunAtMs());
    }

    @Test
    void addJobWithDeliveryMetadata(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron.json");
        CronService service = new CronService(storePath.toString(), job -> "ok");

        CronJob job = service.addJob(
            "command-job",
            null,
            "echo hi",
            true,
            "telegram",
            "12345",
            1,
            null,
            null,
            false
        );

        assertNotNull(job);
        assertEquals("command-job", job.name());
        assertNotNull(job.payload());
        assertEquals("command", job.payload().kind());
        assertEquals("telegram", job.payload().channel());
        assertEquals("12345", job.payload().to());
    }

    @Test
    void loadsPersistedJobsWithoutStart(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron.json");
        CronService writer = new CronService(storePath.toString(), job -> "ok");
        writer.addJob("job1", "Message 1", null, true, 10, null, null, false);

        CronService reader = new CronService(storePath.toString(), job -> "ok");
        assertEquals(1, reader.listJobs().size());
    }

    @Test
    void cronStorePermissionsAreOwnerOnly(@TempDir Path tempDir) throws Exception {
        Path storePath = tempDir.resolve("cron.json");
        CronService service = new CronService(storePath.toString(), job -> "ok");
        service.addJob("job1", "Message 1", null, true, 10, null, null, false);

        assertTrue(Files.exists(storePath));
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(storePath);
            assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), permissions);
        } else if (FileSystems.getDefault().supportedFileAttributeViews().contains("acl")) {
            AclFileAttributeView aclView = Files.getFileAttributeView(storePath, AclFileAttributeView.class);
            if (aclView != null) {
                List<AclEntry> acl = aclView.getAcl();
                assertFalse(acl.isEmpty());
            }
        }
    }

    @Test
    void startupAndShutdownLifecycle(@TempDir Path tempDir) throws Exception {
        Path storePath = tempDir.resolve("cron.json");
        AtomicInteger runCount = new AtomicInteger();
        CronService service = new CronService(storePath.toString(), job -> {
            runCount.incrementAndGet();
            return "ok";
        });

        service.addJob("one-shot", "message", null, true, 1, null, null, true);
        service.start();
        service.start(); // idempotent
        assertTrue(service.isRunning());

        assertTrue(waitForCondition(() -> runCount.get() >= 1, 250, 3000),
            "At least one cron execution should happen after start");

        service.shutdown();
        assertFalse(service.isRunning());
        int runCountAfterShutdown = runCount.get();
        Thread.sleep(700);
        assertEquals(runCountAfterShutdown, runCount.get());
    }

    @Test
    void concurrentWritesAreDurable(@TempDir Path tempDir) throws Exception {
        Path storePath = tempDir.resolve("cron.json");
        CronService service = new CronService(storePath.toString(), job -> "ok");
        int jobCount = 60;
        var pool = Executors.newFixedThreadPool(8);
        List<Future<?>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < jobCount; i++) {
                final int index = i;
                futures.add(pool.submit((Callable<Void>) () -> {
                    String name = "job-" + index;
                    service.addJob(name, "Concurrent", null, true, 60, null, null, false);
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

        CronService reader = new CronService(storePath.toString(), job -> "ok");
        assertEquals(jobCount, reader.listJobs().size());
    }

    @Test
    void agentModeRegistersCronTool(@TempDir Path tempDir) throws Exception {
        List<List<Tool>> providerTools = Collections.synchronizedList(new ArrayList<>());
        LLMProvider provider = (messages, tools) -> {
            providerTools.add(new ArrayList<>(tools));
            return new LLMProvider.LLMResponse("ok", List.of(), "end_turn");
        };

        Config config = configForWorkspace(tempDir);
        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);

        AgentCommand.registerAgentCronTool(agent, config);

        agent.processDirect("list tools", "cli:default");

        Set<String> toolNames = providerTools.getFirst()
                .stream()
                .map(Tool::name)
                .collect(Collectors.toSet());

        assertTrue(toolNames.contains("cron"));
    }

    @Test
    void oneTimeJobsAreNotPersistentByDefault(@TempDir Path tempDir) throws Exception {
        Path storePath = tempDir.resolve("cron.json");
        AtomicInteger runCount = new AtomicInteger();
        CronService service = new CronService(storePath.toString(), job -> {
            runCount.incrementAndGet();
            return "ok";
        });
        try {
            service.addJob("one-time", "Message", null, true, 1, null, null, false);
            service.start();
            assertTrue(
                waitForCondition(() -> runCount.get() >= 1, 200, 3000),
                "One-time job should execute after start"
            );

            CronService persisted = new CronService(storePath.toString(), job -> "ok");
            assertEquals(0, persisted.listJobs().size());
        } finally {
            service.shutdown();
        }
    }

    @Test
    void oneTimeJobsAreRemovedEvenOnFailure(@TempDir Path tempDir) throws Exception {
        Path storePath = tempDir.resolve("cron.json");
        AtomicInteger runCount = new AtomicInteger();
        CronService service = new CronService(
            storePath.toString(),
            job -> {
                runCount.incrementAndGet();
                throw new IllegalStateException("command failed");
            }
        );

        try {
            runWithMutedCronServiceLogs(() -> {
                service.addJob("one-time-failure", "Message", "fail", true, 1, null, null, false);
                service.start();

                assertTrue(
                    waitForCondition(() -> runCount.get() >= 1, 200, 3000),
                    "One-time job with failure should still execute and be removed"
                );
            });

            CronService persisted = new CronService(storePath.toString(), job -> "ok");
            assertEquals(0, persisted.listJobs().size());
        } finally {
            service.shutdown();
        }
    }

    @Test
    void startSchedulesExistingJobsWithoutReloadingStore(@TempDir Path tempDir) throws Exception {
        Path storePath = tempDir.resolve("cron.json");
        AtomicInteger runCount = new AtomicInteger();
        CronService service = new CronService(storePath.toString(), job -> {
            runCount.incrementAndGet();
            return "ok";
        });
        try {
            service.addJob("one-time", "Message", null, true, 1, null, null, false);
            Files.writeString(storePath, "{\"version\":1,\"jobs\":[]}");

            service.start();
            assertTrue(
                waitForCondition(() -> runCount.get() >= 1, 200, 3000),
                "Job should remain scheduled if start no longer overwrites in-memory jobs"
            );
        } finally {
            service.shutdown();
        }
    }

    private static boolean waitForCondition(BooleanSupplier condition, long intervalMs, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(intervalMs);
        }
        return condition.getAsBoolean();
    }

    private static Config configForWorkspace(Path workspace) {
        return Config.createDefault()
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    workspace.toString(),
                    true,
                    "openai",
                    "test-model",
                    2048,
                    0.7,
                    10
                )
            ))
            .withGateway(new Config.GatewayConfig("127.0.0.1", 0))
            .withHeartbeat(new Config.HeartbeatConfig(true, 5));
    }

    private static void runWithMutedCronServiceLogs(CheckedRunnable runnable) throws Exception {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        PrintStream mutedOutput = new PrintStream(sink);
        System.setOut(mutedOutput);
        System.setErr(mutedOutput);

        try {
            runnable.run();
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
            mutedOutput.close();
        }
    }

    @FunctionalInterface
    private interface CheckedRunnable {
        void run() throws Exception;
    }
}
