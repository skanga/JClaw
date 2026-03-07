package com.jclaw.cli;

import com.jclaw.config.ConfigLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class CommandHandlerTest {
    @Test
    void onboardCreatesDefaultConfigAndWorkspace(@TempDir Path homeDir) throws Exception {
        withQuietProperty("false", () -> runWithHome(homeDir, null, out -> {
            CommandHandler.onboard();

            Path configPath = homeDir.resolve(".jclaw/config.json");
            Path policyPath = homeDir.resolve(".jclaw/policy.json");
            assertTrue(Files.exists(configPath), "Config should be created");
            assertTrue(Files.exists(policyPath), "Policy should be created");

            String output = out.toString(StandardCharsets.UTF_8);
            assertTrue(output.contains("JClaw is ready!"));
            assertTrue(output.contains("1. Add your API key"));

            Path workspace = homeDir.resolve(".jclaw/workspace");
            assertTrue(Files.exists(workspace.resolve("AGENT.md")));
            assertTrue(Files.exists(workspace.resolve("sessions")));
            assertTrue(Files.exists(workspace.resolve("memory")));
            assertTrue(Files.exists(workspace.resolve("skills")));
            assertDoesNotThrow(() -> ConfigLoader.load(configPath));
        }));
    }

    @Test
    void onboardFallsBackToEmptyWorkspaceWhenTemplatesMissing(@TempDir Path homeDir) throws Exception {
        Path emptyWorkspaceSource = homeDir.resolve("empty-user-dir");
        Files.createDirectories(emptyWorkspaceSource);

        runWithUserDirs(homeDir, emptyWorkspaceSource, null, out -> {
            CommandHandler.onboard();

            Path configPath = homeDir.resolve(".jclaw/config.json");
            Path policyPath = homeDir.resolve(".jclaw/policy.json");
            assertTrue(Files.exists(configPath), "Config should be created");
            assertTrue(Files.exists(policyPath), "Policy should be created");

            Path workspace = homeDir.resolve(".jclaw/workspace");
            assertTrue(Files.exists(workspace.resolve("sessions")));
            assertTrue(Files.exists(workspace.resolve("memory")));
            assertTrue(Files.exists(workspace.resolve("skills")));
            assertTrue(Files.exists(workspace.resolve("AGENT.md")));
        });
    }

    @Test
    void onboardAbortsWhenExistingConfigNotOverwritten(@TempDir Path homeDir) throws Exception {
        Path configPath = homeDir.resolve(".jclaw/config.json");
        Files.createDirectories(configPath.getParent());
        String priorBody = "{ \"agents\": {\"defaults\": {\"workspace\": \"~/.jclaw/workspace\",\"provider\":\"anthropic\",\"model\":\"claude\",\"max_tokens\":8192,\"max_tool_iterations\":20,\"temperature\":0.7,\"restrict_to_workspace\":true}}}";
        Files.writeString(configPath, priorBody);

        withQuietProperty("false", () -> runWithHome(homeDir, "n\n", out -> {
            CommandHandler.onboard();
            String output = out.toString(StandardCharsets.UTF_8);
            assertTrue(output.contains("Config already exists"));
            assertTrue(output.contains("Overwrite? (y/n):"));
            assertTrue(output.contains("Aborted."));
        }));

        assertEquals(priorBody, Files.readString(configPath));
    }

    @Test
    void onboardOverwritesWhenUserConfirms(@TempDir Path homeDir) throws Exception {
        Path configPath = homeDir.resolve(".jclaw/config.json");
        Files.createDirectories(configPath.getParent());
        String priorBody = "{ \"agents\": {\"defaults\": {\"workspace\": \"~/.jclaw/old\",\"provider\":\"anthropic\",\"model\":\"claude\",\"max_tokens\":1,\"max_tool_iterations\":1,\"temperature\":0.1,\"restrict_to_workspace\":true}}}";
        Files.writeString(configPath, priorBody);

        withQuietProperty("false", () -> runWithHome(homeDir, "y\n", out -> {
            CommandHandler.onboard();
            String output = out.toString(StandardCharsets.UTF_8);
            assertTrue(output.contains("JClaw is ready!"));
        }));

        String newConfig = Files.readString(configPath);
        assertNotEquals(priorBody, newConfig);
    }

    @Test
    void onboardSuppressesPromptOutputWhenTestQuietEnabled(@TempDir Path homeDir) throws Exception {
        String previous = System.getProperty("jclaw.test.quiet");
        try {
            System.setProperty("jclaw.test.quiet", "true");
            runWithHome(homeDir, null, out -> {
                CommandHandler.onboard();
                assertEquals("", out.toString(StandardCharsets.UTF_8));
            });
        } finally {
            if (previous == null) {
                System.clearProperty("jclaw.test.quiet");
            } else {
                System.setProperty("jclaw.test.quiet", previous);
            }
        }
    }

    @FunctionalInterface
    private interface ThrowingConsumer<T> {
        void accept(T value) throws Exception;
    }

    private void runWithHome(Path homeDir, String stdin, ThrowingConsumer<ByteArrayOutputStream> test)
        throws Exception {
        String previousHome = System.getProperty("user.home");
        var previousIn = System.in;
        var previousOut = System.out;
        var previousErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayInputStream in = stdin == null
            ? new ByteArrayInputStream(new byte[0])
            : new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8));

        try {
            System.setProperty("user.home", homeDir.toString());
            System.setIn(in);
            System.setOut(new PrintStream(out));
            System.setErr(new PrintStream(out));
            test.accept(out);
        } finally {
            System.setProperty("user.home", previousHome);
            System.setIn(previousIn);
            System.setOut(previousOut);
            System.setErr(previousErr);
        }
    }

    private void runWithUserDirs(
        Path homeDir,
        Path userDir,
        String stdin,
        ThrowingConsumer<ByteArrayOutputStream> test
    ) throws Exception {
        String previousHome = System.getProperty("user.home");
        String previousUserDir = System.getProperty("user.dir");
        var previousIn = System.in;
        var previousOut = System.out;
        var previousErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayInputStream in = stdin == null
            ? new ByteArrayInputStream(new byte[0])
            : new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8));

        try {
            System.setProperty("user.home", homeDir.toString());
            System.setProperty("user.dir", userDir.toString());
            System.setIn(in);
            System.setOut(new PrintStream(out));
            System.setErr(new PrintStream(out));
            test.accept(out);
        } finally {
            System.setProperty("user.home", previousHome);
            if (previousUserDir == null) {
                System.clearProperty("user.dir");
            } else {
                System.setProperty("user.dir", previousUserDir);
            }
            System.setIn(previousIn);
            System.setOut(previousOut);
            System.setErr(previousErr);
        }
    }

    private void withQuietProperty(String value, ThrowingRunnable action) throws Exception {
        String previous = System.getProperty("jclaw.test.quiet");
        try {
            if (value == null) {
                System.clearProperty("jclaw.test.quiet");
            } else {
                System.setProperty("jclaw.test.quiet", value);
            }
            action.run();
        } finally {
            if (previous == null) {
                System.clearProperty("jclaw.test.quiet");
            } else {
                System.setProperty("jclaw.test.quiet", previous);
            }
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
