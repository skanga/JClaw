package com.jclaw.skills;

import com.fasterxml.jackson.core.type.TypeReference;
import com.jclaw.util.JsonMappers;
import com.jclaw.util.HttpResponseReader;
import com.jclaw.util.OkHttpClients;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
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
    private final OkHttpClient httpClient;
    private final String rawBaseUrl;
    private final String catalogUrl;
    private final SkillSecurityScanner securityScanner;

    public SkillInstaller(String workspace) {
        this(Path.of(workspace), null,
            OkHttpClients.withTimeouts(REQUEST_TIMEOUT, REQUEST_TIMEOUT, REQUEST_TIMEOUT),
            DEFAULT_RAW_BASE_URL, DEFAULT_CATALOG_URL);
    }

    public SkillInstaller(String workspace, String builtinSkillsDirectory) {
        this(
            Path.of(workspace),
            builtinSkillsDirectory == null ? null : Path.of(builtinSkillsDirectory),
            OkHttpClients.withTimeouts(REQUEST_TIMEOUT, REQUEST_TIMEOUT, REQUEST_TIMEOUT),
            DEFAULT_RAW_BASE_URL,
            DEFAULT_CATALOG_URL
        );
    }

    SkillInstaller(
        Path workspace,
        Path builtinSkillsDirectory,
        OkHttpClient httpClient,
        String rawBaseUrl,
        String catalogUrl
    ) {
        this.workspace = workspace;
        this.httpClient = httpClient;
        this.rawBaseUrl = trimTrailingSlash(rawBaseUrl);
        this.catalogUrl = catalogUrl;
        this.securityScanner = new SkillSecurityScanner();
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
        Path skillDirectory = SkillPaths.resolve(workspace.resolve("skills"), skillName);
        if (Files.exists(skillDirectory)) {
            throw new IllegalArgumentException("skill '" + skillName + "' already exists");
        }

        SkillManifestLoader.LoadedManifest manifest = fetchManifest(repository);
        if (manifest == null) {
            throw new IOException("skill manifest is required (manifest.json)");
        }

        String url = rawBaseUrl + "/" + repository + "/main/SKILL.md";
        try (Response response = requestText(url)) {
            String body = readResponseBody(response);
            if (!response.isSuccessful()) {
                throw new IOException("failed to fetch skill: HTTP " + response.code() + " " + body);
            }

            SkillScanReport report = securityScanner.scan(skillName, skillDirectory, body, manifest.manifest());
            if (report.hasBlockingFindings()) {
                throw new IOException("blocked by skill security scan: " + summarizeBlockingFindings(report));
            }

            Files.createDirectories(skillDirectory);
            Files.writeString(skillDirectory.resolve(manifest.fileName()), manifest.rawContent(), StandardCharsets.UTF_8);
            Files.writeString(skillDirectory.resolve("SKILL.md"), body, StandardCharsets.UTF_8);
        }
    }

    public void uninstall(String skillName) throws IOException {
        if (skillName == null || skillName.isBlank()) {
            throw new IllegalArgumentException("skill name is required");
        }

        Path skillDirectory = SkillPaths.resolve(workspace.resolve("skills"), skillName);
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
        try (Response response = requestText(catalogUrl)) {
            String body = readResponseBody(response);
            if (!response.isSuccessful()) {
                throw new IOException("failed to fetch skills list: HTTP " + response.code() + " " + body);
            }

            try {
                return MAPPER.readValue(body, new TypeReference<>() {
                });
            } catch (Exception e) {
                throw new IOException("failed to parse skills list: " + e.getMessage(), e);
            }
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
            Path destination = SkillPaths.resolve(destinationRoot, skill.name());
            SkillScanReport report = securityScanner.scan(source);
            boolean missingManifest = report.findings().stream().anyMatch(f -> "missing_manifest".equals(f.code()));
            if (missingManifest) {
                throw new IOException("builtin skill '" + skill.name() + "' is missing manifest.json");
            }
            if (report.hasBlockingFindings()) {
                throw new IOException("blocked by skill security scan: builtin skill '" + skill.name()
                    + "' -> " + summarizeBlockingFindings(report));
            }
            copyDirectory(source, destination);
        }
        return builtin;
    }

    public List<SkillScanReport> auditInstalledSkills() throws IOException {
        Path skillsRoot = workspace.resolve("skills");
        if (!Files.exists(skillsRoot) || !Files.isDirectory(skillsRoot)) {
            return List.of();
        }

        List<SkillScanReport> reports = new ArrayList<>();
        try (Stream<Path> stream = Files.list(skillsRoot)) {
            stream
                .filter(Files::isDirectory)
                .sorted()
                .forEach(path -> {
                    try {
                        reports.add(securityScanner.scan(path));
                    } catch (IOException e) {
                        throw new RuntimeException("failed to audit skill: " + e.getMessage(), e);
                    }
                });
        } catch (RuntimeException e) {
            if (e.getCause() instanceof IOException ioException) {
                throw ioException;
            }
            throw e;
        }
        return List.copyOf(reports);
    }

    private Response requestText(String url) throws IOException {
        Request request = new Request.Builder()
            .url(url)
            .get()
            .build();
        return httpClient.newBuilder()
            .callTimeout(REQUEST_TIMEOUT)
            .readTimeout(REQUEST_TIMEOUT)
            .connectTimeout(REQUEST_TIMEOUT)
            .build()
            .newCall(request)
            .execute();
    }

    private String readResponseBody(Response response) throws IOException {
        if (response == null) {
            return "";
        }
        return HttpResponseReader.readBodyAsString(response.body(), MAX_RESPONSE_BYTES);
    }

    private SkillManifestLoader.LoadedManifest fetchManifest(String repository) throws IOException, InterruptedException {
        SkillManifestLoader loader = new SkillManifestLoader();
        for (String fileName : List.of("manifest.json")) {
            String url = rawBaseUrl + "/" + repository + "/main/" + fileName;
            try (Response response = requestText(url)) {
                String body = readResponseBody(response);
                if (response.code() == 404) {
                    continue;
                }
                if (!response.isSuccessful()) {
                    throw new IOException("failed to fetch skill manifest: HTTP " + response.code() + " " + body);
                }
                return new SkillManifestLoader.LoadedManifest(loader.parse(fileName, body), fileName, body);
            }
        }
        return null;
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

    private static String summarizeBlockingFindings(SkillScanReport report) {
        return report.findings().stream()
            .filter(SkillScanFinding::blocking)
            .map(finding -> finding.code() + " (" + finding.severity() + ")")
            .reduce((left, right) -> left + ", " + right)
            .orElse("unknown");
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
                    Path destination = relative.toString().isEmpty() ? target : SkillPaths.file(target, relative.toString());
                    if (Files.isSymbolicLink(path)) throw new IOException("Builtin skill contains symbolic link: " + relative);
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
