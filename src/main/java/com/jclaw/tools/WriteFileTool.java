// src/main/java/com/jclaw/tools/WriteFileTool.java
package com.jclaw.tools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static com.jclaw.util.TextUtils.hasText;
import static com.jclaw.util.TextUtils.resolvePathInWorkspace;
import static com.jclaw.util.TextUtils.stringArg;

public class WriteFileTool implements Tool {
    private final Path workspace;
    private final boolean restrictToWorkspace;

    public WriteFileTool(String workspace, boolean restrictToWorkspace) {
        this.workspace = Path.of(workspace).toAbsolutePath().normalize();
        this.restrictToWorkspace = restrictToWorkspace;
    }

    @Override
    public java.util.List<Path> filesystemTargets(Map<String, Object> args) {
        return java.util.List.of(resolvePathInWorkspace(stringArg(args, "path"), workspace, restrictToWorkspace));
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
            if (!hasText(pathStr)) {
                return ToolResult.error("path is required and must be a string");
            }

            String content = stringArg(args, "content");
            if (content == null) {
                return ToolResult.error("content is required and must be a string");
            }

            Path targetPath = resolvePathInWorkspace(pathStr, workspace, restrictToWorkspace);

            Files.createDirectories(targetPath.getParent());
            Files.writeString(targetPath, content);

            return ToolResult.silent("File written successfully: " + pathStr);
        } catch (Exception e) {
            return ToolResult.error("Failed to write file: " + e.getMessage());
        }
    }
}
