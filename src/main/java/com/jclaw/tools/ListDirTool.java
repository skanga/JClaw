// src/main/java/com/jclaw/tools/ListDirTool.java
package com.jclaw.tools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;

public class ListDirTool implements Tool {
    private final Path workspace;
    private final boolean restrictToWorkspace;

    public ListDirTool(String workspace, boolean restrictToWorkspace) {
        this.workspace = Path.of(workspace).toAbsolutePath().normalize();
        this.restrictToWorkspace = restrictToWorkspace;
    }

    @Override
    public String name() {
        return "list_dir";
    }

    @Override
    public String description() {
        return "List contents of a directory";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of(
                "path", Map.of(
                    "type", "string",
                    "description", "Directory path relative to workspace"
                )
            ),
            "required", new String[]{"path"}
        );
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        try {
            String pathStr = (String) args.get("path");
            Path targetPath = resolvePath(pathStr);

            if (restrictToWorkspace && !targetPath.startsWith(workspace)) {
                return ToolResult.error("Path is outside working directory");
            }

            if (!Files.exists(targetPath)) {
                return ToolResult.error("Directory not found: " + pathStr);
            }

            if (!Files.isDirectory(targetPath)) {
                return ToolResult.error("Path is not a directory");
            }

            String listing;
            try (var entries = Files.list(targetPath)) {
                listing = entries
                    .map(p -> {
                        String name = p.getFileName().toString();
                        return Files.isDirectory(p) ? "DIR:  " + name : "FILE: " + name;
                    })
                    .sorted()
                    .collect(Collectors.joining("\n"));
            }

            return ToolResult.success(listing);
        } catch (Exception e) {
            return ToolResult.error("Failed to list directory: " + e.getMessage());
        }
    }

    private Path resolvePath(String pathStr) {
        Path path = Path.of(pathStr);
        if (path.isAbsolute()) {
            throw new IllegalArgumentException("absolute paths are not allowed");
        }
        return workspace.resolve(path).toAbsolutePath().normalize();
    }
}
