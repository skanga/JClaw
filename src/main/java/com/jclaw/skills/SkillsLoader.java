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
        // Priority: workspace > global > builtin
        String content = tryLoadSkill(workspaceSkills, name);
        if (content != null) {
            return content;
        }

        if (globalSkills != null) {
            content = tryLoadSkill(globalSkills, name);
            if (content != null) {
                return content;
            }
        }

        if (builtinSkills != null) {
            content = tryLoadSkill(builtinSkills, name);
            if (content != null) {
                return content;
            }
        }

        return null;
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
                            String content = Files.readString(skillFile);
                            SkillMetadata metadata = extractMetadata(content, skillName);

                            skills.add(new SkillInfo(
                                skillName,
                                skillFile.toString(),
                                source,
                                metadata.description()
                            ));

                            seenNames.add(skillName);
                        } catch (IOException e) {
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
    private String tryLoadSkill(String directory, String name) {
        Path skillFile = Path.of(directory, name, "SKILL.md");
        if (!Files.exists(skillFile)) {
            return null;
        }

        try {
            String content = Files.readString(skillFile);
            return stripFrontmatter(content);
        } catch (IOException e) {
            log.warn("Failed to load skill {}", name, e);
            return null;
        }
    }

    /**
     * Extract metadata from SKILL.md frontmatter
     */
    private SkillMetadata extractMetadata(String content, String defaultName) {
        String frontmatter = extractFrontmatter(content);
        if (frontmatter == null || frontmatter.isEmpty()) {
            return new SkillMetadata(defaultName, "");
        }

        // Try JSON first
        try {
            Map<String, String> json = MAPPER.readValue(frontmatter, new TypeReference<Map<String, String>>() {});
            return new SkillMetadata(
                json.getOrDefault("name", defaultName),
                json.getOrDefault("description", "")
            );
        } catch (IOException e) {
            // Fall back to simple YAML parsing
            Map<String, String> yaml = parseSimpleYaml(frontmatter);
            return new SkillMetadata(
                yaml.getOrDefault("name", defaultName),
                yaml.getOrDefault("description", "")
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
    private Map<String, String> parseSimpleYaml(String content) {
        Map<String, String> result = new HashMap<>();

        for (String line : content.split("\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }

            String[] parts = line.split(":", 2);
            if (parts.length == 2) {
                String key = parts[0].trim();
                String value = parts[1].trim();
                // Remove quotes
                value = value.replaceAll("^[\"']|[\"']$", "");
                result.put(key, value);
            }
        }

        return result;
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
    private record SkillMetadata(String name, String description) {}
}
