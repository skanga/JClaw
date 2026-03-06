package com.jclaw.providers.backends.process;

import com.jclaw.runtime.ExecutionContext;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;

public class DefaultProcessRunner implements ProcessRunner {
    private static final int MAX_OUTPUT_CHARS = 1_024 * 1_024;
    private static final Duration HARD_TIMEOUT = Duration.ofMinutes(5);
    private final long hardTimeoutMillis;

    public DefaultProcessRunner() {
        this(HARD_TIMEOUT);
    }

    public DefaultProcessRunner(Duration hardTimeout) {
        Duration normalized = hardTimeout == null ? HARD_TIMEOUT : hardTimeout;
        long timeoutMillis = normalized.toMillis();
        if (timeoutMillis <= 0) {
            throw new IllegalArgumentException("hardTimeout must be > 0");
        }
        this.hardTimeoutMillis = timeoutMillis;
    }

    @Override
    public ProcessResult run(
        String command,
        List<String> args,
        String stdin,
        String workingDirectory,
        ExecutionContext context
    ) throws Exception {
        ExecutionContext effectiveContext = context == null ? ExecutionContext.none() : context;
        effectiveContext.throwIfCancelled();

        List<String> commandLine = new ArrayList<>();
        commandLine.add(command);
        if (args != null && !args.isEmpty()) {
            commandLine.addAll(args);
        }

        ProcessBuilder processBuilder = new ProcessBuilder(commandLine);
        if (workingDirectory != null && !workingDirectory.isBlank()) {
            processBuilder.directory(new File(workingDirectory));
        }

        Process process = processBuilder.start();
        if (stdin != null) {
            process.getOutputStream().write(stdin.getBytes(StandardCharsets.UTF_8));
        }
        process.getOutputStream().close();

        StringBuilder stdout = new StringBuilder();
        StringBuilder stderr = new StringBuilder();

        // Read both streams asynchronously so output does not block process completion.
        Thread stdoutReader = startReader(process.getInputStream(), stdout);
        Thread stderrReader = startReader(process.getErrorStream(), stderr);

        long hardDeadlineAtMillis = System.currentTimeMillis() + hardTimeoutMillis;
        boolean finished = false;
        while (!finished) {
            if (effectiveContext.isCancelled()) {
                process.destroyForcibly();
                throw new CancellationException(effectiveContext.cancellationReason());
            }

            long hardRemainingMillis = hardDeadlineAtMillis - System.currentTimeMillis();
            long contextRemainingMillis = effectiveContext.remainingMillis();
            long waitMillis = Math.min(200L, Math.min(hardRemainingMillis, contextRemainingMillis));
            if (waitMillis <= 0) {
                process.destroyForcibly();
                throw new CancellationException(
                    effectiveContext.remainingMillis() <= 0 ? effectiveContext.cancellationReason() : "process timeout exceeded"
                );
            }

            // Poll process completion with small waits to honor cancellation quickly.
            finished = process.waitFor(waitMillis, TimeUnit.MILLISECONDS);
        }

        try {
            stdoutReader.join(1_000);
            stderrReader.join(1_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("thread interrupted");
        }

        return new ProcessResult(process.exitValue(), stdout.toString(), stderr.toString());
    }

    private static Thread startReader(InputStream stream, StringBuilder destination) {
        return Thread.ofVirtual().start(() -> {
            try (BufferedReader bufferedReader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = bufferedReader.readLine()) != null) {
                    synchronized (destination) {
                        appendToBuffer(destination, line);
                        appendToBuffer(destination, "\n");
                    }
                }
            } catch (Exception ignored) {
                // Stream closes on process completion/cancellation.
            }
        });
    }

    private static void appendToBuffer(StringBuilder destination, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        if (destination.length() >= MAX_OUTPUT_CHARS) {
            return;
        }
        int remaining = MAX_OUTPUT_CHARS - destination.length();
        destination.append(text, 0, Math.min(text.length(), remaining));
    }
}
