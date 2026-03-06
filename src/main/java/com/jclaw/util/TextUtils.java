package com.jclaw.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

public final class TextUtils {
    private TextUtils() {
    }

    public static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    public static String asString(Object value) {
        return value == null ? null : value.toString();
    }

    public static String trimTrailingSlash(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return value.substring(0, end);
    }

    public static String readProperty(String key, String defaultValue) {
        String value = System.getProperty(key);
        if (value != null && !value.isBlank()) {
            return value;
        }

        String envKey = key.toUpperCase(Locale.ROOT).replace('.', '_');
        value = System.getenv(envKey);
        return value == null || value.isBlank() ? defaultValue : value;
    }

    public static int readIntProperty(String key, int defaultValue) {
        String value = System.getProperty(key);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public static Integer asInt(Object value) {
        switch (value) {
            case null -> {
                return null;
            }
            case Number number -> {
                return number.intValue();
            }
            case String text when !text.isBlank() -> {
                try {
                    return Integer.parseInt(text.trim());
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
            default -> {
            }
        }
        return null;
    }

    public static boolean asBoolean(Object value, boolean defaultValue) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof String text && !text.isBlank()) {
            return Boolean.parseBoolean(text.trim());
        }
        return defaultValue;
    }

    public static String truncate(String value, int maxLen, String defaultVal) {
        if (!hasText(value) || value.length() <= maxLen) {
            return hasText(value) ? value : defaultVal;
        }
        return value.substring(0, maxLen);
    }

    public static String truncate(String text, int maxLen) {
        if (text == null || text.length() <= maxLen) {
            return text == null ? "" : text;
        }
        return text.substring(0, maxLen) + "...";
    }

    public static String stringArg(Map<String, Object> args, String key) {
        if (args == null) {
            return null;
        }
        Object value = args.get(key);
        return value instanceof String ? (String) value : null;
    }

    public static Path resolvePath(String pathStr, Path parentPath) {
        Path path = Path.of(pathStr);
        if (path.isAbsolute()) {
            throw new IllegalArgumentException("absolute paths are not allowed");
        }
        return parentPath.resolve(path).toAbsolutePath().normalize();
    }

    public static Path resolvePathInWorkspace(
        String pathStr,
        Path workspace,
        boolean restrictToWorkspace,
        String missingMessage,
        String outsideMessage
    ) {
        if (pathStr == null || pathStr.isBlank()) {
            throw new IllegalArgumentException(defaultText(
                missingMessage,
                "path is required and must be a string"
            ));
        }

        Path workspaceReal;
        try {
            workspaceReal = workspace.toRealPath();
        } catch (IOException e) {
            throw new IllegalArgumentException("workspace path is invalid", e);
        }

        Path resolved = resolvePath(pathStr, workspaceReal);
        Path checked = resolved;

        try {
            // Prefer a fully-resolved real path to catch symlink escapes.
            checked = resolved.toRealPath();
        } catch (IOException missing) {
            // Path may not exist yet; validate the nearest existing ancestor.
            Path existing = resolved;
            while (existing != null && !Files.exists(existing)) {
                existing = existing.getParent();
            }
            if (existing != null) {
                try {
                    Path existingReal = existing.toRealPath();
                    if (restrictToWorkspace && !existingReal.startsWith(workspaceReal)) {
                        throw new IllegalArgumentException(defaultText(
                            outsideMessage,
                            "Path is outside working directory"
                        ));
                    }
                    // Rebuild the requested path relative to the real ancestor.
                    checked = existingReal.resolve(existing.relativize(resolved)).normalize();
                } catch (IOException e) {
                    // Fall back to normalized path; restriction check below will still apply.
                    checked = resolved;
                }
            }
        }

        if (restrictToWorkspace && !checked.startsWith(workspaceReal)) {
            throw new IllegalArgumentException(defaultText(
                outsideMessage,
                "Path is outside working directory"
            ));
        }
        return checked;
    }

    public static Path resolvePathInWorkspace(String pathStr, Path workspace, boolean restrictToWorkspace) {
        return resolvePathInWorkspace(
            pathStr,
            workspace,
            restrictToWorkspace,
            "path is required and must be a string",
            "Path is outside working directory"
        );
    }

    private static String defaultText(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
