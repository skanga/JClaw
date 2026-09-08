package com.jclaw.skills;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.jclaw.util.JsonMappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Loads and manages skills from multiple sources
 * Priority: workspace > global > builtin
 */
public class SkillsLoader {
    private static final Logger log = LoggerFactory.getLogger(SkillsLoader.class);
    private static final ObjectMapper MAPPER = JsonMappers.json();
    private static final Pattern FRONTMATTER_PATTERN = Pattern.compile("^---\\n(.*?)\\n---", Pattern.DOTALL);

    private final String workspace;
    private final String workspaceSkills;
    private final String globalSkills;
    private final String builtinSkills;
    private final SkillManifestLoader manifestLoader = new SkillManifestLoader();

    public SkillsLoader(String workspace, String globalSkills, String builtinSkills) {
        this.workspace = workspace;
        this.workspaceSkills = Path.of(workspace, "skills").toString();
        this.globalSkills = globalSkills != null ? Path.of(globalSkills, "skills").toString() : null;
        this.builtinSkills = builtinSkills;
    }

    /**
     * List all available skills from all sources
     */
    public List<SkillInfo> listSkills() {
        List<SkillInfo> skills = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();

        // Workspace skills (highest priority)
        addSkillsFromDirectory(workspaceSkills, "workspace", skills, seenNames);

        // Global skills
        if (globalSkills != null) {
            addSkillsFromDirectory(globalSkills, "global", skills, seenNames);
        }

        // Builtin skills (lowest priority)
        if (builtinSkills != null) {
            addSkillsFromDirectory(builtinSkills, "builtin", skills, seenNames);
        }

        return skills;
    }

    /**
     * Load a specific skill by name
     */
    public String loadSkill(String name) {
        LoadedSkill skill = findSkill(name).orElse(null);
        return skill == null ? null : skill.content();
    }

    public Optional<LoadedSkill> findSkill(String name) {
        try {
            SkillPaths.validateName(name);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        // Priority: workspace > global > builtin
        LoadedSkill skill = tryLoadSkill(workspaceSkills, "workspace", name);
        if (skill != null) {
            return Optional.of(skill);
        }

        if (globalSkills != null) {
            skill = tryLoadSkill(globalSkills, "global", name);
            if (skill != null) {
                return Optional.of(skill);
            }
        }

        if (builtinSkills != null) {
            skill = tryLoadSkill(builtinSkills, "builtin", name);
            if (skill != null) {
                return Optional.of(skill);
            }
        }

        return Optional.empty();
    }

    public List<Path> skillRoots() {
        List<Path> roots = new ArrayList<>();
        roots.add(Path.of(workspaceSkills));
        if (globalSkills != null) roots.add(Path.of(globalSkills));
        if (builtinSkills != null) roots.add(Path.of(builtinSkills));
        return List.copyOf(roots);
    }

    /** Resolve inputs without reading content; the registry authorizes before loading. */
    public List<Path> skillFiles(String name) throws IOException {
        SkillPaths.validateName(name);
        for (Path root : skillRoots()) {
            Path directory = SkillPaths.resolve(root, name);
            if (!Files.isDirectory(directory)) continue;
            Path skill = SkillPaths.file(directory, "SKILL.md");
            if (!Files.isRegularFile(skill)) continue;
            List<Path> files = new ArrayList<>();
            files.add(skill);
            Path manifest = SkillPaths.file(directory, "manifest.json");
            if (Files.exists(manifest)) files.add(manifest);
            return List.copyOf(files);
        }
        return List.of();
    }

    /**
     * Build XML summary of all skills for agent context
     */
    public String buildSkillsSummary() {
        List<SkillInfo> skills = listSkills();
        if (skills.isEmpty()) {
            return "";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("<skills>\n");

        for (SkillInfo skill : skills) {
            sb.append("  <skill>\n");
            sb.append("    <name>").append(escapeXml(skill.name())).append("</name>\n");
            sb.append("    <description>").append(escapeXml(skill.description())).append("</description>\n");
            sb.append("    <location>").append(escapeXml(skill.path())).append("</location>\n");
            sb.append("    <source>").append(skill.source()).append("</source>\n");
            if (!skill.capabilities().isEmpty()) {
                sb.append("    <capabilities>")
                    .append(escapeXml(String.join(", ", skill.capabilities())))
                    .append("</capabilities>\n");
            }
            sb.append("  </skill>\n");
        }

        sb.append("</skills>");
        return sb.toString();
    }

    /**
     * Add skills from a directory
     */
    private void addSkillsFromDirectory(String directory, String source, List<SkillInfo> skills, Set<String> seenNames) {
        Path dir = Path.of(directory);
        if (!Files.exists(dir) || !Files.isDirectory(dir)) {
            return;
        }

        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isDirectory)
                .forEach(skillDir -> {
                    String skillName = skillDir.getFileName().toString();

                    // Skip if already seen (higher priority)
                    if (seenNames.contains(skillName)) {
                        return;
                    }

                    Path skillFile = skillDir.resolve("SKILL.md");
                    if (Files.exists(skillFile)) {
                        try {
                            Path safeDirectory = SkillPaths.resolve(dir, skillName);
                            String content = Files.readString(SkillPaths.file(safeDirectory, "SKILL.md"));
                            SkillMetadata metadata = resolveMetadata(safeDirectory, content, skillName);

                            skills.add(new SkillInfo(
                                skillName,
                                skillFile.toString(),
                                source,
                                metadata.description(),
                                metadata.capabilities()
                            ));

                            seenNames.add(skillName);
                        } catch (IOException | IllegalArgumentException e) {
                            log.warn("Failed to read skill {}", skillName, e);
                        }
                    }
                });
        } catch (IOException e) {
            log.warn("Failed to list skills in {}", directory, e);
        }
    }

