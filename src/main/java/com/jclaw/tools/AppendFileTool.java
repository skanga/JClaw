package com.jclaw.tools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import static com.jclaw.util.TextUtils.asString;
import static com.jclaw.util.TextUtils.hasText;

/**
 * Append content to the end of a file.
 */
public class AppendFileTool implements Tool {
    private final Path workspace;
    private final boolean restrictToWorkspace;

    public AppendFileTool(String workspace, boolean restrictToWorkspace) {
        this.workspace = Path.of(workspace).toAbsolutePath().normalize();
        this.restrictToWorkspace = restrictToWorkspace;
    }

    @Override
    public String name() {
        return "append_file";
    }

    @Override
    public String description() {
        return "Append content to the end of a file";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of(
                "path", Map.of(
                    "type", "string",
                    "description", "Path to file"
                ),
                "content", Map.of(
                    "type", "string",
                    "description", "Content to append"
                )
            ),
            "required", new String[]{"path", "content"}
        );
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        String pathArg = asString(args.get("path"));
        if (!hasText(pathArg)) {
            return ToolResult.error("path is required");
        }

        String content = asString(args.get("content"));
        if (content == null) {
            return ToolResult.error("content is required");
        }

        try {
            Path target = resolvePath(pathArg);
            if (restrictToWorkspace && !target.startsWith(workspace)) {
                return ToolResult.error("Path is outside working directory");
            }

            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            Files.writeString(
                target,
                content,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND
            );

            return ToolResult.silent("Appended to " + pathArg);
        } catch (Exception e) {
            return ToolResult.error("failed to append to file: " + e.getMessage(), e);
        }
    }

    private Path resolvePath(String pathArg) {
        Path path = Path.of(pathArg);
        if (path.isAbsolute()) {
            throw new IllegalArgumentException("absolute paths are not allowed");
        }
        return workspace.resolve(path).toAbsolutePath().normalize();
    }
}
