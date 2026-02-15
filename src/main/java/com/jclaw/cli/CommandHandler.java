package com.jclaw.cli;

import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Scanner;
import java.util.stream.Stream;

public class CommandHandler {
    public static void onboard() {
        try {
            Path configPath = ConfigLoader.getDefaultConfigPath();

            if (Files.exists(configPath)) {
                System.out.println("Config already exists at " + configPath);
                System.out.print("Overwrite? (y/n): ");
                Scanner scanner = new Scanner(System.in);
                String response = scanner.nextLine().trim();
                if (!response.equalsIgnoreCase("y")) {
                    System.out.println("Aborted.");
                    return;
                }
            }

            Config config = ConfigLoader.createDefault();
            ConfigLoader.save(configPath, config);

            Path workspace = Path.of(config.workspacePath());
            createWorkspaceTemplates(workspace);

            System.out.println("🦞 JClaw is ready!\n");
            System.out.println("Next steps:");
            System.out.println("  1. Add your API key to " + configPath);
            System.out.println("     Get one at: https://openrouter.ai/keys");
            System.out.println("  2. Chat: jclaw agent -m \"Hello!\"");
        } catch (Exception e) {
            System.err.println("Error: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private static void createWorkspaceTemplates(Path targetWorkspace) {
        try {
            Path sourceWorkspace = Path.of("workspace");

            if (!Files.exists(sourceWorkspace)) {
                // Fallback to creating empty directories if templates don't exist
                Files.createDirectories(targetWorkspace);
                Files.createDirectories(targetWorkspace.resolve("sessions"));
                Files.createDirectories(targetWorkspace.resolve("memory"));
                Files.createDirectories(targetWorkspace.resolve("skills"));
                System.out.println("Warning: workspace templates not found, created empty directories");
                return;
            }

            copyDirectory(sourceWorkspace, targetWorkspace);

            // Ensure sessions directory exists (not in templates)
            Files.createDirectories(targetWorkspace.resolve("sessions"));
        } catch (IOException e) {
            System.err.println("Error copying workspace templates: " + e.getMessage());
        }
    }

    private static void copyDirectory(Path source, Path target) throws IOException {
        try (Stream<Path> stream = Files.walk(source)) {
            stream.forEach(sourcePath -> {
                try {
                    Path targetPath = target.resolve(source.relativize(sourcePath));
                    if (Files.isDirectory(sourcePath)) {
                        Files.createDirectories(targetPath);
                    } else {
                        Files.copy(sourcePath, targetPath, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (IOException e) {
                    throw new RuntimeException("Failed to copy " + sourcePath, e);
                }
            });
        }
    }
}
