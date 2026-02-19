package com.jclaw.skills;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillInstallerTest {

    @Test
    void installFromGitHubDownloadsSkillFile(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Path builtin = tempDir.resolve("builtin");
        Files.createDirectories(workspace);
        Files.createDirectories(builtin);

        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext(
            "/raw/skanga/jclaw-skills/weather/main/SKILL.md",
            exchange -> respondText(exchange, 200, "# Weather Skill\n")
        );
        server.createContext(
            "/skills.json",
            exchange -> respondText(exchange, 200, "[]")
        );
        server.start();

        try {
            int port = server.getAddress().getPort();
            SkillInstaller installer = new SkillInstaller(
                workspace,
                builtin,
                HttpClient.newHttpClient(),
                "http://localhost:" + port + "/raw",
                "http://localhost:" + port + "/skills.json"
            );

            installer.installFromGitHub("skanga/jclaw-skills/weather");

            Path installedSkill = workspace.resolve("skills").resolve("weather").resolve("SKILL.md");
            assertTrue(Files.exists(installedSkill));
            assertTrue(Files.readString(installedSkill).contains("Weather Skill"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void installFromGitHubRejectsDuplicateSkill(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Path builtin = tempDir.resolve("builtin");
        Files.createDirectories(workspace.resolve("skills").resolve("weather"));
        Files.createDirectories(builtin);

        SkillInstaller installer = new SkillInstaller(
            workspace,
            builtin,
            HttpClient.newHttpClient(),
            "http://localhost:1/raw",
            "http://localhost:1/skills.json"
        );

        IllegalArgumentException error = assertThrows(
            IllegalArgumentException.class,
            () -> installer.installFromGitHub("skanga/jclaw-skills/weather")
        );
        assertTrue(error.getMessage().contains("already exists"));
    }

    @Test
    void uninstallRemovesInstalledSkill(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Path builtin = tempDir.resolve("builtin");
        Path skillDir = workspace.resolve("skills").resolve("weather");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("SKILL.md"), "content");

        SkillInstaller installer = new SkillInstaller(
            workspace,
            builtin,
            HttpClient.newHttpClient(),
            "http://localhost:1/raw",
            "http://localhost:1/skills.json"
        );

        installer.uninstall("weather");
        assertFalse(Files.exists(skillDir));
    }

    @Test
    void listAvailableAndInstallBuiltinSkills(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Path builtin = tempDir.resolve("builtin");
        Files.createDirectories(workspace);
        Files.createDirectories(builtin.resolve("weather"));
        Files.createDirectories(builtin.resolve("news"));
        Files.writeString(
            builtin.resolve("weather").resolve("SKILL.md"),
            """
            ---
            name: weather
            description: Weather helper
            ---
            """
        );
        Files.writeString(
            builtin.resolve("news").resolve("SKILL.md"),
            """
            ---
            name: news
            description: News helper
            ---
            """
        );

        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext(
            "/skills.json",
            exchange -> respondText(
                exchange,
                200,
                """
                [
                  {
                    "name": "weather",
                    "repository": "skanga/jclaw-skills/weather",
                    "description": "Weather helper",
                    "author": "sipeed",
                    "tags": ["weather", "forecast"]
                  }
                ]
                """
            )
        );
        server.start();

        try {
            int port = server.getAddress().getPort();
            SkillInstaller installer = new SkillInstaller(
                workspace,
                builtin,
                HttpClient.newHttpClient(),
                "http://localhost:" + port + "/raw",
                "http://localhost:" + port + "/skills.json"
            );

            List<SkillInstaller.AvailableSkill> available = installer.listAvailableSkills();
            assertEquals(1, available.size());
            assertEquals("weather", available.getFirst().name());

            List<SkillInstaller.BuiltinSkill> builtinSkills = installer.listBuiltinSkills();
            assertEquals(2, builtinSkills.size());

            List<SkillInstaller.BuiltinSkill> installed = installer.installBuiltinSkills();
            assertEquals(2, installed.size());
            assertTrue(Files.exists(workspace.resolve("skills").resolve("weather").resolve("SKILL.md")));
            assertTrue(Files.exists(workspace.resolve("skills").resolve("news").resolve("SKILL.md")));
        } finally {
            server.stop(0);
        }
    }

    private static void respondText(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes();
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
