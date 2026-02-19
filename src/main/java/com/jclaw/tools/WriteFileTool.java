// src/main/java/com/jclaw/tools/WriteFileTool.java
package com.jclaw.tools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public class WriteFileTool implements Tool {
    private final Path workspace;
    private final boolean restrictToWorkspace;

    public WriteFileTool(String workspace, boolean restrictToWorkspace) {
        this.workspace = Path.of(workspace).toAbsolutePath().normalize();
        this.restrictToWorkspace = restrictToWorkspace;
    }

    @Override
    public String name() {
        return "write_file";
    }

    @Override
    public String description() {
        return "Write content to a file (creates or overwrites)";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of(
                "path", Map.of(
                    "type", "string",
                    "description", "Path to file relative to workspace"
                ),
                "content", Map.of(
                    "type", "string",
                    "description", "Content to write"
                )
            ),
            "required", new String[]{"path", "content"}
        );
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        try {
            String pathStr = stringArg(args, "path");
            if (pathStr == null || pathStr.isBlank()) {
                return ToolResult.error("path is required and must be a string");
            }

            String content = stringArg(args, "content");
            if (content == null) {
                return ToolResult.error("content is required and must be a string");
            }

            Path targetPath = resolvePath(pathStr);

            if (restrictToWorkspace && !targetPath.startsWith(workspace)) {
                return ToolResult.error("Path is outside working directory");
            }

            Files.createDirectories(targetPath.getParent());
            Files.writeString(targetPath, content);

            return ToolResult.silent("File written successfully: " + pathStr);
        } catch (Exception e) {
            return ToolResult.error("Failed to write file: " + e.getMessage());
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
