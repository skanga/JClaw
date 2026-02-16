package com.jclaw.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public class ConfigLoader {
    private static final ObjectMapper MAPPER = new ObjectMapper()
        .registerModule(new JavaTimeModule())
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);

    public static Config load(Path configPath) throws IOException {
        return load(configPath, System.getenv());
    }

    static Config load(Path configPath, Map<String, String> environment) throws IOException {
        if (!Files.exists(configPath)) {
            throw new IOException("Config file not found: " + configPath);
        }
        try {
            ObjectNode root = MAPPER.valueToTree(createDefault());

            JsonNode parsed = MAPPER.readTree(configPath.toFile());
            if (parsed != null && !parsed.isObject()) {
                throw new IOException("Invalid config at " + configPath + ": root must be a JSON object");
            }
            if (parsed instanceof ObjectNode parsedObject) {
                deepMerge(root, parsedObject);
            }

            ConfigEnvOverlay.apply(root, MAPPER, environment);
            Config config = MAPPER.treeToValue(root, Config.class);
            validate(config, configPath);
            return config;
        } catch (UnrecognizedPropertyException e) {
            throw new IOException(formatUnknownKeyMessage(configPath, e), e);
        }
    }

    public static void save(Path configPath, Config config) throws IOException {
        Files.createDirectories(configPath.getParent());
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(configPath.toFile(), config);
    }

    public static Config createDefault() {
        return new Config(
            new Config.AgentsConfig(Config.AgentDefaults.createDefault()),
            null, null, null, null, null, null
        );
    }

    public static Path getDefaultConfigPath() {
        return Path.of(System.getProperty("user.home"), ".jclaw", "config.json");
    }

    private static void validate(Config config, Path configPath) throws IOException {
        List<String> errors = new ArrayList<>();

        if (config == null || config.agents() == null || config.agents().defaults() == null) {
            errors.add("agents.defaults is required");
        } else {
            Config.AgentDefaults defaults = config.agents().defaults();
            if (defaults.maxTokens() <= 0) {
                errors.add("agents.defaults.max_tokens must be > 0");
            }
            if (defaults.maxToolIterations() <= 0) {
                errors.add("agents.defaults.max_tool_iterations must be > 0");
            }
        }

        if (config != null && config.gateway() != null) {
            int port = config.gateway().port();
            if (port <= 0 || port > 65535) {
                errors.add("gateway.port must be between 1 and 65535");
            }
        }

        if (config != null && config.heartbeat() != null && config.heartbeat().interval() <= 0) {
            errors.add("heartbeat.interval must be > 0");
        }

        if (!errors.isEmpty()) {
            throw new IOException("Invalid config at " + configPath + ": " + String.join("; ", errors));
        }
    }

    private static String formatUnknownKeyMessage(Path configPath, UnrecognizedPropertyException e) {
        String basePath = formatPathPrefix(e.getPath());
        String fullPath = basePath.isBlank()
            ? e.getPropertyName()
            : basePath + "." + e.getPropertyName();
        return "Invalid config at " + configPath + ": unknown key '" + fullPath + "'";
    }

    private static String formatPathPrefix(List<JsonMappingException.Reference> path) {
        if (path == null || path.isEmpty()) {
            return "";
        }
        return path.stream()
            .map(reference -> {
                if (reference.getFieldName() != null && !reference.getFieldName().isBlank()) {
                    return reference.getFieldName();
                }
                if (reference.getIndex() >= 0) {
                    return "[" + reference.getIndex() + "]";
                }
                return "";
            })
            .filter(segment -> !segment.isBlank())
            .collect(Collectors.joining("."));
    }

    private static void deepMerge(ObjectNode target, ObjectNode source) {
        source.fields().forEachRemaining(entry -> {
            String key = entry.getKey();
            JsonNode sourceValue = entry.getValue();
            JsonNode targetValue = target.get(key);

            if (sourceValue instanceof ObjectNode sourceObject && targetValue instanceof ObjectNode targetObject) {
                deepMerge(targetObject, sourceObject);
            } else {
                target.set(key, sourceValue);
            }
        });
    }
}
