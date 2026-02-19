// src/main/java/com/jclaw/tools/ReadFileTool.java
package com.jclaw.tools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public class ReadFileTool implements Tool {
    private final Path workspace;
    private final boolean restrictToWorkspace;

    public ReadFileTool(String workspace, boolean restrictToWorkspace) {
        this.workspace = Path.of(workspace).toAbsolutePath().normalize();
        this.restrictToWorkspace = restrictToWorkspace;
    }

    @Override
    public String name() {
        return "read_file";
    }

    @Override
    public String description() {
        return "Read contents of a file";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of(
                "path", Map.of(
                    "type", "string",
                    "description", "Path to file relative to workspace"
                )
            ),
            "required", new String[]{"path"}
        );
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        try {
            String pathStr = stringArg(args, "path");
            if (pathStr == null || pathStr.isBlank()) {
                return ToolResult.error("path is required and must be a string");
            }

            Path targetPath = resolvePath(pathStr);

            if (restrictToWorkspace && !targetPath.startsWith(workspace)) {
                return ToolResult.error("Path is outside working directory");
            }

            if (!Files.exists(targetPath)) {
                return ToolResult.error("File not found: " + pathStr);
            }

            if (Files.isDirectory(targetPath)) {
                return ToolResult.error("Path is a directory, not a file");
            }

            String content = Files.readString(targetPath);
            return ToolResult.success(content);
        } catch (Exception e) {
            return ToolResult.error("Failed to read file: " + e.getMessage());
        }
    }

    private Path resolvePath(String pathStr) {
        Path path = Path.of(pathStr);
        if (path.isAbsolute()) {
            throw new IllegalArgumentException("absolute paths are not allowed");
        }
        return workspace.resolve(path).toAbsolutePath().normalize();
    }

    private static String stringArg(Map<String, Object> args, String key) {
        if (args == null) {
            return null;
        }
        Object value = args.get(key);
        return value instanceof String ? (String) value : null;
    }
}
