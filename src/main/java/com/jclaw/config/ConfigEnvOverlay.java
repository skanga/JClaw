package com.jclaw.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class ConfigEnvOverlay {
    private static final String PRIMARY_PREFIX = "JCLAW_";

    private ConfigEnvOverlay() {}

    static void apply(ObjectNode root, ObjectMapper mapper, Map<String, String> environment) throws IOException {
        if (root == null || mapper == null || environment == null || environment.isEmpty()) {
            return;
        }

        // agents.defaults
        setString(root, mapper, environment, "AGENTS_DEFAULTS_WORKSPACE", "agents.defaults.workspace");
        setBoolean(root, mapper, environment, "AGENTS_DEFAULTS_RESTRICT_TO_WORKSPACE", "agents.defaults.restrict_to_workspace");
        setString(root, mapper, environment, "AGENTS_DEFAULTS_PROVIDER", "agents.defaults.provider");
        setString(root, mapper, environment, "AGENTS_DEFAULTS_MODEL", "agents.defaults.model");
        setInteger(root, mapper, environment, "AGENTS_DEFAULTS_MAX_TOKENS", "agents.defaults.max_tokens");
        setDouble(root, mapper, environment, "AGENTS_DEFAULTS_TEMPERATURE", "agents.defaults.temperature");
        setInteger(root, mapper, environment, "AGENTS_DEFAULTS_MAX_TOOL_ITERATIONS", "agents.defaults.max_tool_iterations");

        // channels
        setBoolean(root, mapper, environment, "CHANNELS_TELEGRAM_ENABLED", "channels.telegram.enabled");
        setString(root, mapper, environment, "CHANNELS_TELEGRAM_TOKEN", "channels.telegram.token");
        setString(root, mapper, environment, "CHANNELS_TELEGRAM_MEDIUM_PROXY", "channels.telegram.proxy");
        setString(root, mapper, environment, "CHANNELS_TELEGRAM_PROXY", "channels.telegram.proxy");
        setStringList(root, mapper, environment, "CHANNELS_TELEGRAM_ALLOW_FROM", "channels.telegram.allow_from");

        setBoolean(root, mapper, environment, "CHANNELS_DISCORD_ENABLED", "channels.discord.enabled");
        setString(root, mapper, environment, "CHANNELS_DISCORD_TOKEN", "channels.discord.token");
        setStringList(root, mapper, environment, "CHANNELS_DISCORD_ALLOW_FROM", "channels.discord.allow_from");

        setBoolean(root, mapper, environment, "CHANNELS_SLACK_ENABLED", "channels.slack.enabled");
        setString(root, mapper, environment, "CHANNELS_SLACK_BOT_TOKEN", "channels.slack.bot_token");
        setString(root, mapper, environment, "CHANNELS_SLACK_APP_TOKEN", "channels.slack.app_token");
        setStringList(root, mapper, environment, "CHANNELS_SLACK_ALLOW_FROM", "channels.slack.allow_from");

        setBoolean(root, mapper, environment, "CHANNELS_WHATSAPP_ENABLED", "channels.whatsapp.enabled");
        setString(root, mapper, environment, "CHANNELS_WHATSAPP_BRIDGE_URL", "channels.whatsapp.bridge_url");
        setStringList(root, mapper, environment, "CHANNELS_WHATSAPP_ALLOW_FROM", "channels.whatsapp.allow_from");

        // providers
        for (String provider : List.of("ANTHROPIC", "OPENAI", "OPENROUTER", "GROQ", "ZHIPU", "GEMINI", "VLLM", "NVIDIA", "GITHUB_COPILOT")) {
            String providerPath = "providers." + provider.toLowerCase(Locale.ROOT);
            setString(root, mapper, environment, "PROVIDERS_" + provider + "_API_KEY", providerPath + ".api_key");
            setString(root, mapper, environment, "PROVIDERS_" + provider + "_API_BASE", providerPath + ".api_base");
            setString(root, mapper, environment, "PROVIDERS_" + provider + "_PROXY", providerPath + ".proxy");
            setString(root, mapper, environment, "PROVIDERS_" + provider + "_AUTH_METHOD", providerPath + ".auth_method");
            setString(root, mapper, environment, "PROVIDERS_" + provider + "_CONNECT_MODE", providerPath + ".connect_mode");
            if ("OPENAI".equals(provider)) {
                setString(root, mapper, environment, "PROVIDERS_OPENAI_OAUTH_CLIENT_ID", "providers.openai.oauth_client_id");
            }
            setBoolean(
                root,
                mapper,
                environment,
                "PROVIDERS_" + provider + "_ALLOW_DANGEROUS_PERMISSIONS",
                providerPath + ".allow_dangerous_permissions"
            );
        }

        // gateway
        setString(root, mapper, environment, "GATEWAY_HOST", "gateway.host");
        setInteger(root, mapper, environment, "GATEWAY_PORT", "gateway.port");
        setString(root, mapper, environment, "GATEWAY_AUTH_TOKEN", "gateway.auth.token");
        setString(
            root,
            mapper,
            environment,
            "GATEWAY_REQUIRED_TOKEN_HEADER",
            "gateway.auth.required_token_header"
        );
        setBoolean(
            root,
            mapper,
            environment,
            "GATEWAY_AUTH_REQUIRED",
            "gateway.auth.required"
        );
        setInteger(
            root,
            mapper,
            environment,
            "GATEWAY_MAX_WEBSOCKET_CONNECTIONS",
            "gateway.max_websocket_connections"
        );
        setBoolean(
            root,
            mapper,
            environment,
            "GATEWAY_TLS_ENABLED",
            "gateway.tls.enabled"
        );
        setString(root, mapper, environment, "GATEWAY_TLS_KEY_STORE_PATH", "gateway.tls.key_store_path");
        setString(
            root,
            mapper,
            environment,
            "GATEWAY_TLS_KEY_STORE_PASSWORD",
            "gateway.tls.key_store_password"
        );
        setString(
            root,
            mapper,
            environment,
            "GATEWAY_TLS_KEY_MANAGER_PASSWORD",
            "gateway.tls.key_manager_password"
        );
        setString(root, mapper, environment, "GATEWAY_TLS_KEY_STORE_TYPE", "gateway.tls.key_store_type");
        setString(root, mapper, environment, "GATEWAY_TLS_PROTOCOL", "gateway.tls.protocol");
        setBoolean(
            root,
            mapper,
            environment,
            "GATEWAY_RATE_LIMIT_ENABLED",
            "gateway.rate_limit.enabled"
        );
        setInteger(
            root,
            mapper,
            environment,
            "GATEWAY_RATE_LIMIT_MAX_REQUESTS",
            "gateway.rate_limit.max_requests"
        );
        setInteger(
            root,
            mapper,
            environment,
            "GATEWAY_RATE_LIMIT_WINDOW_SECONDS",
            "gateway.rate_limit.window_seconds"
        );

        // audit
        setBoolean(root, mapper, environment, "AUDIT_ENABLED", "audit.enabled");
        setString(root, mapper, environment, "AUDIT_PATH", "audit.path");

        // tools.web
        setBoolean(root, mapper, environment, "TOOLS_WEB_BRAVE_ENABLED", "tools.web.brave.enabled");
        setString(root, mapper, environment, "TOOLS_WEB_BRAVE_API_KEY", "tools.web.brave.api_key");
        setInteger(root, mapper, environment, "TOOLS_WEB_BRAVE_MAX_RESULTS", "tools.web.brave.max_results");

        setBoolean(root, mapper, environment, "TOOLS_WEB_DUCKDUCKGO_ENABLED", "tools.web.duckduckgo.enabled");
        setInteger(root, mapper, environment, "TOOLS_WEB_DUCKDUCKGO_MAX_RESULTS", "tools.web.duckduckgo.max_results");

        // heartbeat
        setBoolean(root, mapper, environment, "HEARTBEAT_ENABLED", "heartbeat.enabled");
        setInteger(root, mapper, environment, "HEARTBEAT_INTERVAL", "heartbeat.interval");

        // devices
        setBoolean(root, mapper, environment, "DEVICES_ENABLED", "devices.enabled");
        setBoolean(root, mapper, environment, "DEVICES_MONITOR_USB", "devices.monitor_usb");
    }

    // TODO: Create some common JSON utils for a lot of these methods and place in util package
    private static void setString(
        ObjectNode root,
        ObjectMapper mapper,
        Map<String, String> environment,
        String envSuffix,
        String jsonPath
    ) {
        EnvValue envValue = find(environment, envSuffix);
        if (envValue == null) {
            return;
        }
        setPath(root, mapper, jsonPath, mapper.getNodeFactory().textNode(envValue.value()));
    }

    private static void setBoolean(
        ObjectNode root,
        ObjectMapper mapper,
        Map<String, String> environment,
        String envSuffix,
        String jsonPath
    ) throws IOException {
        EnvValue envValue = find(environment, envSuffix);
        if (envValue == null) {
            return;
        }
        boolean parsed = parseBoolean(envValue);
        setPath(root, mapper, jsonPath, mapper.getNodeFactory().booleanNode(parsed));
    }

    private static void setInteger(
        ObjectNode root,
        ObjectMapper mapper,
        Map<String, String> environment,
        String envSuffix,
        String jsonPath
    ) throws IOException {
        EnvValue envValue = find(environment, envSuffix);
        if (envValue == null) {
            return;
        }
        int parsed = parseInteger(envValue);
        setPath(root, mapper, jsonPath, mapper.getNodeFactory().numberNode(parsed));
    }

    private static void setDouble(
        ObjectNode root,
        ObjectMapper mapper,
        Map<String, String> environment,
        String envSuffix,
        String jsonPath
    ) throws IOException {
        EnvValue envValue = find(environment, envSuffix);
        if (envValue == null) {
            return;
        }
        double parsed = parseDouble(envValue);
        setPath(root, mapper, jsonPath, mapper.getNodeFactory().numberNode(parsed));
    }

    private static void setStringList(
        ObjectNode root,
        ObjectMapper mapper,
        Map<String, String> environment,
        String envSuffix,
        String jsonPath
    ) throws IOException {
        EnvValue envValue = find(environment, envSuffix);
        if (envValue == null) {
            return;
        }
        setPath(root, mapper, jsonPath, parseStringList(mapper, envValue));
    }

    private static ArrayNode parseStringList(ObjectMapper mapper, EnvValue envValue) throws IOException {
        String rawValue = envValue.value();
        String trimmed = rawValue == null ? "" : rawValue.trim();
        ArrayNode array = mapper.getNodeFactory().arrayNode();
        if (trimmed.isEmpty()) {
            return array;
        }

        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            JsonNode parsedJson = mapper.readTree(trimmed);
            if (!parsedJson.isArray()) {
                throw invalidValue(envValue.name(), rawValue, "a JSON array or comma-separated list");
            }
            for (JsonNode item : parsedJson) {
                if (item.isTextual() || item.isNumber() || item.isBoolean()) {
                    array.add(item.asText());
                } else if (item.isNull()) {
                    array.add("null");
                } else {
                    array.add(item.toString());
                }
            }
            return array;
        }

        for (String part : rawValue.split(",")) {
            String candidate = part.trim();
            if (!candidate.isEmpty()) {
                array.add(candidate);
            }
        }
        return array;
    }

    private static boolean parseBoolean(EnvValue envValue) throws IOException {
        String rawValue = envValue.value();
        String normalized = rawValue == null ? "" : rawValue.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "1", "t", "true" -> true;
            case "0", "f", "false" -> false;
            default -> throw invalidValue(envValue.name(), rawValue, "a boolean (true/false/1/0)");
        };
    }

    private static int parseInteger(EnvValue envValue) throws IOException {
        String rawValue = envValue.value();
        try {
            return Integer.parseInt(rawValue == null ? "" : rawValue.trim());
        } catch (NumberFormatException e) {
            throw invalidValue(envValue.name(), rawValue, "an integer");
        }
    }

    private static double parseDouble(EnvValue envValue) throws IOException {
        String rawValue = envValue.value();
        try {
            return Double.parseDouble(rawValue == null ? "" : rawValue.trim());
        } catch (NumberFormatException e) {
            throw invalidValue(envValue.name(), rawValue, "a floating-point number");
        }
    }

    private static IOException invalidValue(String envName, String actualValue, String expected) {
        return new IOException(
            "Invalid environment variable " + envName + ": expected " + expected + ", got '" + actualValue + "'"
        );
    }

    private static EnvValue find(Map<String, String> environment, String suffix) {
        return lookupIgnoreCase(environment, PRIMARY_PREFIX + suffix);
    }

    private static EnvValue lookupIgnoreCase(Map<String, String> environment, String envName) {
        String directValue = environment.get(envName);
        if (directValue != null || environment.containsKey(envName)) {
            return new EnvValue(envName, directValue);
        }

        for (Map.Entry<String, String> entry : environment.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(envName)) {
                return new EnvValue(entry.getKey(), entry.getValue());
            }
        }
        return null;
    }

    private static void setPath(ObjectNode root, ObjectMapper mapper, String jsonPath, JsonNode value) {
        String[] segments = jsonPath.split("\\.");
        ObjectNode current = root;
        for (int i = 0; i < segments.length - 1; i++) {
            String segment = segments[i];
            JsonNode existing = current.get(segment);
            ObjectNode next;
            if (existing instanceof ObjectNode existingObject) {
                next = existingObject;
            } else {
                next = mapper.getNodeFactory().objectNode();
                current.set(segment, next);
            }
            current = next;
        }
        current.set(segments[segments.length - 1], value);
    }

    private record EnvValue(String name, String value) {}
}


