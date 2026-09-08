// src/main/java/com/jclaw/tools/ListDirTool.java
package com.jclaw.tools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;

import static com.jclaw.util.TextUtils.hasText;
import static com.jclaw.util.TextUtils.resolvePathInWorkspace;

public class ListDirTool implements Tool {
    private final Path workspace;
    private final boolean restrictToWorkspace;

    public ListDirTool(String workspace, boolean restrictToWorkspace) {
        this.workspace = Path.of(workspace).toAbsolutePath().normalize();
        this.restrictToWorkspace = restrictToWorkspace;
    }

    @Override
    public java.util.List<Path> filesystemTargets(Map<String, Object> args) {
        return java.util.List.of(resolvePathInWorkspace(com.jclaw.util.TextUtils.stringArg(args, "path"), workspace, restrictToWorkspace));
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
            String pathStr = args == null ? null : (String) args.get("path");
            if (!hasText(pathStr)) {
                return ToolResult.error("path is required and must be a string");
            }
            Path targetPath = resolvePathInWorkspace(pathStr, workspace, restrictToWorkspace);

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
}
