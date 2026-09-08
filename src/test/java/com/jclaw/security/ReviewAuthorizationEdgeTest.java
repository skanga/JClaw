package com.jclaw.security;

import com.jclaw.runtime.ExecutionContext;
import com.jclaw.skills.SkillsLoader;
import com.jclaw.tools.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReviewAuthorizationEdgeTest {
    @TempDir Path root;
    @Test void deniedSkillDocumentCannotBeLoadedThroughUseSkill() throws Exception {
        Path dir = Files.createDirectories(root.resolve("skills/private"));
        Files.writeString(dir.resolve("SKILL.md"), "secret fixture");
        var policy = new ActionPolicy(new ActionPolicy.FilesystemPolicy(List.of(root.toString()), List.of("skills/private")), null, null, null, null);
        var registry = new ToolRegistry(null, new ActionPolicyEngine(policy, root));
        registry.register(new UseSkillTool(new SkillsLoader(root.toString(), null, null)));
        assertTrue(registry.executeWithContext("use_skill", Map.of("skill", "private"), "cli", "test", ExecutionContext.none()).isError());
    }
    @Test void configuredGlobalSkillRootRemainsReadable() throws Exception {
        Path workspace = Files.createDirectories(root.resolve("workspace"));
        Path global = Files.createDirectories(root.resolve("global/skills/helper"));
        Files.writeString(global.resolve("SKILL.md"), "global fixture");
        var registry = new ToolRegistry(null, new ActionPolicyEngine(ActionPolicy.defaults(workspace), workspace));
        registry.register(new UseSkillTool(new SkillsLoader(workspace.toString(), root.resolve("global").toString(), null)));
        assertFalse(registry.executeWithContext("use_skill", Map.of("skill", "helper"), "cli", "test", ExecutionContext.none()).isError());
    }
    @Test void filesystemDenyCoversEveryMutationAndSiblingPrefixIsAllowed() throws Exception {
        Files.createDirectories(root.resolve("private"));
        Files.writeString(root.resolve("private/a"), "old");
        var policy = new ActionPolicy(new ActionPolicy.FilesystemPolicy(List.of(root.toString()), List.of("private")), null, null, null, null);
        var registry = new ToolRegistry(null, new ActionPolicyEngine(policy, root));
        for (Tool tool : List.of(new WriteFileTool(root.toString(), false), new AppendFileTool(root.toString(), false), new EditFileTool(root.toString(), false), new ListDirTool(root.toString(), false))) {
            registry.register(tool);
            String path = tool.name().equals("list_dir") ? "private" : "private/a";
            assertTrue(registry.executeWithContext(tool.name(), Map.of("path",path,"content","bad","old_text","old","new_text","bad"),"cli","test",ExecutionContext.none()).isError());
        }
        assertEquals("old", Files.readString(root.resolve("private/a")));
        assertFalse(registry.executeWithContext("write_file", Map.of("path","private-other/new.txt","content","safe"),"cli","test",ExecutionContext.none()).isError());
    }
    @Test void outsideSkillSymlinkIsRejected() throws Exception {
        Path workspace = Files.createDirectories(root.resolve("workspace/skills"));
        Path outside = Files.createDirectories(root.resolve("outside"));
        Files.writeString(outside.resolve("SKILL.md"), "outside");
        try { Files.createSymbolicLink(workspace.resolve("linked"), outside); }
        catch (Exception e) { assumeTrue(false, "Symbolic links unavailable: " + e.getMessage()); }
        var tool = new UseSkillTool(new SkillsLoader(root.resolve("workspace").toString(),null,null));
        assertTrue(tool.execute(Map.of("skill","linked")).isError());
    }
    @Test void everyRegisteredPrivilegedBuiltinHasCapabilityCoverage() throws Exception {
        String home = System.getProperty("user.home");
        System.setProperty("user.home",root.toString());
        com.jclaw.agent.AgentLoop agent = null;
        var cron = new com.jclaw.cron.CronService(root.resolve("jobs.json").toString(), job -> "unused");
        try {
            agent = new com.jclaw.agent.AgentLoop(root.toString(),com.jclaw.config.Config.createDefault(),(messages,tools) -> { throw new AssertionError("no provider call"); });
            agent.registerTool(new TranscriptionTool("test-only",root.toString(),true));
            agent.registerCronTool(cron);
            var field = com.jclaw.agent.AgentLoop.class.getDeclaredField("toolRegistry");
            field.setAccessible(true);
            var registry = (ToolRegistry)field.get(agent);
            for (Tool tool : registry.getAllTools()) {
                var result = registry.executeWithContext(tool.name(),Map.of(),"cli","test","s","c",Set.of(),ExecutionContext.none());
                if ("clear_skill".equals(tool.name())) assertFalse(result.isError());
                else assertTrue(result.isError() && result.forLLM().contains("capabilit"),tool.name());
            }
        } finally {
            if (agent != null) agent.shutdown();
            cron.shutdown();
            System.setProperty("user.home",home);
        }
    }

    @Test void sharedChildrenCannotMultiplyBudgetAndIndependentRequestDoesNotResetIt() throws Exception {
        var policy = new ActionPolicy(null,null,new ActionPolicy.BudgetPolicy(10,Map.of(),"deny"),null,null);
        var registry = new ToolRegistry(null,new ActionPolicyEngine(policy));
        AtomicInteger executed = new AtomicInteger();
        registry.register(new Tool() {
            public String name() { return "read_file"; }
            public String description() { return "stub"; }
            public Map<String,Object> parameters() { return Map.of(); }
            public ToolResult execute(Map<String,Object> args) { executed.incrementAndGet(); return ToolResult.success("ok"); }
        });
        var request = ExecutionContext.none().request();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i=0;i<30;i++) futures.add(pool.submit(() -> registry.executeWithContext("read_file",Map.of(),"cli","same",request.child())));
            for (var future : futures) future.get(10,TimeUnit.SECONDS);
        }
        assertEquals(10, executed.get());
        assertFalse(registry.executeWithContext("read_file",Map.of(),"cli","same",ExecutionContext.none().request()).isError());
        assertTrue(registry.executeWithContext("read_file",Map.of(),"cli","same",request).isError());
        assertEquals(11, executed.get());
    }
}
