package com.jclaw.cli;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.jclaw.util.JsonMappers;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import com.jclaw.skills.SkillInfo;
import com.jclaw.skills.SkillInstaller;
import com.jclaw.skills.SkillsLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

public final class SkillsCommand {
    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER = JsonMappers.json();

    private SkillsCommand() {}

    public static void run(String[] args) throws IOException {
        if (args.length < 2 || "--help".equals(args[1]) || "-h".equals(args[1])) {
            printHelp();
            return;
        }

        String subcommand = args[1].toLowerCase(Locale.ROOT);
        Config config = CliUtils.loadConfigRequired();
        String workspace = config.workspacePath();
        Path configPath = ConfigLoader.getDefaultConfigPath();
        Path globalDir = configPath.getParent();
        Path builtinSkillsDir = resolveBuiltinSkillsDirectory(globalDir);

        SkillsLoader skillsLoader = new SkillsLoader(
            workspace,
            globalDir == null ? null : globalDir.toString(),
            builtinSkillsDir == null ? null : builtinSkillsDir.toString()
        );
        SkillInstaller installer = new SkillInstaller(
            workspace,
            builtinSkillsDir == null ? null : builtinSkillsDir.toString()
        );

        switch (subcommand) {
            case "list" -> listCmd(skillsLoader);
            case "install" -> {
                if (args.length < 3) {
                    System.out.println("Usage: jclaw skills install <github-repo>");
                    System.out.println("Example: jclaw skills install skanga/jclaw-skills/weather");
                    return;
                }
                installCmd(installer, args[2]);
            }
            case "remove", "uninstall" -> {
                if (args.length < 3) {
                    System.out.println("Usage: jclaw skills remove <skill-name>");
                    return;
                }
                removeCmd(installer, args[2]);
            }
            case "install-builtin" -> installBuiltinCmd(installer);
            case "list-builtin" -> listBuiltinCmd(installer);
            case "search" -> searchCmd(installer);
            case "audit" -> auditCmd(installer, hasFlag(args, "--json"));
            case "show" -> {
                if (args.length < 3) {
                    System.out.println("Usage: jclaw skills show <skill-name>");
                    return;
                }
                showCmd(skillsLoader, args[2]);
            }
            default -> {
                System.out.println("Unknown skills command: " + args[1]);
                printHelp();
            }
        }
    }

    public static Path resolveBuiltinSkillsDirectory(Path globalDir) {
        List<Path> candidates = new ArrayList<>();
        if (globalDir != null) {
            candidates.add(globalDir.resolve("jclaw").resolve("skills"));
        }
        candidates.add(Path.of("jclaw", "skills"));

        for (Path candidate : candidates) {
            if (Files.exists(candidate) && Files.isDirectory(candidate)) {
                return candidate.toAbsolutePath().normalize();
            }
        }

        if (globalDir != null) {
            return globalDir.resolve("jclaw").resolve("skills").toAbsolutePath().normalize();
        }
        return Path.of("jclaw", "skills").toAbsolutePath().normalize();
    }

    static void printHelp() {
        System.out.println("skills list");
        System.out.println("skills install <github-repo>");
        System.out.println("skills install-builtin");
        System.out.println("skills list-builtin");
        System.out.println("skills remove <name>");
        System.out.println("skills search");
        System.out.println("skills audit [--json]");
        System.out.println("skills show <name>");
    }

    static void listCmd(SkillsLoader loader) {
        List<SkillInfo> allSkills = loader.listSkills();
        if (allSkills.isEmpty()) {
            System.out.println("No skills installed.");
            return;
        }

        System.out.println("Installed Skills:");
        for (SkillInfo skill : allSkills) {
            System.out.println("  " + skill.name() + " (" + skill.source() + ")");
            if (skill.description() != null && !skill.description().isBlank()) {
                System.out.println("    " + skill.description());
            }
        }
    }

    public static void installCmd(SkillInstaller installer, String repo) {
        System.out.println("Installing skill from " + repo + "...");
        try {
            installer.installFromGitHub(repo);
            String skillName = repo.replace('\\', '/');
            skillName = skillName.substring(skillName.lastIndexOf('/') + 1);
            System.out.println("Skill '" + skillName + "' installed successfully!");
        } catch (Exception e) {
            throw classifySkillFailure("Failed to install skill: ", e);
        }
    }

    public static void removeCmd(SkillInstaller installer, String skillName) {
        System.out.println("Removing skill '" + skillName + "'...");
        try {
            installer.uninstall(skillName);
            System.out.println("Skill '" + skillName + "' removed successfully!");
        } catch (Exception e) {
            throw new RuntimeException("Failed to remove skill: " + e.getMessage(), e);
        }
    }

    static void installBuiltinCmd(SkillInstaller installer) {
        try {
            List<SkillInstaller.BuiltinSkill> installed = installer.installBuiltinSkills();
            if (installed.isEmpty()) {
                System.out.println("No builtin skills available.");
                return;
            }
            System.out.println("Installed builtin skills:");
            for (SkillInstaller.BuiltinSkill skill : installed) {
                System.out.println("  " + skill.name());
            }
        } catch (Exception e) {
            throw classifySkillFailure("Failed to install builtin skills: ", e);
        }
    }

