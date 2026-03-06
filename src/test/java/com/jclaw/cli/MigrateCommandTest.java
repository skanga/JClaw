package com.jclaw.cli;

import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MigrateCommandTest {

    @Test
    void resolveWorkspaceFromConfigOrDefaultPrefersWorkspaceFromConfig(@TempDir Path home) throws Exception {
        Path configPath = home.resolve("config.json");
        Path workspacePath = home.resolve("custom-workspace");
        Path expectedWorkspace = workspacePath.toAbsolutePath();

        Config config = Config.createDefault().withAgents(new Config.AgentsConfig(
            new Config.AgentDefaults(
                workspacePath.toString(),
                true,
                "anthropic",
                "claude-3-5-sonnet-20241022",
                8192,
                0.7,
                20
            )
        ));
        ConfigLoader.save(configPath, config);

        Path actualWorkspace = MigrateCommand.resolveWorkspaceFromConfigOrDefault(
            home,
            configPath,
            home.resolve("fallback-workspace")
        );

        assertEquals(expectedWorkspace, actualWorkspace);
    }

    @Test
    void resolveWorkspaceFromConfigOrDefaultFallsBackToDefaultOnInvalidConfig(@TempDir Path home) throws Exception {
        Path configPath = home.resolve("config.json");
        Files.writeString(configPath, "{invalid-json");
        Path fallbackWorkspace = home.resolve("fallback-workspace");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        var previousOut = System.out;
        try {
            System.setOut(new PrintStream(out));
            Path resolvedWorkspace = MigrateCommand.resolveWorkspaceFromConfigOrDefault(
                home,
                configPath,
                fallbackWorkspace
            );
            assertEquals(fallbackWorkspace, resolvedWorkspace);
        } finally {
            System.setOut(previousOut);
        }

        String output = out.toString(StandardCharsets.UTF_8);
        assertTrue(output.contains("Warning: could not parse config"));
    }

    @Test
    void resolveMigrateWorkspaceDestinationUsesSourceDirectoryName() {
        Path targetHome = Path.of("target");
        Path sourceWorkspace = Path.of("source-workspace");

        assertEquals(targetHome.resolve("workspace"), MigrateCommand.resolveMigrateWorkspaceDestination(targetHome, null));
        assertEquals(
            targetHome.resolve("source-workspace"),
            MigrateCommand.resolveMigrateWorkspaceDestination(targetHome, sourceWorkspace)
        );
    }

    @Test
    void copyPathCopiesDirectoryTree(@TempDir Path home) throws Exception {
        Path source = home.resolve("source");
        Path target = home.resolve("target");
        Files.createDirectories(source.resolve("nested"));
        Files.writeString(source.resolve("root.txt"), "root");
        Files.writeString(source.resolve("nested").resolve("child.txt"), "child");

        try {
            MigrateCommand.copyPath(source, target, false);

            assertTrue(Files.exists(target.resolve("root.txt")));
            assertTrue(Files.exists(target.resolve("nested").resolve("child.txt")));
            assertEquals("root", Files.readString(target.resolve("root.txt")));
            assertEquals("child", Files.readString(target.resolve("nested").resolve("child.txt")));
        } finally {
            deleteRecursively(source);
            deleteRecursively(target);
        }
    }

    @Test
    void copyPathDryRunLeavesDestinationUntouched(@TempDir Path home) throws Exception {
        Path source = home.resolve("source");
        Path target = home.resolve("target");
        Files.createDirectories(source);
        Files.writeString(source.resolve("root.txt"), "root");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        var previousOut = System.out;
        try {
            System.setOut(new PrintStream(out));
            MigrateCommand.copyPath(source, target, true);

            assertTrue(out.toString(StandardCharsets.UTF_8).contains("DRY RUN: would copy"));
            assertTrue(Files.notExists(target.resolve("root.txt")));
        } finally {
            System.setOut(previousOut);
        }
    }

    private static void deleteRecursively(Path path) throws Exception {
        if (!Files.exists(path)) {
            return;
        }
        try (var stream = Files.walk(path)) {
            stream.sorted((a, b) -> b.compareTo(a)).forEach(entry -> {
                try {
                    Files.deleteIfExists(entry);
                } catch (Exception ignored) {
                }
            });
        }
    }
}
