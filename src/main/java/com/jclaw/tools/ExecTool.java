package com.jclaw.tools;

import com.jclaw.runtime.ExecutionContext;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

public class ExecTool implements Tool {
    private final Path workspace;
    private final boolean restrictToWorkspace;
    private static final int MAX_COMMAND_LENGTH = 8192;
    private static final int MAX_COMMAND_ARGS = 32;
    private static final int MAX_ARG_LENGTH = 256;
    private static final int MAX_OUTPUT_CHARS = 12000;
    private static final long DEFAULT_TIMEOUT_MS = TimeUnit.SECONDS.toMillis(60);
    private static final Pattern CONTROL_CHAR_PATTERN = Pattern.compile("[&|;<>`$]");
    private static final Pattern PATH_TRAVERSAL_PATTERN = Pattern.compile("(^|[\\\\/])\\.\\.(?:[\\\\/]|$)");
    private static final boolean WINDOWS = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
    private static final Set<String> BLOCKED_FIND_FLAGS = Set.of(
        "-exec",
        "-execdir",
        "-ok",
        "-okdir",
        "-delete",
        "-fprintf",
        "-fprint",
        "-fprint0",
        "-fls",
        "-fprintx",
        "-fprint0x"
    );

    private static final Set<String> ALLOWED_UNIX_COMMANDS = Set.of(
        "echo",
        "ls",
        "cat",
        "pwd",
        "date",
        "head",
        "tail",
        "wc",
        "printf",
        "find",
        "sleep"
    );
    private static final Set<String> ALLOWED_WINDOWS_COMMANDS = Set.of(
        "cmd",
        "echo",
        "dir",
        "type",
        "findstr",
        "ping"
    );
    private static final Set<String> CMD_ALLOWED_SUBCOMMANDS = Set.of(
        "echo",
        "dir",
        "type",
        "ping",
        "findstr"
    );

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
        return "Execute a restricted shell command. Only a small allowlist is supported ("
                + allowedCommandsSummary() + ").";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of(
                "command", Map.of(
                    "type", "string",
                    "description", "Restricted shell command to execute (must use allowlisted commands)."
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

            if (args == null || !args.containsKey("command")) {
                return ToolResult.error("command is required");
            }
            Object commandValue = args.get("command");
            if (!(commandValue instanceof String)) {
                return ToolResult.error("command must be a string");
            }

            String command = ((String) commandValue).trim();
            String commandError = validateCommand(command);
            if (commandError != null) {
                return ToolResult.error(commandError);
            }
            List<String> commandTokens = splitCommand(command);
            if (commandTokens.isEmpty()) {
                return ToolResult.error("command is required");
            }
            commandError = validateCommandInternal(commandTokens);
            if (commandError != null) {
                return ToolResult.error(commandError);
            }

            // Handle optional working_dir parameter
            Object workingDirValue = args.get("working_dir");
            String workingDir = workingDirValue == null ? null : workingDirValue.toString();
            Path workDir = workspace;
            if (workingDir != null && !workingDir.isBlank()) {
                if (PATH_TRAVERSAL_PATTERN.matcher(workingDir).find()) {
                    return ToolResult.error("Working directory path contains traversal");
                }
                Path requestedWorkDir;
                try {
                    requestedWorkDir = Path.of(workingDir);
                } catch (Exception e) {
                    return ToolResult.error("Invalid working directory");
                }

                if (requestedWorkDir.isAbsolute()) {
                    return ToolResult.error("Absolute working directory is not allowed");
                }

                workDir = workspace.resolve(requestedWorkDir).toAbsolutePath().normalize();
                if (restrictToWorkspace && !workDir.startsWith(workspace)) {
                    return ToolResult.error("Working directory is outside workspace");
                }
            }

            ProcessBuilder pb = new ProcessBuilder(commandTokens);
            pb.directory(workDir.toFile());
            pb.redirectErrorStream(true);
            Process process = pb.start();

            StringBuilder output = new StringBuilder();
            AtomicLong droppedChars = new AtomicLong();
            Thread outputReader = Thread.ofVirtual().start(() -> readOutput(process, output, droppedChars));

            long timeoutMs = resolveTimeoutMs(requestContext);
            if (timeoutMs <= 0) {
                destroyProcessTree(process);
                return ToolResult.error("Command timed out");
            }

            boolean finished = waitForProcess(process, requestContext, timeoutMs);
            if (!finished) {
                destroyProcessTree(process);
                return ToolResult.error("Command timed out after " + timeoutMs + "ms");
            }

            try {
                outputReader.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }

            int exitCode = process.exitValue();
            String result;
            synchronized (output) {
                result = output.toString();
            }
            long dropped = droppedChars.get();
            if (dropped > 0) {
                result = result + String.format("\n... (truncated, %d more chars)", dropped);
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

    private long resolveTimeoutMs(ExecutionContext context) {
        long remaining = context == null ? DEFAULT_TIMEOUT_MS : context.remainingMillis();
        if (remaining <= 0L) {
            return 0L;
        }
        // Never run past request-level timeout or the hard default, whichever is sooner.
        return Math.min(DEFAULT_TIMEOUT_MS, remaining);
    }

    private boolean waitForProcess(Process process, ExecutionContext context, long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (true) {
            // Poll both cancellation and deadline on short intervals so callers can stop long-running commands promptly.
            if (context.isCancelled()) {
                destroyProcessTree(process);
                return false;
            }

            long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0L) {
                return false;
            }
            long waitMs = Math.min(remainingNanos / 1_000_000L, 200L);
            if (process.waitFor(waitMs, TimeUnit.MILLISECONDS)) {
                return true;
            }
        }
    }

    private void readOutput(Process process, StringBuilder output, AtomicLong droppedChars) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                synchronized (output) {
                    if (output.length() >= MAX_OUTPUT_CHARS) {
                        droppedChars.addAndGet(line.length() + 1);
                        continue;
                    }

                    int remaining = MAX_OUTPUT_CHARS - output.length();
                    if (line.length() + 1 <= remaining) {
                        output.append(line).append('\n');
                    } else {
                        int keep = Math.max(1, remaining - 1);
                        output.append(line, 0, keep);
                        output.append('\n');
                        droppedChars.addAndGet(line.length() - keep);
                    }
                }
            }
        } catch (Exception ignored) {
            // Stream closes naturally after process completes.
        }
    }

    private void destroyProcessTree(Process process) {
        try {
            ProcessHandle self = process.toHandle();
            self.descendants().forEach(handle -> {
                if (handle.isAlive()) {
                    handle.destroyForcibly();
                }
            });
            self.destroyForcibly();
        } catch (Exception e) {
            process.destroyForcibly();
        }
    }

    public String validateCommand(String command) {
        if (command == null) {
            return "command is required";
        }
        String trimmed = command.trim();
        if (trimmed.isBlank()) {
            return "command is required";
        }
        if (trimmed.length() > MAX_COMMAND_LENGTH) {
            return "command is too long";
        }
        if (CONTROL_CHAR_PATTERN.matcher(trimmed).find()) {
            return "Command blocked by safety guard (control characters are not allowed)";
        }
        List<String> tokens = splitCommand(trimmed);
        if (tokens.isEmpty()) {
            return "command is required";
        }
        return validateCommandInternal(tokens);
    }

    private String validateCommandInternal(List<String> tokens) {
        if (tokens.size() > MAX_COMMAND_ARGS) {
            return "Command blocked by safety guard (too many arguments)";
        }
        for (String token : tokens) {
            if (token.length() > MAX_ARG_LENGTH) {
                return "Command blocked by safety guard (argument too long)";
            }
        }

        boolean windows = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
        String executable = tokens.getFirst().toLowerCase(Locale.ROOT);

        if (windows) {
            if (!ALLOWED_WINDOWS_COMMANDS.contains(executable)) {
                return "Command blocked by safety guard (command not allowed): " + executable + ". Supported commands: " + allowedCommandsSummary();
            }
            if ("cmd".equals(executable)) {
                if (tokens.size() < 3 || !"/c".equalsIgnoreCase(tokens.get(1))) {
                    return "Command blocked by safety guard (cmd requires /c)";
                }
                String cmdExecutable = tokens.get(2).toLowerCase(Locale.ROOT);
                if (!CMD_ALLOWED_SUBCOMMANDS.contains(cmdExecutable)) {
                return "Command blocked by safety guard (unsupported cmd subcommand): " + cmdExecutable + ". Supported cmd subcommands: "
                    + String.join(", ", CMD_ALLOWED_SUBCOMMANDS.stream().sorted().toList());
                }
            }
            return validateWorkspaceArguments(tokens);
        }

        if (!ALLOWED_UNIX_COMMANDS.contains(executable)) {
            return "Command blocked by safety guard (command not allowed): " + executable + ". Supported commands: " + allowedCommandsSummary();
        }
        if ("find".equals(executable) && containsBlockedFindFlag(tokens)) {
            return "Command blocked by safety guard (find action flags are not allowed)";
        }
        return validateWorkspaceArguments(tokens);
    }

    private String validateWorkspaceArguments(List<String> tokens) {
        for (String token : tokens) {
            if (isShellOption(token)) {
                continue;
            }
            if (PATH_TRAVERSAL_PATTERN.matcher(token).find()) {
                return "Command blocked by safety guard (path traversal detected)";
            }
            if (!token.contains("://") && isAbsolutePath(token)) {
                try {
                    Path absolute = Path.of(token).toAbsolutePath().normalize();
                    if (!absolute.startsWith(workspace)) {
                        return "Command blocked by safety guard (path outside workspace)";
                    }
                } catch (Exception ignored) {
                    // Ignore non-path tokens that cannot be parsed as paths.
                }
            }
        }
        return null;
    }

    private boolean isShellOption(String token) {
        return token.startsWith("-") || (WINDOWS && token.startsWith("/")) || token.contains("=");
    }

    private boolean isAbsolutePath(String token) {
        try {
            Path p = Path.of(token);
            return p.isAbsolute();
        } catch (Exception e) {
            return false;
        }
    }

    private boolean containsBlockedFindFlag(List<String> tokens) {
        for (String token : tokens) {
            for (String blocked : BLOCKED_FIND_FLAGS) {
                // Match exact flag or forms like -exec: or -exec=
                if (token.equals(blocked) || token.startsWith(blocked + ":") || token.startsWith(blocked + "=")) {
                    return true;
                }
            }
        }
        return false;
    }

    private List<String> splitCommand(String command) {
        List<String> tokens = new ArrayList<>();
        if (command == null || command.isBlank()) {
            return tokens;
        }

        StringBuilder current = new StringBuilder();
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        boolean escaping = false;

        for (int i = 0; i < command.length(); i++) {
            char ch = command.charAt(i);
            if (escaping) {
                current.append(ch);
                escaping = false;
                continue;
            }

            if (!WINDOWS && !inSingleQuote && ch == '\\') {
                escaping = true;
                continue;
            }
            if (!inDoubleQuote && ch == '\'') {
                inSingleQuote = !inSingleQuote;
                continue;
            }
            if (!inSingleQuote && ch == '"') {
                inDoubleQuote = !inDoubleQuote;
                continue;
            }

            if (!inSingleQuote && !inDoubleQuote && Character.isWhitespace(ch)) {
                if (!current.isEmpty()) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
                continue;
            }

            current.append(ch);
        }

        if (!current.isEmpty()) {
            tokens.add(current.toString());
        }

        return tokens;
    }

    private static String allowedCommandsSummary() {
        return System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win")
                ? "cmd, echo, dir, type, findstr, ping"
                : "echo, ls, cat, pwd, date, head, tail, wc, printf, find, sleep";
    }
}
