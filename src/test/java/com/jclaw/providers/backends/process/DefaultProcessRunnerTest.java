package com.jclaw.providers.backends.process;

import com.jclaw.runtime.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DefaultProcessRunnerTest {

    @Test
    void testRunCapturesStdoutAndNoStderr() throws Exception {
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
    void testRunUsesWorkingDirectoryWhenProvided() throws Exception {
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
    void testRunReturnsStderrForFailedCommand() throws Exception {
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
    void testRunCancelsBeforeExecution() {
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
}
