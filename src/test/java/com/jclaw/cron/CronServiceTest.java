package com.jclaw.cron;

import com.jclaw.Main;
import com.jclaw.agent.AgentLoop;
import com.jclaw.config.Config;
import com.jclaw.providers.LLMProvider;
import com.jclaw.tools.Tool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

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

    @Test
    void testCronExpression(@TempDir Path tempDir) {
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
    void testCronExpressionDailyAt9AM(@TempDir Path tempDir) {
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
    void testAddJobWithDeliveryMetadata(@TempDir Path tempDir) {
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
    void testLoadsPersistedJobsWithoutStart(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("cron.json");
        CronService writer = new CronService(storePath.toString(), job -> "ok");
        writer.addJob("job1", "Message 1", null, true, 10, null, null, false);

        CronService reader = new CronService(storePath.toString(), job -> "ok");
        assertEquals(1, reader.listJobs().size());
    }

    @Test
    void testAgentModeRegistersCronTool(@TempDir Path tempDir) throws Exception {
        List<List<Tool>> providerTools = Collections.synchronizedList(new ArrayList<>());
        LLMProvider provider = (messages, tools) -> {
            providerTools.add(new ArrayList<>(tools));
            return new LLMProvider.LLMResponse("ok", List.of(), "end_turn");
        };

        Config config = configForWorkspace(tempDir);
        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);

        Method registerMethod = Main.class.getDeclaredMethod(
                "registerAgentCronTool",
                AgentLoop.class,
                Config.class
        );
        registerMethod.setAccessible(true);
        registerMethod.invoke(null, agent, config);

        agent.processDirect("list tools", "cli:default");

        Set<String> toolNames = providerTools.getFirst()
                .stream()
                .map(Tool::name)
                .collect(Collectors.toSet());

        assertTrue(toolNames.contains("cron"));
    }

    private static Config configForWorkspace(Path workspace) {
        return new Config(
                new Config.AgentsConfig(
                        new Config.AgentDefaults(
                                workspace.toString(),
                                true,
                                "openai",
                                "test-model",
                                2048,
                                0.7,
                                10
                        )
                ),
                null,
                null,
                new Config.GatewayConfig("127.0.0.1", 0),
                null,
                new Config.HeartbeatConfig(true, 5),
                null
        );
    }
}
