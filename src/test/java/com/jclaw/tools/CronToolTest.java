package com.jclaw.tools;

import com.jclaw.cron.CronJob;
import com.jclaw.cron.CronService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class CronToolTest {

    @Test
    void addListRemoveLifecycle(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron").resolve("jobs.json");
        CronService cronService = new CronService(storePath.toString(), job -> "ok");
        CronTool tool = new CronTool(cronService);
        tool.setContext("telegram", "12345");

        ToolResult addResult = tool.execute(Map.of(
            "action", "add",
            "message", "Reminder message",
            "at_seconds", 60
        ));
        assertFalse(addResult.isError());

        List<CronJob> jobs = cronService.listJobs();
        assertEquals(1, jobs.size());
        String jobId = jobs.getFirst().id();

        ToolResult listResult = tool.execute(Map.of("action", "list"));
        assertFalse(listResult.isError());
        assertTrue(listResult.forLLM().contains(jobId));

        ToolResult removeResult = tool.execute(Map.of(
            "action", "remove",
            "job_id", jobId
        ));
        assertFalse(removeResult.isError());
        assertTrue(cronService.listJobs().isEmpty());
    }

    @Test
    void addRequiresContext(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron").resolve("jobs.json");
        CronService cronService = new CronService(storePath.toString(), job -> "ok");
        CronTool tool = new CronTool(cronService);

        ToolResult result = tool.execute(Map.of(
            "action", "add",
            "message", "Reminder message",
            "at_seconds", 60
        ));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("no session context"));
    }

    @Test
    void commandAddForcesDeliverFalse(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron").resolve("jobs.json");
        CronService cronService = new CronService(storePath.toString(), job -> "ok");
        CronTool tool = new CronTool(cronService);
        tool.setContext("telegram", "12345");

        ToolResult result = tool.execute(Map.of(
            "action", "add",
            "message", "Run command",
            "command", "echo hi",
            "every_seconds", 30,
            "deliver", true
        ));

        assertFalse(result.isError());
        CronJob job = cronService.listJobs().getFirst();
        assertEquals("command", job.payload().kind());
        assertFalse(job.payload().deliver());
    }

    @Test
    void commandAddRejectsDisallowedCommand(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron").resolve("jobs.json");
        CronService cronService = new CronService(storePath.toString(), job -> "ok");
        CronTool tool = new CronTool(cronService, tempDir.toString(), true);
        tool.setContext("telegram", "12345");

        ToolResult result = tool.execute(Map.of(
            "action", "add",
            "command", "rm -rf /",
            "at_seconds", 60
        ));

        assertTrue(result.isError());
        String message = result.forLLM().toLowerCase(java.util.Locale.ROOT);
        assertTrue(message.contains("blocked") || message.contains("dangerous"));
    }

    @Test
    void commandAddRejectsControlChars(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron").resolve("jobs.json");
        CronService cronService = new CronService(storePath.toString(), job -> "ok");
        CronTool tool = new CronTool(cronService, tempDir.toString(), true);
        tool.setContext("telegram", "12345");

        ToolResult result = tool.execute(Map.of(
            "action", "add",
            "command", "echo hi; ls",
            "at_seconds", 60
        ));

        assertTrue(result.isError());
        assertTrue(result.forLLM().toLowerCase(java.util.Locale.ROOT).contains("control"));
    }

    @Test
    void addDefaultsDeliverFalse(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron").resolve("jobs.json");
        CronService cronService = new CronService(storePath.toString(), job -> "ok");
        CronTool tool = new CronTool(cronService);
        tool.setContext("telegram", "12345");

        ToolResult result = tool.execute(Map.of(
            "action", "add",
            "message", "Reminder message",
            "at_seconds", 60
        ));

        assertFalse(result.isError());
        CronJob job = cronService.listJobs().getFirst();
        assertFalse(job.payload().deliver());
    }

    @Test
    void threadLocalContextIsolationAcrossConcurrentCalls(@TempDir Path tempDir) throws Exception {
        Path storePath = tempDir.resolve("cron").resolve("jobs.json");
        CronService cronService = new CronService(storePath.toString(), job -> "ok");
        CronTool tool = new CronTool(cronService);

        CountDownLatch threadBReady = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            executor.submit(() -> {
                try {
                    tool.setContext("telegram", "chat-a");
                    assertTrue(threadBReady.await(1, TimeUnit.SECONDS));
                    ToolResult result = tool.execute(Map.of(
                        "action", "add",
                        "message", "job-a",
                        "at_seconds", 60
                    ));
                    assertFalse(result.isError());
                } catch (Exception e) {
                    throw new RuntimeException(e);
                } finally {
                    done.countDown();
                }
            });

            executor.submit(() -> {
                try {
                    tool.setContext("discord", "chat-b");
                    threadBReady.countDown();
                    ToolResult result = tool.execute(Map.of(
                        "action", "add",
                        "message", "job-b",
                        "at_seconds", 60
                    ));
                    assertFalse(result.isError());
                } finally {
                    done.countDown();
                }
            });

            assertTrue(done.await(2, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }

        List<CronJob> jobs = cronService.listJobs();
        assertEquals(2, jobs.size());
        Set<String> targets = jobs.stream()
            .map(j -> j.payload().channel() + ":" + j.payload().to())
            .collect(Collectors.toSet());
        assertTrue(targets.contains("telegram:chat-a"));
        assertTrue(targets.contains("discord:chat-b"));
    }
}
