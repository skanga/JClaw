// src/main/java/com/jclaw/tools/ExecTool.java
package com.jclaw.tools;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public class ExecTool implements Tool {
    private final Path workspace;
    private final boolean restrictToWorkspace;

    // Dangerous command patterns to block
    private static final Pattern[] DANGEROUS_PATTERNS = {
        Pattern.compile("rm\\s+-rf\\s+/"),
        Pattern.compile("rm\\s+-rf\\s+\\*"),
        Pattern.compile("format\\s+"),
        Pattern.compile("mkfs\\s+"),
        Pattern.compile("dd\\s+if="),
        Pattern.compile("shutdown"),
        Pattern.compile("reboot"),
        Pattern.compile("poweroff"),
        Pattern.compile(":\\(\\)\\{\\s*:\\|:&\\s*\\};:"), // fork bomb
        Pattern.compile("diskpart")
    };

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
                )
            ),
            "required", new String[]{"command"}
        );
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        try {
            String command = (String) args.get("command");

            // Safety check: block dangerous commands
            for (Pattern pattern : DANGEROUS_PATTERNS) {
                if (pattern.matcher(command).find()) {
                    return ToolResult.error("Command blocked by safety guard (dangerous pattern detected)");
                }
            }

            ProcessBuilder pb = new ProcessBuilder();
            pb.directory(workspace.toFile());

            // Platform-specific shell invocation
            if (System.getProperty("os.name").toLowerCase().contains("win")) {
                pb.command("cmd.exe", "/c", command);
            } else {
                pb.command("sh", "-c", command);
            }

            pb.redirectErrorStream(true);
            Process process = pb.start();

            // Read output
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append("\n");
                }
            }

            // Wait for completion with timeout
            boolean finished = process.waitFor(30, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return ToolResult.error("Command timed out after 30 seconds");
            }

            int exitCode = process.exitValue();
            String result = output.toString();

            if (exitCode != 0) {
                return ToolResult.error("Command failed with exit code " + exitCode + "\n" + result);
            }

            return ToolResult.success(result);
        } catch (Exception e) {
            return ToolResult.error("Failed to execute command: " + e.getMessage());
        }
    }
}
