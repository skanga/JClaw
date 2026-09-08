package com.jclaw.skills;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.util.JsonMappers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public class SkillManifestLoader {
    private static final ObjectMapper MAPPER = JsonMappers.json();
    private static final List<String> MANIFEST_FILENAMES = List.of("manifest.json");
    private static final Set<String> ALLOWED_CAPABILITIES = Set.of(
        "read", "write", "shell", "network", "message", "subagent", "cron", "media"
    );

    public Optional<LoadedManifest> loadOptional(Path skillDirectory) throws IOException {
        for (String fileName : MANIFEST_FILENAMES) {
            Path manifestPath = skillDirectory.resolve(fileName);
            if (!Files.exists(manifestPath)) {
                continue;
            }
            try { manifestPath = SkillPaths.file(skillDirectory, fileName); }
            catch (IllegalArgumentException e) { throw new IOException("Invalid manifest path: " + e.getMessage(), e); }
            String content = Files.readString(manifestPath);
            SkillManifest manifest = parse(fileName, content);
            return Optional.of(new LoadedManifest(manifest, fileName, content));
        }
        return Optional.empty();
    }

    public SkillManifest parse(String sourceName, String content) throws IOException {
        if (sourceName != null && !sourceName.toLowerCase(Locale.ROOT).endsWith(".json")) {
            throw new IOException(sourceName + " must be JSON");
        }
        Map<String, Object> raw = parseJson(content);
        return validate(raw, sourceName == null ? "manifest" : sourceName);
    }

    private Map<String, Object> parseJson(String content) throws IOException {
        return MAPPER.readValue(content, new TypeReference<>() {});
    }

    private SkillManifest validate(Map<String, Object> raw, String sourceName) throws IOException {
        String name = stringValue(raw.get("name"));
        String description = stringValue(raw.get("description"));
        String version = stringValue(raw.get("version"));
        Set<String> capabilities = extractCapabilities(raw.get("capabilities"));

        if (name.isBlank()) {
            throw new IOException(sourceName + " is missing required field 'name'");
        }
        if (description.isBlank()) {
            throw new IOException(sourceName + " is missing required field 'description'");
        }
        if (version.isBlank()) {
            throw new IOException(sourceName + " is missing required field 'version'");
        }
        if (capabilities.isEmpty()) {
            throw new IOException(sourceName + " is missing required field 'capabilities'");
        }

        for (String capability : capabilities) {
            if (!ALLOWED_CAPABILITIES.contains(capability)) {
                throw new IOException(sourceName + " has unsupported capability '" + capability + "'");
            }
        }

        return new SkillManifest(name, description, version, capabilities);
    }

    private String stringValue(Object value) {
        if (value == null) {
            return "";
        }
        return String.valueOf(value).trim();
    }

    private Set<String> extractCapabilities(Object rawValue) {
        LinkedHashSet<String> capabilities = new LinkedHashSet<>();
        if (rawValue instanceof Collection<?> collection) {
            for (Object item : collection) {
                addCapability(capabilities, item);
            }
            return Set.copyOf(capabilities);
        }
        addCapability(capabilities, rawValue);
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
            if (!inner.isEmpty()) {
                for (String part : inner.split(",")) {
                    addCapability(capabilities, part);
                }
            }
            return;
        }
        capabilities.add(value.replaceAll("^[\"']|[\"']$", ""));
    }

    public record LoadedManifest(SkillManifest manifest, String fileName, String rawContent) {}
}
