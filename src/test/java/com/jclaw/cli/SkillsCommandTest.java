package com.jclaw.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.cli.CliSecurityFailureException;
import com.jclaw.skills.SkillInfo;
import com.jclaw.skills.SkillInstaller;
import com.jclaw.skills.SkillScanFinding;
import com.jclaw.skills.SkillScanReport;
import com.jclaw.skills.SkillsLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;

class SkillsCommandTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void resolveBuiltinSkillsDirectoryUsesExistingGlobalDirectory(@TempDir Path tempDir) throws Exception {
        Path globalHome = tempDir.resolve("global-home");
        Path candidate = globalHome.resolve("jclaw").resolve("skills");
        Files.createDirectories(candidate);

        assertEquals(
            candidate.toAbsolutePath().normalize(),
            SkillsCommand.resolveBuiltinSkillsDirectory(globalHome)
        );
    }

    @Test
    void resolveBuiltinSkillsDirectoryFallsBackToGlobalCandidateWhenMissing(@TempDir Path tempDir) {
        Path globalHome = tempDir.resolve("empty-global-home");

        assertEquals(
            globalHome.resolve("jclaw").resolve("skills").toAbsolutePath().normalize(),
            SkillsCommand.resolveBuiltinSkillsDirectory(globalHome)
        );
    }

    @Test
    void printHelpShowsCommandList() {
        String output = captureOutput(SkillsCommand::printHelp);
        assertTrue(output.contains("skills list"));
        assertTrue(output.contains("skills audit"));
        assertTrue(output.contains("skills search"));
        assertTrue(output.contains("skills show <name>"));
    }

    @Test
    void auditCmdReportsBlockingFindings() throws Exception {
        SkillInstaller installer = mock(SkillInstaller.class);
        when(installer.auditInstalledSkills()).thenReturn(List.of(
            new SkillScanReport(
                "weather",
                Path.of("/tmp/weather"),
                List.of(new SkillScanFinding("high", "dangerous_shell_pattern", "curl pipe bash"))
            )
        ));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PrintStream previousOut = System.out;
        CliSecurityFailureException error;
        try {
            System.setOut(new PrintStream(out));
            error = assertThrows(CliSecurityFailureException.class, () -> SkillsCommand.auditCmd(installer));
        } finally {
            System.setOut(previousOut);
        }
        String output = error.getMessage();

        assertTrue(output.contains("blocking skill audit findings detected"));
    }

    @Test
    void auditCmdJsonReportsBlockingFindings() throws Exception {
        SkillInstaller installer = mock(SkillInstaller.class);
        when(installer.auditInstalledSkills()).thenReturn(List.of(
            new SkillScanReport(
                "weather",
                Path.of("/tmp/weather"),
                List.of(new SkillScanFinding("high", "dangerous_shell_pattern", "curl pipe bash"))
            )
        ));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PrintStream previousOut = System.out;
        try {
            System.setOut(new PrintStream(out));
            CliSecurityFailureException error = assertThrows(CliSecurityFailureException.class, () -> SkillsCommand.auditCmd(installer, true));
            assertTrue(error.getMessage().contains("blocking skill audit findings detected"));
        } finally {
            System.setOut(previousOut);
        }

        String output = out.toString(StandardCharsets.UTF_8);
        assertTrue(output.contains("\"total_skills\":1"));
        assertTrue(output.contains("\"blocking_skills\":1"));
        assertTrue(output.contains("\"skill\":\"weather\""));
    }

    @Test
    void auditCmdJsonEscapesControlCharacters() throws Exception {
        SkillInstaller installer = mock(SkillInstaller.class);
        when(installer.auditInstalledSkills()).thenReturn(List.of(
            new SkillScanReport(
                "weather",
                Path.of("/tmp/weather"),
                List.of(new SkillScanFinding("high", "dangerous_shell_pattern", "line1\nline2\t\"quoted\""))
            )
        ));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PrintStream previousOut = System.out;
        try {
            System.setOut(new PrintStream(out));
            assertThrows(RuntimeException.class, () -> SkillsCommand.auditCmd(installer, true));
        } finally {
            System.setOut(previousOut);
        }

        String output = out.toString(StandardCharsets.UTF_8);
        JsonNode root = MAPPER.readTree(output);
        assertEquals("line1\nline2\t\"quoted\"", root.get("skills").get(0).get("findings").get(0).get("message").asText());
    }

    @Test
    void listCmdHandlesEmptySkillList() {
        SkillsLoader loader = mock(SkillsLoader.class);
        when(loader.listSkills()).thenReturn(List.of());

        String output = captureOutput(() -> SkillsCommand.listCmd(loader));

        assertTrue(output.contains("No skills installed."));
    }

    @Test
    void listCmdDisplaysInstalledSkills() {
        SkillsLoader loader = mock(SkillsLoader.class);
        when(loader.listSkills()).thenReturn(List.of(
            new SkillInfo("weather", "/tmp/weather", "workspace", "Forecast reports")
        ));

        String output = captureOutput(() -> SkillsCommand.listCmd(loader));

        assertTrue(output.contains("Installed Skills:"));
        assertTrue(output.contains("  weather (workspace)"));
        assertTrue(output.contains("    Forecast reports"));
    }

    @Test
    void installCmdFormatsRepoNameAndReportsSuccess() throws Exception {
        SkillInstaller installer = mock(SkillInstaller.class);

        String output = captureOutput(() -> {
            try {
                SkillsCommand.installCmd(installer, "owner/repo");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        verify(installer).installFromGitHub("owner/repo");
        assertTrue(output.contains("Installing skill from owner/repo..."));
        assertTrue(output.contains("Skill 'repo' installed successfully!"));
    }

    @Test
    void installCmdWrapsInstallerFailure() throws Exception {
        SkillInstaller installer = mock(SkillInstaller.class);
        doThrow(new IllegalStateException("bad repo"))
            .when(installer)
            .installFromGitHub("owner/repo");

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> SkillsCommand.installCmd(installer, "owner/repo"));

        assertTrue(thrown.getMessage().contains("Failed to install skill: bad repo"));
    }

    @Test
    void installCmdPromotesBlockingSkillSecurityFailure() throws Exception {
        SkillInstaller installer = mock(SkillInstaller.class);
        doThrow(new IOException("blocked by skill security scan: dangerous_shell_pattern (high)"))
            .when(installer)
            .installFromGitHub("owner/repo");

        CliSecurityFailureException thrown = assertThrows(
            CliSecurityFailureException.class,
            () -> SkillsCommand.installCmd(installer, "owner/repo")
        );

        assertTrue(thrown.getMessage().contains("Failed to install skill"));
        assertTrue(thrown.getMessage().contains("blocked by skill security scan"));
    }

    @Test
    void removeCmdReportsSuccessAndFailure() throws Exception {
        SkillInstaller installer = mock(SkillInstaller.class);

        String success = captureOutput(() -> {
            try {
                SkillsCommand.removeCmd(installer, "weather");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        verify(installer).uninstall("weather");
        assertTrue(success.contains("Removing skill 'weather'..."));
        assertTrue(success.contains("Skill 'weather' removed successfully!"));

        doThrow(new IllegalStateException("nope")).when(installer).uninstall("bad");
        RuntimeException thrown = assertThrows(RuntimeException.class, () -> SkillsCommand.removeCmd(installer, "bad"));
        assertTrue(thrown.getMessage().contains("Failed to remove skill: nope"));
    }

    @Test
    void installBuiltinCmdListsNoBuiltinSkills() throws IOException {
        SkillInstaller installer = mock(SkillInstaller.class);
        when(installer.installBuiltinSkills()).thenReturn(List.of());

        String output = captureOutput(() -> {
            try {
                SkillsCommand.installBuiltinCmd(installer);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        assertTrue(output.contains("No builtin skills available."));
    }

    @Test
    void installBuiltinCmdPromotesManifestSecurityFailure() throws IOException {
        SkillInstaller installer = mock(SkillInstaller.class);
        doThrow(new IOException("builtin skill 'weather' is missing manifest.json"))
            .when(installer)
            .installBuiltinSkills();

        CliSecurityFailureException thrown = assertThrows(
            CliSecurityFailureException.class,
            () -> SkillsCommand.installBuiltinCmd(installer)
        );

        assertTrue(thrown.getMessage().contains("Failed to install builtin skills"));
        assertTrue(thrown.getMessage().contains("missing manifest.json"));
    }

    @Test
    void listBuiltinCmdIncludesDescriptionForEntries() {
        SkillInstaller installer = mock(SkillInstaller.class);
        when(installer.listBuiltinSkills()).thenReturn(List.of(
            new SkillInstaller.BuiltinSkill("weather", "/tmp/weather", true, "Forecast reports")
        ));

        String output = captureOutput(() -> SkillsCommand.listBuiltinCmd(installer));
        assertTrue(output.contains("Available Builtin Skills:"));
        assertTrue(output.contains("  weather"));
        assertTrue(output.contains("    Forecast reports"));
    }

    @Test
    void searchCmdPrintsAllAvailableSkills() throws IOException, InterruptedException {
        SkillInstaller installer = mock(SkillInstaller.class);
        when(installer.listAvailableSkills()).thenReturn(List.of(
            new SkillInstaller.AvailableSkill(
                "weather",
                "owner/weather",
                "Forecast reports",
                "Jane",
                List.of("api", "tools")
            )
        ));

        String output = captureOutput(() -> {
            try {
                SkillsCommand.searchCmd(installer);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        assertTrue(output.contains("Searching for available skills..."));
        assertTrue(output.contains("Available Skills (1):"));
        assertTrue(output.contains("  weather"));
        assertTrue(output.contains("    Forecast reports"));
        assertTrue(output.contains("    Repo: owner/weather"));
        assertTrue(output.contains("    Author: Jane"));
        assertTrue(output.contains("    Tags: [api, tools]"));
    }

    @Test
    void showCmdPrintsSkillWhenFoundAndMissingMessageWhenNotFound(@TempDir Path home) throws Exception {
        Path workspace = home.resolve("workspace");
        String foundOutput = captureOutput(() -> {
            SkillsCommand.showCmd(
                new SkillsLoader(
                    workspace.toString(),
                    null,
                    null
                ),
                "missing"
            );
        });
        assertTrue(foundOutput.contains("Skill 'missing' not found"));

        Files.createDirectories(workspace.resolve("skills").resolve("weather"));
        Files.writeString(workspace.resolve("skills").resolve("weather").resolve("SKILL.md"), "content");
        String found = captureOutput(() -> {
            SkillsCommand.showCmd(
                new SkillsLoader(
                    workspace.toString(),
                    null,
                    null
                ),
                "weather"
            );
        });
        assertTrue(found.contains("Skill: weather"));
        assertTrue(found.contains("content"));
    }

    private String captureOutput(CheckedRunnable action) {
        var previousOut = System.out;
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        try {
            System.setOut(new PrintStream(out));
            action.run();
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            System.setOut(previousOut);
        }

        return out.toString(StandardCharsets.UTF_8);
    }

    @FunctionalInterface
    private interface CheckedRunnable {
        void run() throws Exception;
    }
}
