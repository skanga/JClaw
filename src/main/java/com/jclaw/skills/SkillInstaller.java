package com.jclaw.skills;

import com.fasterxml.jackson.core.type.TypeReference;
import com.jclaw.util.JsonMappers;
import com.jclaw.util.HttpResponseReader;
import com.jclaw.util.HttpClientSupport;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardCopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Installs and manages skills in workspace/skills.
 */
public class SkillInstaller {
    private static final ObjectMapper MAPPER = JsonMappers.json();
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private static final long MAX_RESPONSE_BYTES = HttpResponseReader.DEFAULT_MAX_BYTES;
    private static final String DEFAULT_RAW_BASE_URL = "https://raw.githubusercontent.com";
    private static final String DEFAULT_CATALOG_URL =
        "https://raw.githubusercontent.com/skanga/jclaw-skills/main/skills.json";
    private static final Pattern FRONTMATTER_PATTERN = Pattern.compile("^---\\n(.*?)\\n---", Pattern.DOTALL);

    private final Path workspace;
    private final Path builtinSkillsDirectory;
    private final HttpClient httpClient;
    private final String rawBaseUrl;
    private final String catalogUrl;

    public SkillInstaller(String workspace) {
        this(Path.of(workspace), null, HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT).build(),
            DEFAULT_RAW_BASE_URL, DEFAULT_CATALOG_URL);
    }

    public SkillInstaller(String workspace, String builtinSkillsDirectory) {
        this(
            Path.of(workspace),
            builtinSkillsDirectory == null ? null : Path.of(builtinSkillsDirectory),
            HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT).build(),
            DEFAULT_RAW_BASE_URL,
            DEFAULT_CATALOG_URL
        );
    }

    SkillInstaller(
        Path workspace,
        Path builtinSkillsDirectory,
        HttpClient httpClient,
        String rawBaseUrl,
        String catalogUrl
    ) {
        this.workspace = workspace;
        this.httpClient = httpClient;
        this.rawBaseUrl = trimTrailingSlash(rawBaseUrl);
        this.catalogUrl = catalogUrl;
        Path parent = workspace.getParent();
        this.builtinSkillsDirectory = builtinSkillsDirectory != null
            ? builtinSkillsDirectory
            : (parent == null ? Path.of("jclaw", "skills") : parent.resolve("jclaw").resolve("skills"));
    }

    public void installFromGitHub(String repo) throws IOException, InterruptedException {
        String repository = normalizeRepository(repo);
        if (repository.isBlank()) {
            throw new IllegalArgumentException("repository is required");
        }

        String skillName = repository.substring(repository.lastIndexOf('/') + 1);
        Path skillDirectory = workspace.resolve("skills").resolve(skillName);
        if (Files.exists(skillDirectory)) {
            throw new IllegalArgumentException("skill '" + skillName + "' already exists");
        }

        String url = rawBaseUrl + "/" + repository + "/main/SKILL.md";
        HttpResponse<InputStream> response = requestText(url);
        String body = readResponseBody(response);
        if (response.statusCode() != 200) {
            throw new IOException("failed to fetch skill: HTTP " + response.statusCode() + " " + body);
        }

        Files.createDirectories(skillDirectory);
        Files.writeString(skillDirectory.resolve("SKILL.md"), body, StandardCharsets.UTF_8);
    }

    public void uninstall(String skillName) throws IOException {
        if (skillName == null || skillName.isBlank()) {
            throw new IllegalArgumentException("skill name is required");
        }

        Path skillDirectory = workspace.resolve("skills").resolve(skillName);
        if (!Files.exists(skillDirectory)) {
            throw new IllegalArgumentException("skill '" + skillName + "' not found");
        }

        try (Stream<Path> paths = Files.walk(skillDirectory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.delete(path);
                } catch (IOException e) {
                    throw new RuntimeException("failed to remove skill: " + e.getMessage(), e);
                }
            });
        } catch (RuntimeException e) {
            if (e.getCause() instanceof IOException ioException) {
                throw ioException;
            }
            throw e;
        }
    }

    public List<AvailableSkill> listAvailableSkills() throws IOException, InterruptedException {
        HttpResponse<InputStream> response = requestText(catalogUrl);
        String body = readResponseBody(response);
        if (response.statusCode() != 200) {
            throw new IOException("failed to fetch skills list: HTTP " + response.statusCode() + " " + body);
        }

        try {
            return MAPPER.readValue(body, new TypeReference<List<AvailableSkill>>() {});
        } catch (Exception e) {
            throw new IOException("failed to parse skills list: " + e.getMessage(), e);
        }
    }

    public List<BuiltinSkill> listBuiltinSkills() {
        if (!Files.exists(builtinSkillsDirectory) || !Files.isDirectory(builtinSkillsDirectory)) {
            return List.of();
        }

        List<BuiltinSkill> skills = new ArrayList<>();
        try (Stream<Path> stream = Files.list(builtinSkillsDirectory)) {
            stream.filter(Files::isDirectory).sorted().forEach(path -> skills.add(new BuiltinSkill(
                path.getFileName().toString(),
                path.toString(),
                true,
                extractDescription(path.resolve("SKILL.md"))
            )));
        } catch (IOException ignored) {
            return List.of();
        }
        return skills;
    }

    public List<BuiltinSkill> installBuiltinSkills() throws IOException {
        List<BuiltinSkill> builtin = listBuiltinSkills();
        Path destinationRoot = workspace.resolve("skills");
        Files.createDirectories(destinationRoot);

        for (BuiltinSkill skill : builtin) {
            Path source = Path.of(skill.path());
            Path destination = destinationRoot.resolve(skill.name());
            copyDirectory(source, destination);
        }
        return builtin;
    }

    private HttpResponse<InputStream> requestText(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(REQUEST_TIMEOUT)
            .GET()
            .build();
        return httpClient.send(request, HttpClientSupport.inputStreamBodyHandler(MAX_RESPONSE_BYTES));
    }

    private String readResponseBody(HttpResponse<InputStream> response) throws IOException {
        try (InputStream stream = response == null ? null : response.body()) {
            return HttpResponseReader.readBodyAsString(stream, MAX_RESPONSE_BYTES);
        }
    }

    private static String normalizeRepository(String repository) {
        if (repository == null) {
            return "";
        }
        String value = repository.strip();
        value = value.replace('\\', '/');
        value = value.replaceFirst("(?i)^https?://github\\.com/", "");
        value = value.replaceAll("^/+", "");
        value = value.replaceAll("/+$", "");
        return value;
    }

    private static String extractDescription(Path skillFile) {
        if (!Files.exists(skillFile)) {
            return "";
        }
        try {
            String content = Files.readString(skillFile);
            Matcher matcher = FRONTMATTER_PATTERN.matcher(content);
            if (!matcher.find()) {
                return "";
            }
            String frontmatter = matcher.group(1);
            for (String line : frontmatter.split("\\R")) {
                String trimmed = line.trim();
                if (trimmed.toLowerCase(Locale.ROOT).startsWith("description:")) {
                    return trimmed.substring("description:".length()).trim().replaceAll("^[\"']|[\"']$", "");
                }
            }
        } catch (IOException ignored) {
            return "";
        }
        return "";
    }

    private static String trimTrailingSlash(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return value.substring(0, end);
    }

    private static void copyDirectory(Path source, Path target) throws IOException {
        if (!Files.exists(source)) {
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
                    throw new RuntimeException("failed copying builtin skill from " + path + ": " + e.getMessage(), e);
                }
            });
        } catch (RuntimeException e) {
            if (e.getCause() instanceof IOException ioException) {
                throw ioException;
            }
            throw e;
        }
    }

    public record AvailableSkill(
        String name,
        String repository,
        String description,
        String author,
        List<String> tags
    ) {}

    public record BuiltinSkill(
        String name,
        String path,
        boolean enabled,
        String description
    ) {}
}