    /**
     * Try to load skill from a specific directory
     */
    private LoadedSkill tryLoadSkill(String directory, String source, String name) {
        try {
            Path skillDirectory = SkillPaths.resolve(Path.of(directory), name);
            if (!Files.isDirectory(skillDirectory)) return null;
            Path skillFile = SkillPaths.file(skillDirectory, "SKILL.md");
            if (!Files.exists(skillFile)) return null;
            String content = Files.readString(skillFile);
            SkillMetadata metadata = resolveMetadata(skillFile.getParent(), content, name);
            return new LoadedSkill(
                metadata.name(),
                skillFile,
                source,
                metadata.description(),
                metadata.capabilities(),
                stripFrontmatter(content)
            );
        } catch (IOException | IllegalArgumentException e) {
            log.warn("Failed to load skill {}", name, e);
            return null;
        }
    }

    private SkillMetadata resolveMetadata(Path skillDirectory, String content, String defaultName) {
        SkillMetadata fallback = extractMetadata(content, defaultName);
        try {
            SkillManifestLoader.LoadedManifest loadedManifest = manifestLoader.loadOptional(skillDirectory).orElse(null);
            if (loadedManifest == null) {
                return fallback;
            }
            SkillManifest manifest = loadedManifest.manifest();
            return new SkillMetadata(
                manifest.name(),
                manifest.description(),
                manifest.capabilities()
            );
        } catch (IOException e) {
            log.warn("Failed to parse skill manifest in {}", skillDirectory, e);
            return fallback;
        }
    }

    /**
     * Extract metadata from SKILL.md frontmatter
     */
    private SkillMetadata extractMetadata(String content, String defaultName) {
        String frontmatter = extractFrontmatter(content);
        if (frontmatter == null || frontmatter.isEmpty()) {
            return new SkillMetadata(defaultName, "", Set.of());
        }

        // Try JSON first
        try {
            Map<String, Object> json = MAPPER.readValue(frontmatter, new TypeReference<>() {
            });
            return new SkillMetadata(
                stringValue(json.get("name"), defaultName),
                stringValue(json.get("description"), ""),
                extractCapabilities(json.get("capabilities"))
            );
        } catch (IOException e) {
            // Fall back to simple YAML parsing
            Map<String, Object> yaml = parseSimpleYaml(frontmatter);
            return new SkillMetadata(
                stringValue(yaml.get("name"), defaultName),
                stringValue(yaml.get("description"), ""),
                extractCapabilities(yaml.get("capabilities"))
            );
        }
    }

    /**
     * Extract YAML/JSON frontmatter between --- markers
     */
    private String extractFrontmatter(String content) {
        Matcher matcher = FRONTMATTER_PATTERN.matcher(content);
        if (matcher.find()) {
            return matcher.group(1);
        }
        return null;
    }

    /**
     * Strip frontmatter from content
     */
    private String stripFrontmatter(String content) {
        return FRONTMATTER_PATTERN.matcher(content).replaceFirst("");
    }

    /**
     * Parse simple YAML format (key: value)
     */
    private Map<String, Object> parseSimpleYaml(String content) {
        Map<String, Object> result = new HashMap<>();
        String activeListKey = null;
        List<String> activeList = null;

        for (String line : content.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }

            if (activeListKey != null && trimmed.startsWith("- ")) {
                activeList.add(trimmed.substring(2).trim().replaceAll("^[\"']|[\"']$", ""));
                continue;
            }

            activeListKey = null;
            activeList = null;

            String[] parts = trimmed.split(":", 2);
            if (parts.length == 2) {
                String key = parts[0].trim();
                String value = parts[1].trim();
                if (value.isEmpty()) {
                    activeListKey = key;
                    activeList = new ArrayList<>();
                    result.put(key, activeList);
                    continue;
                }
                value = value.replaceAll("^[\"']|[\"']$", "");
                if (value.startsWith("[") && value.endsWith("]")) {
                    List<String> items = new ArrayList<>();
                    String inner = value.substring(1, value.length() - 1).trim();
                    if (!inner.isEmpty()) {
                        for (String item : inner.split(",")) {
                            String normalized = item.trim().replaceAll("^[\"']|[\"']$", "");
                            if (!normalized.isEmpty()) {
                                items.add(normalized);
                            }
                        }
                    }
                    result.put(key, items);
                } else {
                    result.put(key, value);
                }
            }
        }

        return result;
    }

    private String stringValue(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? fallback : text;
    }

    private Set<String> extractCapabilities(Object rawValue) {
        if (rawValue == null) {
            return Set.of();
        }

        LinkedHashSet<String> capabilities = new LinkedHashSet<>();
        if (rawValue instanceof Collection<?> collection) {
            for (Object item : collection) {
                addCapability(capabilities, item);
            }
        } else {
            addCapability(capabilities, rawValue);
        }
        return Set.copyOf(capabilities);
    }

    private void addCapability(Set<String> capabilities, Object rawValue) {
        if (rawValue == null) {
            return;
        }
        String value = String.valueOf(rawValue).trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) {
            return;
        }
        if (value.startsWith("[") && value.endsWith("]")) {
            String inner = value.substring(1, value.length() - 1).trim();
            if (inner.isEmpty()) {
                return;
            }
            for (String part : inner.split(",")) {
                addCapability(capabilities, part);
            }
            return;
        }
        capabilities.add(value.replaceAll("^[\"']|[\"']$", ""));
    }

    /**
     * Escape XML special characters
     */
    private String escapeXml(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    /**
     * Metadata extracted from skill frontmatter
     */
    private record SkillMetadata(String name, String description, Set<String> capabilities) {}
}