    public static void listBuiltinCmd(SkillInstaller installer) {
        List<SkillInstaller.BuiltinSkill> builtin = installer.listBuiltinSkills();
        if (builtin.isEmpty()) {
            System.out.println("No builtin skills available.");
            return;
        }

        System.out.println("Available Builtin Skills:");
        for (SkillInstaller.BuiltinSkill skill : builtin) {
            System.out.println("  " + skill.name());
            if (skill.description() != null && !skill.description().isBlank()) {
                System.out.println("    " + skill.description());
            }
        }
    }

    public static void searchCmd(SkillInstaller installer) {
        System.out.println("Searching for available skills...");
        try {
            List<SkillInstaller.AvailableSkill> availableSkills = installer.listAvailableSkills();
            if (availableSkills.isEmpty()) {
                System.out.println("No skills available.");
                return;
            }

            System.out.println("Available Skills (" + availableSkills.size() + "):");
            for (SkillInstaller.AvailableSkill skill : availableSkills) {
                System.out.println("  " + skill.name());
                if (skill.description() != null && !skill.description().isBlank()) {
                    System.out.println("    " + skill.description());
                }
                if (skill.repository() != null && !skill.repository().isBlank()) {
                    System.out.println("    Repo: " + skill.repository());
                }
                if (skill.author() != null && !skill.author().isBlank()) {
                    System.out.println("    Author: " + skill.author());
                }
                if (skill.tags() != null && !skill.tags().isEmpty()) {
                    System.out.println("    Tags: " + skill.tags());
                }
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to fetch skills list: " + e.getMessage(), e);
        }
    }

    static void auditCmd(SkillInstaller installer) {
        auditCmd(installer, false);
    }

    static void auditCmd(SkillInstaller installer, boolean jsonOutput) {
        try {
            List<com.jclaw.skills.SkillScanReport> reports = installer.auditInstalledSkills();
            if (reports.isEmpty()) {
                System.out.println("No installed skills found.");
                return;
            }

            boolean hasBlocking = reports.stream().anyMatch(com.jclaw.skills.SkillScanReport::hasBlockingFindings);
            if (jsonOutput) {
                System.out.println(toJsonAuditSummary(reports));
            } else {
                System.out.println("Installed skill audit:");
                for (com.jclaw.skills.SkillScanReport report : reports) {
                    String status = report.hasBlockingFindings() ? "BLOCKING" : (report.passed() ? "PASS" : "WARN");
                    System.out.println("  " + report.skillName() + " [" + status + "]");
                    for (com.jclaw.skills.SkillScanFinding finding : report.findings()) {
                        System.out.println("    " + finding.severity() + " " + finding.code() + ": " + finding.message());
                    }
                }
            }

            if (hasBlocking) {
                throw CliSecurityFailureException.reported("blocking skill audit findings detected");
            }
        } catch (CliSecurityFailureException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Failed to audit skills: " + e.getMessage(), e);
        }
    }

    private static boolean hasFlag(String[] args, String flag) {
        for (String arg : args) {
            if (flag.equals(arg)) {
                return true;
            }
        }
        return false;
    }

    private static RuntimeException classifySkillFailure(String prefix, Exception error) {
        String message = prefix + error.getMessage();
        if (CliSecurityFailureException.isSecurityFailure(error) || looksLikeSkillSecurityFailure(error)) {
            return new CliSecurityFailureException(message, error);
        }
        return new RuntimeException(message, error);
    }

    private static boolean looksLikeSkillSecurityFailure(Throwable error) {
        Throwable current = error;
        while (current != null) {
            String message = current.getMessage();
            if (message != null) {
                String normalized = message.toLowerCase(Locale.ROOT);
                if (normalized.contains("blocked by skill security scan")
                    || normalized.contains("skill manifest is required")
                    || normalized.contains("missing manifest.json")
                    || normalized.contains("invalid manifest.json")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    private static String toJsonAuditSummary(List<com.jclaw.skills.SkillScanReport> reports) {
        long blockingCount = reports.stream().filter(com.jclaw.skills.SkillScanReport::hasBlockingFindings).count();
        long warningCount = reports.stream().filter(report -> !report.passed() && !report.hasBlockingFindings()).count();
        List<java.util.Map<String, Object>> skills = reports.stream()
            .map(report -> java.util.Map.<String, Object>of(
                "skill", report.skillName(),
                "status", report.hasBlockingFindings() ? "BLOCKING" : (report.passed() ? "PASS" : "WARN"),
                "findings", report.findings().stream()
                    .map(finding -> java.util.Map.<String, Object>of(
                        "severity", finding.severity(),
                        "code", finding.code(),
                        "message", finding.message()
                    ))
                    .toList()
            ))
            .toList();
        java.util.Map<String, Object> summary = java.util.Map.of(
            "total_skills", reports.size(),
            "blocking_skills", blockingCount,
            "warning_skills", warningCount,
            "skills", skills
        );
        try {
            return MAPPER.writeValueAsString(summary);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize skill audit summary", e);
        }
    }

    static void showCmd(SkillsLoader loader, String skillName) {
        String content = loader.loadSkill(skillName);
        if (content == null) {
            System.out.println("Skill '" + skillName + "' not found");
            return;
        }

        System.out.println("Skill: " + skillName);
        System.out.println(content);
    }
}
