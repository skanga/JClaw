package com.jclaw.config;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Custom deserializer that handles both string and numeric values in JSON arrays.
 * Matches Go's FlexibleStringSlice behavior for allow_from config fields.
 *
 * Examples:
 * - ["alice", "bob"] -> ["alice", "bob"]
 * - [123456, 789012] -> ["123456", "789012"]
 * - ["alice", 123456] -> ["alice", "123456"]
 */
public class FlexibleStringListDeserializer extends JsonDeserializer<List<String>> {

    @Override
    public List<String> deserialize(JsonParser parser, DeserializationContext context)
            throws IOException {
        JsonNode node = parser.getCodec().readTree(parser);
        List<String> result = new ArrayList<>();

        if (node.isArray()) {
            for (JsonNode element : node) {
                if (element.isTextual()) {
                    result.add(element.asText());
                } else if (element.isNumber()) {
                    // Convert number to string (matches Go behavior)
                    result.add(element.asText());
                } else if (element.isNull()) {
                    // Skip null values
                    continue;
                } else {
                    // Fallback: convert to string
                    result.add(element.toString());
                }
            }
        } else if (node.isTextual()) {
            // Single string value
            result.add(node.asText());
        } else if (node.isNumber()) {
            // Single numeric value
            result.add(node.asText());
        }

        return result;
    }
}
