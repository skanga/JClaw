package com.jclaw.security;

import com.jclaw.agent.*;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.*;
import com.jclaw.skills.*;
import com.jclaw.tools.*;
import com.jclaw.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ReviewBoundaryRegressionTest {
    @TempDir Path root;

    @Test void filesystemDenyPreventsRealIo() throws Exception {
        Files.createDirectories(root.resolve("private"));
        Files.writeString(root.resolve("private/data.txt"), "secret fixture");
        var policy = new ActionPolicy(new ActionPolicy.FilesystemPolicy(List.of(root.toString()), List.of(root.resolve("private").toString())), null, null, null, null);
        ToolRegistry registry = new ToolRegistry(null, new ActionPolicyEngine(policy));
        registry.register(new ReadFileTool(root.toString(), true));
        assertTrue(registry.executeWithContext("read_file", Map.of("path", "private/data.txt"), "cli", "test", "s", "c", ExecutionContext.none()).isError());
    }

    @Test void shellOnlyOverlayPreservesOtherProtections() throws Exception {
        Path global = root.resolve("global.json"), workspace = root.resolve("workspace.json");
        new ActionPolicyLoader().save(global, new ActionPolicy(null, null, new ActionPolicy.BudgetPolicy(1, Map.of(), "deny"), new ActionPolicy.DryRunPolicy(true, true, true), null));
        Files.writeString(workspace, "{\"shell\":{\"deny\":[\"java\"]}}");
        var policy = new ActionPolicyLoader().load(global, workspace);
        assertTrue(policy.dryRun().enabled());
        assertEquals(1, policy.budget().maxActionsPerSession());
    }

    @Test void uninstallCannotDeleteSiblingDirectory() throws Exception {
        Path workspace = Files.createDirectories(root.resolve("workspace"));
        Files.createDirectories(workspace.resolve("skills"));
        Path memory = Files.createDirectories(workspace.resolve("memory"));
        Path sentinel = Files.writeString(memory.resolve("keep.txt"), "keep");
        assertThrows(Exception.class, () -> new SkillInstaller(workspace.toString()).uninstall("../memory"));
        assertTrue(Files.exists(sentinel));
    }

    @Test void skillLookupCannotEscapeItsRoot() throws Exception {
        Path workspace = Files.createDirectories(root.resolve("workspace"));
        Files.createDirectories(workspace.resolve("skills"));
        Path outside = Files.createDirectories(root.resolve("external"));
        Files.writeString(outside.resolve("SKILL.md"), "outside fixture");
        var tool = new UseSkillTool(new SkillsLoader(workspace.toString(), null, null));
        assertTrue(tool.execute(Map.of("skill", "../../external")).isError());
    }

    @Test void transcriptionRequiresMediaCapability() {
        AtomicInteger calls = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register(new Tool() {
            public String name() { return "transcribe_audio"; }
            public String description() { return "local stub"; }
            public Map<String,Object> parameters() { return Map.of(); }
            public ToolResult execute(Map<String,Object> args) { calls.incrementAndGet(); return ToolResult.success("ok"); }
        });
        assertTrue(registry.executeWithContext("transcribe_audio", Map.of(), "cli", "test", "s", "c", Set.of("read"), ExecutionContext.none()).isError());
        assertEquals(0, calls.get());
        assertFalse(registry.executeWithContext("transcribe_audio", Map.of(), "cli", "test", "s", "c", Set.of("media"), ExecutionContext.none()).isError());
        assertEquals(1, calls.get());
    }

    @Test void distinctSessionsStayIsolatedAfterRestart() {
        var sessions = new SessionManager(root.toString());
        sessions.addMessage("cli:a/b", new Message("user", "first"));
        sessions.addMessage("cli:a_b", new Message("user", "second"));
        var loaded = new SessionManager(root.toString());
        assertEquals(List.of("first"), loaded.getMessages("cli:a/b").stream().map(Message::content).toList());
        assertEquals(List.of("second"), loaded.getMessages("cli:a_b").stream().map(Message::content).toList());
    }

    @Test void longAndUnicodeMemoriesRemainDistinct() throws Exception {
        var store = new StructuredMemoryStore(root.toString());
        var capture = new MemoryCaptureService(store);
        String prefix = "remember " + "a".repeat(90);
        for (String content : List.of(prefix + " first", prefix + " second", "你好", "再见")) {
            capture.capture("general", content, 0.9, List.of());
            capture.capture("general", content, 0.9, List.of());
        }
        assertEquals(4, store.topItems(10).size());
    }

    @Test void eachRotatedAuditSegmentVerifies() throws Exception {
        Path audit = root.resolve("audit.jsonl");
        var logger = new AuditLogger(audit, 200, Clock.systemUTC(), 600);
        for (int i = 0; i < 5; i++) {
            logger.log("s", "read_file", "call-" + i, Map.of("path", "中文"), 1, true, null);
            assertTrue(new AuditVerifier().verify(audit).valid());
            Path backup = Path.of(audit + ".1");
            if (Files.exists(backup)) assertTrue(new AuditVerifier().verify(backup).valid());
        }
        assertTrue(Files.exists(Path.of(audit + ".1")));
    }
}
