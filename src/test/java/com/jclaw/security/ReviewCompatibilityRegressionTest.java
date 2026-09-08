package com.jclaw.security;

import com.jclaw.agent.*;
import com.jclaw.session.*;
import com.jclaw.skills.*;
import com.jclaw.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ReviewCompatibilityRegressionTest {
    @TempDir Path root;

    @Test void onlyExplicitPolicyFieldsOverrideAndInvalidValuesFail() throws Exception {
        Path global = root.resolve("global.json"), local = root.resolve("local.json");
        Files.writeString(global, "{\"dryRun\":{\"enabled\":true},\"budget\":{\"maxActionsPerSession\":3,\"maxActionsPerType\":{\"shell_exec\":1}}}");
        Files.writeString(local, "{\"dryRun\":{\"enabled\":false},\"budget\":{\"maxActionsPerType\":{\"write_file\":2}}}");
        var policy = new ActionPolicyLoader().load(global, local);
        assertFalse(policy.dryRun().enabled());
        assertEquals(3, policy.budget().maxActionsPerSession());
        assertEquals(1, policy.budget().maxActionsPerType().get("shell_exec"));
        assertEquals(2, policy.budget().maxActionsPerType().get("write_file"));
        for (String invalid : List.of("{\"dryRun\":null}", "{\"dryRun\":{\"enabled\":\"false\"}}", "{\"budget\":{\"bogus\":2}}", "{\"budget\":{\"maxActionsPerSession\":999999999999}}")) {
            Files.writeString(local, invalid);
            assertThrows(java.io.IOException.class, () -> new ActionPolicyLoader().load(global, local), invalid);
        }
    }

    @Test void legacySessionOwnershipSurvivesMigrationAndClearDoesNotAffectCollision() throws Exception {
        Files.createDirectories(root.resolve("sessions"));
        Path legacy = root.resolve("sessions/cli_a_b.json");
        JsonMappers.json().writeValue(legacy.toFile(), Map.of("key","cli:a/b","summary","old summary","messages",List.of(Map.of("role","user","content","old"))));
        var sessions = new SessionManager(root.toString());
        assertTrue(sessions.getMessages("cli:a_b").isEmpty());
        sessions.clearSession("cli:a_b");
        assertTrue(Files.exists(legacy));
        assertEquals("old", sessions.getMessages("cli:a/b").getFirst().content());
        sessions.saveSession("cli:a/b");
        assertTrue(Files.exists(legacy));
        assertTrue(Files.exists(root.resolve("sessions").resolve(SessionManager.sessionFilename("cli:a/b"))));
        sessions.clearSession("cli:a/b");
        assertTrue(new SessionManager(root.toString()).getMessages("cli:a/b").isEmpty());
    }

    @Test void caseAndUnicodeSessionKeysAreDistinct() {
        var sessions = new SessionManager(root.toString());
        var keys = List.of("cli:Case", "cli:case", "cli:你好", "cli:再见", "cli:" + "a".repeat(140), "cli:" + "a".repeat(139) + "b");
        for (String key : keys) sessions.addMessage(key, new Message("user", key));
        var loaded = new SessionManager(root.toString());
        for (String key : keys) assertEquals(List.of(key), loaded.getMessages(key).stream().map(Message::content).toList());
    }

    @Test void legacyMemoryIdsRemainUsableWithoutCollapsingDifferentFacts() throws Exception {
        var store = new StructuredMemoryStore(root.toString());
        store.put(new StructuredMemoryItem("old-id", "project", "Original fact", 0.1, List.of()));
        var service = new MemoryCaptureService(store);
        service.capture("project", "Original fact", 0.9, List.of());
        service.capture("project", "Original-fact", 0.9, List.of());
        assertEquals(2, store.topItems(10).size());
        assertNotNull(store.findById("old-id"));
        store.remove("old-id");
        assertEquals("Original-fact", store.topItems(10).getFirst().content());
    }

    @Test void invalidSkillNamesNeverDeleteOrLoad() throws Exception {
        Files.createDirectories(root.resolve("skills"));
        var installer = new SkillInstaller(root.toString());
        var loader = new SkillsLoader(root.toString(), null, null);
        for (String name : List.of("", ".", "..", "../x", "..\\x", "C:relative", "C:\\absolute", "\\\\server\\share", "name:stream", "NUL", "trailing.")) {
            assertThrows(Exception.class, () -> installer.uninstall(name), name);
            assertTrue(loader.findSkill(name).isEmpty(), name);
        }
    }

    @Test void failedRotationKeepsTheExistingChain() throws Exception {
        Path audit = root.resolve("audit.jsonl");
        var logger = new AuditLogger(audit, 200, Clock.systemUTC(), 600);
        logger.log("s", "read_file", "1", Map.of(), 1, true, null);
        Files.createDirectories(Path.of(audit + ".1"));
        Files.writeString(Path.of(audit + ".1/keep"), "prevent replacement");
        logger.log("s", "read_file", "2", Map.of(), 1, true, null);
        assertTrue(new AuditVerifier().verify(audit).valid());
        assertEquals(2, new AuditVerifier().verify(audit).entriesChecked());
    }
}
