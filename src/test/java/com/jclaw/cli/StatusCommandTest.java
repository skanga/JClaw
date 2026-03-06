package com.jclaw.cli;

import com.jclaw.Main;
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

class StatusCommandTest {

    @Test
    void statusPrintsConfigSummaryWhenConfigPresent(@TempDir Path workspace) throws Exception {
        Path home = workspace.resolve("home");
        Path configDir = home.resolve(".jclaw");
        Files.createDirectories(configDir);

        Path workspacePath = workspace.resolve("runtime-workspace");
        Files.createDirectories(workspacePath);
        Files.writeString(workspacePath.resolve("HEARTBEAT.md"), "heartbeat");
        Files.createDirectories(workspacePath.resolve("cron"));
        Files.writeString(workspacePath.resolve("cron/jobs.json"), "{}");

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
        )).withProviders(new Config.ProvidersConfig(
            null,
            new Config.ProviderInfo("openai-token", "https://api.openai.com", "token"),
            null,
            null,
            null,
            null,
            null,
            null,
            null
        ));
        ConfigLoader.save(configDir.resolve("config.json"), config);

        String output = runStatusWithHome(home);

        assertTrue(output.contains("jclaw " + Main.VERSION));
        assertTrue(output.contains("Config: " + configDir.resolve("config.json")));
        assertTrue(output.contains("Workspace: " + workspacePath));
        assertTrue(output.contains("Gateway: 127.0.0.1:8080"));
        assertTrue(output.contains("Provider auth:"));
        assertTrue(output.contains("  openai: key=set, method=token"));
        assertTrue(output.contains("Heartbeat file: " + workspacePath.resolve("HEARTBEAT.md") + " (present)"));
        assertTrue(output.contains("Cron store: " + workspacePath.resolve("cron/jobs.json") + " (present)"));
    }

    @Test
    void statusReportsMissingConfig(@TempDir Path home) {
        String output = runStatusWithHome(home);

        assertTrue(output.contains("Config missing: " + home.resolve(".jclaw").resolve("config.json")));
    }

    private String runStatusWithHome(Path home) {
        String previousHome = System.getProperty("user.home");
        var previousOut = System.out;
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        try {
            System.setProperty("user.home", home.toString());
            System.setOut(new PrintStream(out));
            StatusCommand.run();
        } finally {
            if (previousHome == null) {
                System.clearProperty("user.home");
            } else {
                System.setProperty("user.home", previousHome);
            }
            System.setOut(previousOut);
        }

        return out.toString(StandardCharsets.UTF_8);
    }
}
