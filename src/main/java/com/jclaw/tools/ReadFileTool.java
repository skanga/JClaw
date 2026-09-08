// src/main/java/com/jclaw/tools/ReadFileTool.java
package com.jclaw.tools;

import com.jclaw.util.TextUtils;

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
    public java.util.List<Path> filesystemTargets(Map<String, Object> args) {
        return java.util.List.of(TextUtils.resolvePathInWorkspace(TextUtils.stringArg(args, "path"), workspace, restrictToWorkspace));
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
            String pathStr = TextUtils.stringArg(args, "path");
            if (pathStr == null || pathStr.isBlank()) {
                return ToolResult.error("path is required and must be a string");
            }

            Path targetPath = TextUtils.resolvePathInWorkspace(pathStr, workspace, restrictToWorkspace);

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
}
