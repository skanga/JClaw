package com.jclaw.providers.backends.process;

import com.jclaw.runtime.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultProcessRunnerTest {

    @Test
    void runCapturesStdoutAndNoStderr() throws Exception {
        DefaultProcessRunner runner = new DefaultProcessRunner();

        ProcessRunner.ProcessResult result = runner.run(
            "cmd",
            List.of("/c", "echo", "hello"),
            null,
            null,
            ExecutionContext.none()
        );

        assertEquals(0, result.exitCode());
        assertEquals("hello", result.stdout().trim());
        assertEquals("", result.stderr());
    }

    @Test
    void runUsesWorkingDirectoryWhenProvided() throws Exception {
        File tempDir = Files.createTempDirectory("jclaw-pr-test").toFile();
        try {
            DefaultProcessRunner runner = new DefaultProcessRunner();

            ProcessRunner.ProcessResult result = runner.run(
                "cmd",
                List.of("/c", "cd"),
                null,
                tempDir.getAbsolutePath(),
                ExecutionContext.none()
            );

            assertEquals(0, result.exitCode());
            assertEquals(tempDir.getAbsolutePath(), result.stdout().trim());
        } finally {
            tempDir.delete();
        }
    }

    @Test
    void runReturnsStderrForFailedCommand() throws Exception {
        DefaultProcessRunner runner = new DefaultProcessRunner();

        ProcessRunner.ProcessResult result = runner.run(
            "cmd",
            List.of("/c", "type", "does-not-exist"),
            null,
            null,
            ExecutionContext.none()
        );

        assertNotNull(result.stderr());
        assertEquals("", result.stdout());
        assertEquals(1, result.exitCode());
    }

    @Test
    void runCancelsBeforeExecution() {
        DefaultProcessRunner runner = new DefaultProcessRunner();
        ExecutionContext cancelled = ExecutionContext.cancellable();
        cancelled.cancel("unit test");

        assertThrows(CancellationException.class, () -> runner.run(
            "cmd",
            List.of("/c", "echo", "noop"),
            null,
            null,
            cancelled
        ));
    }

    @Test
    void runEnforcesHardTimeoutWhenContextHasNoDeadline() {
        DefaultProcessRunner runner = new DefaultProcessRunner(Duration.ofSeconds(1));
        CommandSpec longRunningCommand = longRunningCommand();

        long start = System.currentTimeMillis();
        CancellationException ex = assertThrows(CancellationException.class, () -> runner.run(
            longRunningCommand.command(),
            longRunningCommand.args(),
            null,
            null,
            ExecutionContext.none()
        ));

        long elapsed = System.currentTimeMillis() - start;
        assertTrue(elapsed < 5000L, "hard timeout should prevent hanging process");
        assertEquals("process timeout exceeded", ex.getMessage());
    }

    private static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase().contains("win");
    }

    private static CommandSpec longRunningCommand() {
        if (isWindows()) {
            return new CommandSpec("cmd", List.of("/c", "ping", "127.0.0.1", "-n", "10"));
        }
        return new CommandSpec("sh", List.of("-c", "sleep 5"));
    }

    private record CommandSpec(String command, List<String> args) {
    }
}
