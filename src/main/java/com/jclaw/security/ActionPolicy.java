package com.jclaw.security;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public record ActionPolicy(
    FilesystemPolicy filesystem,
    ShellPolicy shell,
    BudgetPolicy budget,
    DryRunPolicy dryRun,
    SkillsPolicy skills
) {
    public ActionPolicy {
        filesystem = filesystem == null ? FilesystemPolicy.empty() : filesystem.normalized();
        shell = shell == null ? ShellPolicy.empty() : shell.normalized();
        budget = budget == null ? BudgetPolicy.defaults() : budget.normalized();
        dryRun = dryRun == null ? DryRunPolicy.defaults() : dryRun;
        skills = skills == null ? SkillsPolicy.defaults() : skills;
    }

    public static ActionPolicy defaults(Path workspace) {
        List<String> allow = workspace == null ? List.of() : List.of(workspace.toAbsolutePath().normalize().toString());
        return new ActionPolicy(
            new FilesystemPolicy(allow, List.of(".git", "~/.ssh", "~/.gnupg")),
            new ShellPolicy(
                List.of("echo", "ls", "cat", "pwd", "date", "head", "tail", "wc", "printf", "find", "sleep",
                    "cmd", "dir", "type", "findstr", "ping", "git", "rg", "mvn", "java"),
                List.of("sudo", "rm", "curl", "wget", "chmod", "chown")
            ),
            new BudgetPolicy(200, Map.of("shell_exec", 50, "write_file", 100), "deny"),
            new DryRunPolicy(false, true, true),
            new SkillsPolicy(true, true, 262_144L)
        );
    }

    public ActionPolicy merge(ActionPolicy override) {
        if (override == null) {
            return this;
        }
        return new ActionPolicy(
            filesystem.merge(override.filesystem),
            shell.merge(override.shell),
            budget.merge(override.budget),
            override.dryRun == null ? dryRun : override.dryRun,
            override.skills == null ? skills : override.skills
        );
    }

    public record FilesystemPolicy(List<String> allow, List<String> deny) {
        public static FilesystemPolicy empty() {
            return new FilesystemPolicy(List.of(), List.of());
        }

        public FilesystemPolicy normalized() {
            return new FilesystemPolicy(normalizePaths(allow), normalizePaths(deny));
        }

        public FilesystemPolicy merge(FilesystemPolicy override) {
            if (override == null) {
                return this;
            }
            return new FilesystemPolicy(mergeLists(allow, override.allow), mergeLists(deny, override.deny)).normalized();
        }
    }

    public record ShellPolicy(List<String> allow, List<String> deny) {
        public static ShellPolicy empty() {
            return new ShellPolicy(List.of(), List.of());
        }

        public ShellPolicy normalized() {
            List<String> normalizedAllow = normalizeCommands(allow);
            List<String> normalizedDeny = normalizeCommands(deny);
            normalizedAllow = normalizedAllow.stream().filter(command -> !normalizedDeny.contains(command)).toList();
            return new ShellPolicy(normalizedAllow, normalizedDeny);
        }

        public ShellPolicy merge(ShellPolicy override) {
            if (override == null) {
                return this;
            }
            return new ShellPolicy(mergeLists(allow, override.allow), mergeLists(deny, override.deny)).normalized();
        }
    }

    public record BudgetPolicy(int maxActionsPerSession, Map<String, Integer> maxActionsPerType, String onExceed) {
        public static BudgetPolicy defaults() {
            return new BudgetPolicy(200, Map.of("shell_exec", 50, "write_file", 100), "deny");
        }

        public BudgetPolicy normalized() {
            Map<String, Integer> normalizedMap = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            if (maxActionsPerType != null) {
                normalizedMap.putAll(maxActionsPerType);
            }
            return new BudgetPolicy(
                maxActionsPerSession <= 0 ? defaults().maxActionsPerSession : maxActionsPerSession,
                Map.copyOf(normalizedMap),
                onExceed == null || onExceed.isBlank() ? defaults().onExceed : onExceed.trim().toLowerCase()
            );
        }

        public BudgetPolicy merge(BudgetPolicy override) {
            if (override == null) {
                return this;
            }
            Map<String, Integer> merged = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            merged.putAll(maxActionsPerType);
            merged.putAll(override.maxActionsPerType == null ? Map.of() : override.maxActionsPerType);
            return new BudgetPolicy(
                override.maxActionsPerSession > 0 ? override.maxActionsPerSession : maxActionsPerSession,
                Map.copyOf(merged),
                override.onExceed == null || override.onExceed.isBlank() ? onExceed : override.onExceed
            ).normalized();
        }
    }

    public record DryRunPolicy(boolean enabled, boolean interceptWriteTools, boolean interceptShellWriteCommands) {
        public static DryRunPolicy defaults() {
            return new DryRunPolicy(false, true, true);
        }
    }

    public record SkillsPolicy(boolean blockRemoteUrls, boolean requireFrontmatter, long maxSkillSizeBytes) {
        public static SkillsPolicy defaults() {
            return new SkillsPolicy(true, true, 262_144L);
        }
    }

    private static List<String> mergeLists(List<String> left, List<String> right) {
        LinkedHashSet<String> merged = new LinkedHashSet<>();
        if (left != null) {
            merged.addAll(left);
        }
        if (right != null) {
            merged.addAll(right);
        }
        return List.copyOf(merged);
    }

    private static List<String> normalizePaths(List<String> paths) {
        if (paths == null) {
            return List.of();
        }
        return paths.stream()
            .filter(path -> path != null && !path.isBlank())
            .map(String::trim)
            .map(path -> path.startsWith("~") ? System.getProperty("user.home") + path.substring(1) : path)
            .map(path -> {
                try {
                    return Path.of(path).normalize().toString();
                } catch (Exception ignored) {
                    return path;
                }
            })
            .distinct()
            .toList();
    }

    private static List<String> normalizeCommands(List<String> commands) {
        if (commands == null) {
            return List.of();
        }
        return commands.stream()
            .filter(command -> command != null && !command.isBlank())
            .map(command -> command.trim().toLowerCase())
            .distinct()
            .toList();
    }
}
