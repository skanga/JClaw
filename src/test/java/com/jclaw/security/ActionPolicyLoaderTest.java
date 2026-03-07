package com.jclaw.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionPolicyLoaderTest {

    @Test
    void workspacePolicyOverridesGlobalPolicy(@TempDir Path tempDir) throws Exception {
        Path globalPath = tempDir.resolve("global-policy.json");
        Path workspacePath = tempDir.resolve("workspace-policy.json");
        Files.writeString(globalPath, """
            {
              "shell": {
                "allow": ["mvn", "git"]
              }
            }
            """);
        Files.writeString(workspacePath, """
            {
              "shell": {
                "deny": ["mvn"]
              }
            }
            """);

        ActionPolicy policy = new ActionPolicyLoader().load(globalPath, workspacePath);

        assertTrue(policy.shell().deny().contains("mvn"));
        assertTrue(policy.shell().allow().contains("git"));
    }

    @Test
    void invalidJsonFailsWithClearError(@TempDir Path tempDir) throws Exception {
        Path globalPath = tempDir.resolve("global-policy.json");
        Files.writeString(globalPath, "{ invalid");

        IOException error = assertThrows(IOException.class, () -> new ActionPolicyLoader().load(globalPath, null));

        assertTrue(error.getMessage().contains("Invalid policy"));
    }

    @Test
    void denyListWinsOverAllowList(@TempDir Path tempDir) throws Exception {
        Path globalPath = tempDir.resolve("global-policy.json");
        Files.writeString(globalPath, """
            {
              "shell": {
                "allow": ["mvn", "git"],
                "deny": ["mvn"]
              }
            }
            """);

        ActionPolicy policy = new ActionPolicyLoader().load(globalPath, null);

        assertTrue(policy.shell().deny().contains("mvn"));
        assertEquals(1, policy.shell().allow().size());
        assertTrue(policy.shell().allow().contains("git"));
    }
}
