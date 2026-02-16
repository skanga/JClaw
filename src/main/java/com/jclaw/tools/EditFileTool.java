package com.jclaw.tools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Edit a file by replacing one unique text segment.
 */
public class EditFileTool implements Tool {
    private final Path workspace;
    private final boolean restrictToWorkspace;

    public EditFileTool(String workspace, boolean restrictToWorkspace) {
        this.workspace = Path.of(workspace).toAbsolutePath().normalize();
        this.restrictToWorkspace = restrictToWorkspace;
    }

    @Override
    public String name() {
        return "edit_file";
    }

    @Override
    public String description() {
        return "Edit a file by replacing old_text with new_text. old_text must appear exactly once.";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of(
                "path", Map.of(
                    "type", "string",
                    "description", "Path to the file to edit"
                ),
                "old_text", Map.of(
                    "type", "string",
                    "description", "Exact text to replace"
                ),
                "new_text", Map.of(
                    "type", "string",
                    "description", "Replacement text"
                )
            ),
            "required", new String[]{"path", "old_text", "new_text"}
        );
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        String pathArg = asString(args.get("path"));
        if (!hasText(pathArg)) {
            return ToolResult.error("path is required");
        }

        String oldText = asString(args.get("old_text"));
        if (oldText == null) {
            return ToolResult.error("old_text is required");
        }

        String newText = asString(args.get("new_text"));
        if (newText == null) {
            return ToolResult.error("new_text is required");
        }

        try {
            Path target = resolvePath(pathArg);
            if (restrictToWorkspace && !target.startsWith(workspace)) {
                return ToolResult.error("Path is outside working directory");
            }
            if (!Files.exists(target)) {
                return ToolResult.error("file not found: " + pathArg);
            }
            if (Files.isDirectory(target)) {
                return ToolResult.error("path is a directory, not a file");
            }

            String content = Files.readString(target);
            if (!content.contains(oldText)) {
                return ToolResult.error("old_text not found in file. Make sure it matches exactly");
            }

            int count = countOccurrences(content, oldText);
            if (count > 1) {
                return ToolResult.error("old_text appears " + count + " times. Please provide more context to make it unique");
            }

            String updated = content.replace(oldText, newText);
            Files.writeString(target, updated);
            return ToolResult.silent("File edited: " + pathArg);
        } catch (Exception e) {
            return ToolResult.error("failed to edit file: " + e.getMessage(), e);
        }
    }

    private Path resolvePath(String pathArg) {
        Path raw = Path.of(pathArg);
        Path resolved = raw.isAbsolute() ? raw : workspace.resolve(raw);
        return resolved.toAbsolutePath().normalize();
    }

    private int countOccurrences(String content, String needle) {
        if (needle.isEmpty()) {
            return 0;
        }
        int count = 0;
        int index = 0;
        while ((index = content.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString();
    }
}
