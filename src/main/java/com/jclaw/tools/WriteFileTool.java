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
            String pathStr = (String) args.get("path");
            String content = (String) args.get("content");

            Path targetPath = workspace.resolve(pathStr).toAbsolutePath().normalize();

            if (restrictToWorkspace && !targetPath.startsWith(workspace)) {
                return ToolResult.error("Path is outside working directory");
            }

            Files.createDirectories(targetPath.getParent());
            Files.writeString(targetPath, content);

            return ToolResult.success("File written successfully: " + pathStr);
        } catch (Exception e) {
            return ToolResult.error("Failed to write file: " + e.getMessage());
        }
    }
}
