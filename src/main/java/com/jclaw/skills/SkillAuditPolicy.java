package com.jclaw.skills;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

final class SkillAuditPolicy {
    private static final Set<String> AUDITED_EXTENSIONS = Set.of(
        ".sh", ".bash", ".zsh", ".ps1", ".psm1", ".cmd", ".bat",
        ".py", ".js", ".mjs", ".cjs", ".ts", ".rb", ".md", ".txt", ".json", ".yaml", ".yml"
    );
    private static final Set<String> AUDITED_ROOT_FILENAMES = Set.of("dockerfile", "makefile");
    private static final Set<String> AUDITED_DIRECTORIES = Set.of("scripts", "bin", "hooks");

    boolean shouldConsider(Path relativePath) {
        String fileName = fileName(relativePath);
        if (AUDITED_ROOT_FILENAMES.contains(fileName)) {
            return true;
        }
        if (isUnderAuditedDirectory(relativePath)) {
            return true;
        }
        return extension(relativePath) != null;
    }

    boolean shouldAudit(Path relativePath, String content) {
        if (AUDITED_ROOT_FILENAMES.contains(fileName(relativePath))) {
            return true;
        }
        String extension = extension(relativePath);
        if (extension != null) {
            return AUDITED_EXTENSIONS.contains(extension);
        }
        return isUnderAuditedDirectory(relativePath) && hasShebang(content);
    }

    private boolean isUnderAuditedDirectory(Path relativePath) {
        if (relativePath == null || relativePath.getNameCount() == 0) {
            return false;
        }
        String first = relativePath.getName(0).toString().toLowerCase(Locale.ROOT);
        return AUDITED_DIRECTORIES.contains(first);
    }

    private String fileName(Path relativePath) {
        if (relativePath == null || relativePath.getFileName() == null) {
            return "";
        }
        return relativePath.getFileName().toString().toLowerCase(Locale.ROOT);
    }

    private String extension(Path relativePath) {
        String fileName = fileName(relativePath);
        int dot = fileName.lastIndexOf('.');
        if (dot <= 0 || dot == fileName.length() - 1) {
            return null;
        }
        return fileName.substring(dot);
    }

    private boolean hasShebang(String content) {
        return content != null && content.startsWith("#!");
    }
}
