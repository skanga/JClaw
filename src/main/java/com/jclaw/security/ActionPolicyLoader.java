package com.jclaw.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.jclaw.config.ConfigLoader;
import com.jclaw.util.JsonMappers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Map;

public class ActionPolicyLoader {
    private static final ObjectMapper MAPPER = JsonMappers.json();

    public ActionPolicy load(Path globalPath, Path workspacePath) throws IOException {
        JsonNode global = readPolicy(globalPath);
        // Preserve the standalone loader's explicit global allowlist semantics.
        ActionPolicy base = global == null ? ActionPolicy.defaults(null)
            : MAPPER.treeToValue(merge(MAPPER.valueToTree(new ActionPolicy(null, null, null, null, null)), global, ""), ActionPolicy.class);
        return apply(base, readPolicy(workspacePath));
    }

    public ActionPolicy loadForWorkspace(Path workspace) throws IOException {
        ActionPolicy policy = apply(ActionPolicy.defaults(workspace), readPolicy(ConfigLoader.getDefaultPolicyPath()));
        return apply(policy, readPolicy(workspace == null ? null : workspace.resolve(".jclaw/policy.json")));
    }

    private ActionPolicy apply(ActionPolicy base, JsonNode override) throws IOException {
        if (override == null) return base;
        return MAPPER.treeToValue(merge(MAPPER.valueToTree(base), override, ""), ActionPolicy.class);
    }

    /** Merge raw fields before constructor defaulting destroys presence information. */
    private ObjectNode merge(ObjectNode base, JsonNode override, String path) throws IOException {
        Iterator<Map.Entry<String, JsonNode>> fields = override.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            String key = field.getKey();
            String location = path.isEmpty() ? key : path + "." + key;
            JsonNode value = field.getValue(), previous = base.get(key);
            if (value.isNull()) throw new IOException("Invalid policy: null field " + location);
            boolean typeBudget = "budget.maxActionsPerType".equals(path);
            if (previous == null && !typeBudget) throw new IOException("Invalid policy: unknown field " + location);
            if (typeBudget) {
                if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0)
                    throw new IOException("Invalid policy: expected nonnegative integer at " + location);
                base.set(key.toLowerCase(java.util.Locale.ROOT), value);
            } else if (previous.isObject()) {
                if (!value.isObject()) throw new IOException("Invalid policy: expected object at " + location);
                base.set(key, merge((ObjectNode) previous, value, location));
            } else if (previous.isArray()) {
                if (!value.isArray()) throw new IOException("Invalid policy: expected array at " + location);
                ArrayNode array = (ArrayNode) previous;
                for (JsonNode item : value) {
                    if (!item.isTextual()) throw new IOException("Invalid policy: expected string at " + location);
                    boolean found = false;
                    for (JsonNode existing : array) if (existing.equals(item)) { found = true; break; }
                    if (!found) array.add(item);
                }
            } else {
                if (previous.isBoolean() && !value.isBoolean()
                    || previous.isTextual() && !value.isTextual()
                    || previous.isNumber() && (!value.isIntegralNumber() || value.longValue() <= 0))
                    throw new IOException("Invalid policy: invalid value at " + location);
                base.set(key, value);
            }
        }
        return base;
    }

    public void save(Path path, ActionPolicy policy) throws IOException {
        if (path == null) throw new IOException("policy path is required");
        if (path.toAbsolutePath().getParent() != null) Files.createDirectories(path.toAbsolutePath().getParent());
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), policy == null ? ActionPolicy.defaults(null) : policy);
    }

    private JsonNode readPolicy(Path path) throws IOException {
        if (path == null || !Files.exists(path)) return null;
        try {
            JsonNode node = MAPPER.readTree(path.toFile());
            if (node == null || !node.isObject()) throw new IOException("root must be a JSON object");
            return node;
        } catch (IOException e) {
            throw new IOException("Invalid policy at " + path + ": " + e.getMessage(), e);
        }
    }
}
