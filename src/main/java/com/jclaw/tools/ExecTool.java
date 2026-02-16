// src/main/java/com/jclaw/tools/ExecTool.java
package com.jclaw.tools;

import com.jclaw.runtime.ExecutionContext;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ExecTool implements Tool {
    private final Path workspace;
    private final boolean restrictToWorkspace;

    // Dangerous command patterns to block (matches Go implementation)
    private static final Pattern[] DANGEROUS_PATTERNS = {
        Pattern.compile("\\brm\\s+-[rf]{1,2}\\b"),           // rm -r, rm -f, rm -rf
        Pattern.compile("\\bdel\\s+/[fq]\\b"),               // del /f, del /q (Windows)
        Pattern.compile("\\brmdir\\s+/s\\b"),                // rmdir /s (Windows)
        Pattern.compile("\\b(format|mkfs|diskpart)\\b\\s"), // Disk wiping (must have space after)
        Pattern.compile("\\bdd\\s+if="),                     // dd command
        Pattern.compile(">\\s*/dev/sd[a-z]\\b"),             // Writes to disk devices
        Pattern.compile("\\b(shutdown|reboot|poweroff)\\b"), // System control
        Pattern.compile(":\\(\\)\\s*\\{.*\\};\\s*:")         // Fork bomb
    };
    private static final Pattern ABSOLUTE_PATH_PATTERN =
        Pattern.compile("[A-Za-z]:\\\\[^\\s\"']+|/[^\\s\"']+");

    public ExecTool(String workspace, boolean restrictToWorkspace) {
        this.workspace = Path.of(workspace).toAbsolutePath().normalize();
        this.restrictToWorkspace = restrictToWorkspace;
    }

    @Override
    public String name() {
        return "exec";
    }

    @Override
    public String description() {
        return "Execute a shell command";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of(
                "command", Map.of(
                    "type", "string",
                    "description", "Shell command to execute"
                ),
                "working_dir", Map.of(
                    "type", "string",
                    "description", "Working directory (optional, defaults to workspace)"
                )
            ),
            "required", new String[]{"command"}
        );
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        return execute(args, ExecutionContext.none());
    }

    @Override
    public ToolResult execute(Map<String, Object> args, ExecutionContext context) {
        ExecutionContext requestContext = context == null ? ExecutionContext.none() : context;
        try {
            requestContext.throwIfCancelled();

            String command = (String) args.get("command");
            if (command == null || command.isBlank()) {
                return ToolResult.error("command is required");
            }

            // Safety check: block dangerous commands (case-insensitive, matches Go)
            String commandLower = command.toLowerCase();
            for (Pattern pattern : DANGEROUS_PATTERNS) {
                if (pattern.matcher(commandLower).find()) {
                    return ToolResult.error("Command blocked by safety guard (dangerous pattern detected)");
                }
            }

            // Handle optional working_dir parameter
            String workingDir = (String) args.get("working_dir");
            Path workDir = workspace;
            if (workingDir != null && !workingDir.isBlank()) {
                workDir = workspace.resolve(workingDir).toAbsolutePath().normalize();
                if (restrictToWorkspace && !workDir.startsWith(workspace)) {
                    return ToolResult.error("Working directory is outside workspace");
                }
            }

            String guardError = guardCommand(command);
            if (guardError != null) {
                return ToolResult.error(guardError);
            }

            ProcessBuilder pb = new ProcessBuilder();
            pb.directory(workDir.toFile());

            // Platform-specific shell invocation (matches Go: PowerShell on Windows)
            if (System.getProperty("os.name").toLowerCase().contains("win")) {
                pb.command("powershell", "-NoProfile", "-NonInteractive", "-Command", command);
            } else {
                pb.command("sh", "-c", command);
            }

            pb.redirectErrorStream(true);
            Process process = pb.start();

            // Read output on a separate thread so wait/cancellation loop is not blocked on stream reads.
            StringBuilder output = new StringBuilder();
            Thread outputReader = Thread.ofVirtual().start(() -> {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        synchronized (output) {
                            output.append(line).append("\n");
                        }
                    }
                } catch (Exception ignored) {
                    // Stream closes naturally on process termination/cancellation.
                }
            });

            // Wait for completion with timeout (60s matches Go), while honoring cancellation.
            long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            boolean finished = false;
            while (System.nanoTime() < deadlineNanos) {
                if (requestContext.isCancelled()) {
                    process.destroyForcibly();
                    return ToolResult.error("Command cancelled: " + requestContext.cancellationReason());
                }
                finished = process.waitFor(200, TimeUnit.MILLISECONDS);
                if (finished) {
                    break;
                }
            }

            if (!finished) {
                process.destroyForcibly();
                return ToolResult.error("Command timed out after 60 seconds");
            }
            try {
                outputReader.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }

            int exitCode = process.exitValue();
            String result;
            synchronized (output) {
                result = output.toString();
            }

            // Truncate output to 10000 chars (matches Go)
            if (result.length() > 10000) {
                int truncated = result.length() - 10000;
                result = result.substring(0, 10000) +
                    String.format("\n... (truncated, %d more chars)", truncated);
            }

            if (exitCode != 0) {
                return ToolResult.error("Command failed with exit code " + exitCode + "\n" + result);
            }

            return ToolResult.success(result);
        } catch (CancellationException e) {
            return ToolResult.error("Command cancelled: " + e.getMessage());
        } catch (Exception e) {
            return ToolResult.error("Failed to execute command: " + e.getMessage());
        }
    }

    private String guardCommand(String command) {
        if (!restrictToWorkspace) {
            return null;
        }

        if (command.contains("..\\") || command.contains("../")) {
            return "Command blocked by safety guard (path traversal detected)";
        }

        Matcher matcher = ABSOLUTE_PATH_PATTERN.matcher(command);
        while (matcher.find()) {
            String rawPath = matcher.group();
            // Windows command switches such as "/c" are not filesystem paths.
            if (rawPath.matches("/[A-Za-z]")) {
                continue;
            }
            Path absolute;
            try {
                absolute = Path.of(rawPath).toAbsolutePath().normalize();
            } catch (Exception ignored) {
                continue;
            }

            if (!absolute.startsWith(workspace)) {
                return "Command blocked by safety guard (path outside workspace)";
            }
        }

        return null;
    }
}
