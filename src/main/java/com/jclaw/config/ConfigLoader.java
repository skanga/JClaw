package com.jclaw.config;

import com.jclaw.util.JsonMappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import java.nio.file.InvalidPathException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

public class ConfigLoader {
    private static final ObjectMapper MAPPER = JsonMappers.jsonWithJavaTime()
        .copy()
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
            config = applyGatewayDefaults(config);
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
        return Config.createDefault();
    }

    public static Path getDefaultConfigPath() {
        return Path.of(System.getProperty("user.home"), ".jclaw", "config.json");
    }

    public static Path getDefaultPolicyPath() {
        return Path.of(System.getProperty("user.home"), ".jclaw", "policy.json");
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
            if (config.gateway().trustedHops() != null && config.gateway().trustedHops() <= 0) {
                errors.add("gateway.trusted_hops must be > 0");
            }
            if (config.gateway().bus() != null) {
                Integer inbound = config.gateway().bus().inboundCapacity();
                Integer outbound = config.gateway().bus().outboundCapacity();
                if (inbound != null && inbound <= 0) {
                    errors.add("gateway.bus.inbound_capacity must be > 0");
                }
                if (outbound != null && outbound <= 0) {
                    errors.add("gateway.bus.outbound_capacity must be > 0");
                }
            }
            validateGatewayTlsConfig(config.gateway().tls(), errors);
        }

        if (config != null && config.agents() != null && config.agents().defaults() != null) {
            String workspace = config.agents().defaults().workspace();
            if (workspace == null || workspace.isBlank()) {
                errors.add("agents.defaults.workspace must be set");
            } else {
                validateWorkspacePath(workspace, errors);
            }
        }

        if (config != null && config.heartbeat() != null && config.heartbeat().enabled() && config.heartbeat().interval() <= 0) {
            errors.add("heartbeat.interval must be > 0");
        }

        if (config != null && config.audit() != null && config.audit().enabled()) {
            validateAuditPath(config.audit().path(), errors);
            if (config.audit().maxBytes() <= 0) {
                errors.add("audit.max_bytes must be > 0 when audit is enabled");
            }
        }

        if (!errors.isEmpty()) {
            throw new IOException("Invalid config at " + configPath + ": " + String.join("; ", errors));
        }
    }

    private static void validateWorkspacePath(String configuredPath, List<String> errors) {
        String normalized = resolveTilde(configuredPath);
        try {
            Path.of(normalized);
        } catch (InvalidPathException e) {
            errors.add("agents.defaults.workspace is invalid: " + e.getMessage());
        }
    }

    private static void validateGatewayTlsConfig(Config.GatewayTls tls, List<String> errors) {
        if (tls == null || !tls.enabled()) {
            return;
        }
        if (!hasText(tls.keyStorePath())) {
            errors.add("gateway.tls.key_store_path must be set when gateway.tls.enabled is true");
        }
        if (!hasText(tls.keyStorePassword())) {
            errors.add("gateway.tls.key_store_password must be set when gateway.tls.enabled is true");
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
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
        Iterator <Map.Entry<String, JsonNode>> fieldNames = source.properties().iterator();
        fieldNames.forEachRemaining(entry -> {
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

    private static void validateAuditPath(String configuredPath, List<String> errors) {
        if (configuredPath == null || configuredPath.isBlank()) {
            errors.add("audit.path must be set when audit is enabled");
            return;
        }

        String normalized = resolveTilde(configuredPath);
        Path auditPath;
        try {
            auditPath = Path.of(normalized).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            errors.add("audit.path is invalid: " + e.getMessage());
            return;
        }

        if (Files.exists(auditPath) && Files.isDirectory(auditPath)) {
            errors.add("audit.path must be a file path, not a directory: " + configuredPath);
            return;
        }

        if (Files.exists(auditPath) && !Files.isWritable(auditPath)) {
            errors.add("audit.path is not writable: " + configuredPath);
        }

        Path parent = auditPath.getParent();
        if (parent == null) {
            errors.add("audit.path must include a writable parent directory: " + configuredPath);
            return;
        }

        Path writableParent = nearestExistingDirectory(parent);
        if (writableParent == null) {
            errors.add("audit.path parent directory not found: " + parent);
            return;
        }

        if (!Files.isDirectory(writableParent)) {
            errors.add("audit.path parent is not a directory: " + writableParent);
            return;
        }

        if (!Files.isWritable(writableParent)) {
            errors.add("audit.path parent is not writable: " + writableParent);
        }
    }

    private static String resolveTilde(String configuredPath) {
        if (configuredPath == null) {
            return "";
        }
        if (configuredPath.startsWith("~")) {
            return System.getProperty("user.home") + configuredPath.substring(1);
        }
        return configuredPath;
    }

    private static Path nearestExistingDirectory(Path directory) {
        Path current = directory;
        while (current != null && !Files.exists(current)) {
            current = current.getParent();
        }
        return current;
    }

    private static Config applyGatewayDefaults(Config config) {
        if (config == null || config.gateway() == null) {
            return config;
        }

        Config.GatewayConfig gateway = config.gateway();
        Config.GatewayRateLimit rateLimit = gateway.rateLimit();
        boolean loopbackHost = isLoopbackHost(gateway.host());

        if (!loopbackHost && (rateLimit == null || !rateLimit.enabled())) {
            Config.GatewayRateLimit defaultRateLimit = new Config.GatewayRateLimit(true, 60, 60);
            Config.GatewayConfig hardenedGateway = new Config.GatewayConfig(
                gateway.host(),
                gateway.port(),
                gateway.auth(),
                defaultRateLimit,
                gateway.tls(),
                gateway.maxWebSocketConnections(),
                gateway.allowInsecureHttp(),
                gateway.trustProxy(),
                gateway.trustedHops(),
                gateway.bus()
            );
            return config.withGateway(hardenedGateway);
        }

        return config;
    }

    private static boolean isLoopbackHost(String host) {
        if (host == null) {
            return true;
        }
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        if (normalized.isBlank()) {
            return true;
        }
        if ("localhost".equals(normalized) || "::1".equals(normalized) || "[::1]".equals(normalized)) {
            return true;
        }
        try {
            return InetAddress.getByName(normalized).isLoopbackAddress();
        } catch (Exception e) {
            return false;
        }
    }
}
