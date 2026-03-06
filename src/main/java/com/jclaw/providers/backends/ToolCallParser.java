package com.jclaw.providers.backends;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.jclaw.util.JsonMappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

public final class ToolCallParser {
    private static final Logger log = LoggerFactory.getLogger(ToolCallParser.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private ToolCallParser() {
    }

    public static int findToolCallsStart(String text) {
        int keyIndex = text == null ? -1 : text.indexOf("\"tool_calls\"");
        if (keyIndex < 0) {
            return -1;
        }
        return text.lastIndexOf('{', keyIndex);
    }

    public static int findMatchingBrace(String text, int startPos) {
        if (startPos < 0 || startPos >= text.length() || text.charAt(startPos) != '{') {
            return -1;
        }

        int depth = 0;
        boolean inString = false;
        boolean escaped = false;

        for (int i = startPos; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }

            if (c == '"') {
                inString = true;
                continue;
            }

            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i + 1;
                }
            }
        }

        return -1;
    }

    public static String stripTrailingEscapedNewline(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }

        String result = value;
        while (true) {
            String stripped = result.stripTrailing();
            if (!stripped.equals(result)) {
                result = stripped;
                continue;
            }
            if (result.endsWith("\\n")) {
                result = result.substring(0, result.length() - 2);
                continue;
            }
            return result;
        }
    }

    public static Map<String, Object> parseArguments(String rawArguments) {
        return parseArguments(rawArguments, "_raw");
    }

    public static Map<String, Object> parseArguments(String rawArguments, String rawKey) {
        if (rawArguments == null || rawArguments.isBlank()) {
            return Map.of();
        }

        try {
            return JsonMappers.json().readValue(rawArguments, MAP_TYPE);
        } catch (Exception e) {
            log.warn("Failed to parse raw arguments JSON for tool call fallback, rawKey={}", rawKey, e);
            String fallbackKey = rawKey == null || rawKey.isBlank() ? "_raw" : rawKey;
            return Map.of(fallbackKey, rawArguments);
        }
    }

    public static Map<String, Object> parseArguments(JsonNode arguments) {
        return parseArguments(arguments, "_raw");
    }

    public static Map<String, Object> parseArguments(JsonNode arguments, String rawKey) {
        if (arguments == null || arguments.isMissingNode() || arguments.isNull()) {
            return Map.of();
        }

        if (arguments.isTextual()) {
            return parseArguments(arguments.asText(), rawKey);
        }

        if (arguments.isObject()) {
            try {
                return JsonMappers.json().convertValue(arguments, MAP_TYPE);
            } catch (Exception e) {
                log.warn(
                    "Failed to convert tool call arguments JsonNode: {}",
                    arguments.getNodeType(),
                    e
                );
                // fall through to return empty map
            }
        }

        return Map.of();
    }
}
