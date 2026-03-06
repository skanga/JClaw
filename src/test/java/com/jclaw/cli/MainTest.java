package com.jclaw.cli;

import com.jclaw.Main;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MainTest {

    @Test
    void printHelpWhenNoArgsProvided() {
        CliCapture output = captureMainOutput();

        assertTrue(output.stdout().contains("Usage: jclaw <command>"));
        assertTrue(output.stdout().contains("Commands:"));
    }

    @Test
    void printVersionForVersionCommands() {
        CliCapture output = captureMainOutput("version");
        assertEquals("jclaw " + Main.VERSION, output.stdout().trim());

        CliCapture aliasOutput = captureMainOutput("-v");
        assertEquals("jclaw " + Main.VERSION, aliasOutput.stdout().trim());
    }

    @Test
    void printUnknownCommandHelpAndError() {
        CliCapture output = captureMainOutput("does-not-exist");

        assertTrue(output.stdout().contains("Commands:"));
        assertEquals("Command failed: Unknown command: does-not-exist", output.stderr().trim());
    }

    @Test
    void printSkillsHelpFromMainDispatch() {
        CliCapture output = captureMainOutput("skills");

        assertTrue(output.stdout().contains("skills list"));
        assertTrue(output.stdout().contains("skills install <github-repo>"));
    }

    @Test
    void printCronHelpFromMainDispatch() {
        CliCapture output = captureMainOutput("cron");

        assertTrue(output.stdout().contains("cron list"));
        assertTrue(output.stdout().contains("cron add"));
    }

    @Test
    void printAuthHelpFromMainDispatch() {
        CliCapture output = captureMainOutput("auth");

        assertTrue(output.stdout().contains("auth status"));
        assertTrue(output.stdout().contains("auth login --provider"));
    }

    @Test
    void printMigrateDryRunFromMainDispatch(@TempDir Path temp) throws Exception {
        String sourceWorkspace = "source-workspace";

        Path sourceHome = temp.resolve("source");
        Path targetHome = temp.resolve("target");
        Path sourceWorkspaceDir = sourceHome.resolve(sourceWorkspace);
        Files.createDirectories(sourceWorkspaceDir.resolve("cron"));
        Files.writeString(sourceWorkspaceDir.resolve("HEARTBEAT.md"), "heartbeat");

        Config config = Config.createDefault().withAgents(new Config.AgentsConfig(
            new Config.AgentDefaults(
                sourceWorkspaceDir.toString(),
                true,
                "anthropic",
                "claude-3-5-sonnet-20241022",
                8192,
                0.7,
                20
            )
        ));
        Files.createDirectories(sourceHome.resolve("config.json").getParent());
        ConfigLoader.save(sourceHome.resolve("config.json"), config);

        CliCapture output = captureMainOutputWithStdin(
            "y\n",
            null,
            "migrate",
            "--dry-run",
            "--source-home",
            sourceHome.toString(),
            "--target-home",
            targetHome.toString()
        );

        assertTrue(output.stdout().contains("DRY RUN: would copy"));
        assertTrue(output.stdout().contains("Migration dry run complete"));
    }

    @Test
    void statusCommandDispatchUsesStatusOutput(@TempDir Path home) throws Exception {
        Path configDir = home.resolve(".jclaw");
        Files.createDirectories(configDir);
        Path workspace = home.resolve("runtime-workspace");
        Files.createDirectories(workspace);

        Config config = Config.createDefault().withAgents(new Config.AgentsConfig(
            new Config.AgentDefaults(
                workspace.toString(),
                true,
                "anthropic",
                "claude-3-5-sonnet-20241022",
                8192,
                0.7,
                20
            )
        ));
        ConfigLoader.save(configDir.resolve("config.json"), config);

        CliCapture output = captureMainOutput(home, "status");

        assertTrue(output.stdout().contains("Config: " + configDir.resolve("config.json")));
        assertTrue(output.stdout().contains("Workspace: " + workspace));
        assertTrue(output.stdout().contains("Provider auth:"));
    }

    @Test
    void statusCommandRequiresExistingConfig(@TempDir Path home) {
        CliCapture output = captureMainOutput(home, "status");

        assertTrue(output.stdout().contains("Config missing: "));
        assertTrue(output.stdout().contains(".jclaw\\config.json") || output.stdout().contains(".jclaw/config.json"));
    }

    private CliCapture captureMainOutput(String... args) {
        return captureMainOutput(null, args);
    }

    private CliCapture captureMainOutput(Path home, String... args) {
        return captureMainOutputWithStdin(null, home, args);
    }

    private CliCapture captureMainOutputWithStdin(String input, Path home, String... args) {
        String previousHome = System.getProperty("user.home");
        var previousIn = System.in;
        var previousOut = System.out;
        var previousErr = System.err;

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        ByteArrayInputStream stdin = input == null ? null : new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8));

        try {
            if (home != null) {
                System.setProperty("user.home", home.toString());
            }
            if (stdin == null) {
                System.setIn(new ByteArrayInputStream(new byte[0]));
            } else {
                System.setIn(stdin);
            }
            System.setOut(new PrintStream(out));
            System.setErr(new PrintStream(err));

            Main.main(args);
        } finally {
            if (previousHome == null) {
                System.clearProperty("user.home");
            } else {
                System.setProperty("user.home", previousHome);
            }
            System.setIn(previousIn);
            System.setOut(previousOut);
            System.setErr(previousErr);
        }

        return new CliCapture(out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private record CliCapture(String stdout, String stderr) {}
}
