package com.jclaw.cli;

import com.jclaw.agent.AgentLoop;
import com.jclaw.config.Config;
import com.jclaw.cron.CronJob;
import com.jclaw.tools.*;
import com.jclaw.util.AuditVerifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class ReviewCronRegressionTest {
    @TempDir Path root;
    @Test void deniedCommandCannotBypassPolicy() throws Exception {
        exercise("{\"shell\":{\"deny\":[\"echo\"]}}", "echo test", false);
    }
    @Test void dryRunCannotExecuteDeferredWrite() throws Exception {
        exercise("{\"shell\":{\"allow\":[\"mkdir\"]},\"dryRun\":{\"enabled\":true}}", "mkdir fixture", false);
    }
    @Test void scheduledCommandHonorsBudget() throws Exception {
        exercise("{\"budget\":{\"maxActionsPerType\":{\"shell_exec\":0}}}", "echo test", false);
    }
    @Test void eachFiringGetsFreshBudgetAndAudit() throws Exception {
        exercise("{\"budget\":{\"maxActionsPerSession\":1}}", "echo test", true);
    }
    @Test void nullContextRetainsStandaloneToolCompatibility() {
        var result = new CronTool(null).execute(Map.of("action","list"),null);
        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("not configured"));
    }

    @Test void commandAdmissionRequiresShellAndPersistsCeiling() throws Exception {
        Path store = root.resolve("jobs.json");
        var service = new com.jclaw.cron.CronService(store.toString(), job -> "unused");
        try {
            var registry = new ToolRegistry(null, new com.jclaw.security.ActionPolicyEngine(com.jclaw.security.ActionPolicy.defaults(root),root));
            registry.register(new CronTool(service,root.toString(),true));
            Map<String,Object> args = Map.of("action","add","command","echo fixture","every_seconds",3600);
            assertTrue(registry.executeWithContext("cron",args,"cli","test",com.jclaw.runtime.ExecutionContext.none()
                .withCapabilities(java.util.Set.of("cron"),"reader")).isError());
            assertEquals(0,service.listJobs().size());
            assertFalse(registry.executeWithContext("cron",args,"cli","test",com.jclaw.runtime.ExecutionContext.none()
                .withCapabilities(java.util.Set.of("cron","shell"),"scheduler")).isError());
        } finally { service.shutdown(); }
        var loaded = new com.jclaw.cron.CronService(store.toString(), job -> "unused");
        try {
            assertEquals(1,loaded.listJobs().size());
            assertEquals(java.util.Set.of("cron","shell"),loaded.listJobs().getFirst().payload().capabilities());
            assertEquals("scheduler",loaded.listJobs().getFirst().payload().activeSkill());
        } finally { loaded.shutdown(); }
    }

    private void exercise(String policy, String command, boolean allowed) throws Exception {
        String home = System.getProperty("user.home");
        System.setProperty("user.home", root.toString());
        AtomicInteger calls = new AtomicInteger();
        AgentLoop agent = null;
        try {
            Files.createDirectories(root.resolve(".jclaw"));
            Files.writeString(root.resolve(".jclaw/policy.json"), policy);
            agent = new AgentLoop(root.toString(), Config.createDefault(), (messages, tools) -> { throw new AssertionError("no LLM needed"); });
            ExecTool stub = new ExecTool(root.toString(), true) {
                @Override public ToolResult execute(Map<String,Object> args) { calls.incrementAndGet(); return ToolResult.success("stub executed"); }
                @Override public ToolResult execute(Map<String,Object> args, com.jclaw.runtime.ExecutionContext ctx) { return execute(args); }
            };
            agent.registerTool(stub);
            CronJob job = new CronJob("test", "test", true, null, new CronJob.CronPayload("command", null, command, false, "cli", "test"), null, 0, 0, false);
            for (int i = 0; i < 2; i++) CronCommand.executeCronJob(agent, null, null, stub, job);
            assertEquals(allowed ? 2 : 0, calls.get());
            var audit = new AuditVerifier().verify(root.resolve(".jclaw/tool-audit.jsonl"));
            assertTrue(audit.valid());
            assertEquals(2, audit.entriesChecked());
        } finally {
            if (agent != null) agent.shutdown();
            System.setProperty("user.home", home);
        }
    }
}
