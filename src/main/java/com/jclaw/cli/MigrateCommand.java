package com.jclaw.cli;

import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Scanner;
import java.util.stream.Stream;

public final class MigrateCommand {

    private MigrateCommand() {}

    public static void run(String[] args) {
        Path sourceHome = CliUtils.expandHome("~/.openclaw");
        Path targetHome = CliUtils.expandHome("~/.jclaw");
        boolean dryRun = false;
        boolean force = false;
        boolean configOnly = false;
        boolean workspaceOnly = false;

        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--dry-run" -> dryRun = true;
                case "--force" -> force = true;
                case "--config-only" -> configOnly = true;
                case "--workspace-only" -> workspaceOnly = true;
                case "--source-home", "--openclaw-home" -> {
                    if (i + 1 < args.length) {
                        sourceHome = CliUtils.expandHome(args[i + 1]);
                        i++;
                    }
                }
                case "--target-home", "--jclaw-home" -> {
                    if (i + 1 < args.length) {
                        targetHome = CliUtils.expandHome(args[i + 1]);
                        i++;
                    }
                }
                case "-h", "--help" -> {
                    printHelp();
                    return;
                }
                default -> throw new IllegalArgumentException("Unknown flag: " + args[i]);
            }
        }

        if (configOnly && workspaceOnly) {
            throw new IllegalArgumentException("Cannot use --config-only and --workspace-only together");
        }

        if (!dryRun && !force) {
            System.out.println("Source: " + sourceHome);
            System.out.println("Target: " + targetHome);
            System.out.print("Proceed? (y/n): ");
            String confirm = new Scanner(System.in).nextLine();
            if (!"y".equalsIgnoreCase(confirm.trim())) {
                System.out.println("Aborted.");
                return;
            }
        }

        try {
            Path sourceConfigPath = sourceHome.resolve("config.json");
            Path targetConfigPath = targetHome.resolve("config.json");
            Path sourceWorkspace = resolveWorkspaceFromConfigOrDefault(sourceHome, sourceConfigPath, sourceHome.resolve("workspace"));
            Path targetWorkspace = workspaceOnly
                ? resolveMigrateWorkspaceDestination(targetHome, sourceWorkspace)
                : resolveWorkspaceFromConfigOrDefault(targetHome, targetConfigPath, targetHome.resolve("workspace"));

            if (!workspaceOnly) {
                copyPath(sourceConfigPath, targetConfigPath, dryRun);
            }
            if (!configOnly) {
                copyPath(sourceWorkspace, targetWorkspace, dryRun);
            }

            if (!dryRun) {
                System.out.println("Migration complete");
            } else {
                System.out.println("Migration dry run complete");
            }
        } catch (Exception e) {
            throw new RuntimeException("Migration failed: " + e.getMessage(), e);
        }
    }

    public static Path resolveWorkspaceFromConfigOrDefault(
            Path homePath,
            Path configPath,
            Path defaultWorkspace
    ) {
        try {
            if (Files.exists(configPath)) {
                Config loaded = ConfigLoader.load(configPath);
                return Path.of(loaded.workspacePath());
            }
        } catch (Exception e) {
            System.out.println("Warning: could not parse config, using " + defaultWorkspace);
        }
        return defaultWorkspace;
    }

    static Path resolveMigrateWorkspaceDestination(Path targetHome, Path sourceWorkspace) {
        Path sourceName = sourceWorkspace == null ? null : sourceWorkspace.getFileName();
        if (sourceName == null || sourceName.toString().isBlank()) {
            return targetHome.resolve("workspace");
        }
        return targetHome.resolve(sourceName);
    }

    public static void copyPath(Path source, Path target, boolean dryRun) throws IOException {
        if (!Files.exists(source)) {
            System.out.println("Skip missing path: " + source);
            return;
        }
        if (dryRun) {
            System.out.println("DRY RUN: would copy " + source + " -> " + target);
            return;
        }

        Files.createDirectories(target);
        try (Stream<Path> stream = Files.walk(source)) {
            stream.forEach(path -> {
                try {
                    Path relative = source.relativize(path);
                    Path destination = target.resolve(relative);
                    if (Files.isDirectory(path)) {
                        Files.createDirectories(destination);
                    } else {
                        Files.createDirectories(destination.getParent());
                        Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (IOException e) {
                    throw new RuntimeException("Failed copying: " + path, e);
                }
            });
        }
        System.out.println("Copied " + source + " -> " + target);
    }

    public static void printHelp() {
        System.out.println("Usage: jclaw migrate [options]");
        System.out.println("  --dry-run");
        System.out.println("  --force");
        System.out.println("  --config-only");
        System.out.println("  --workspace-only");
        System.out.println("  --source-home <path>  (default ~/.openclaw)");
        System.out.println("  --target-home <path>  (default ~/.jclaw)");
    }
}
