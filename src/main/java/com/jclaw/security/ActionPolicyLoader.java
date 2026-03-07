package com.jclaw.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.config.ConfigLoader;
import com.jclaw.util.JsonMappers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class ActionPolicyLoader {
    private static final ObjectMapper MAPPER = JsonMappers.json();

    public ActionPolicy load(Path globalPath, Path workspacePath) throws IOException {
        ActionPolicy policy = readPolicy(globalPath, null);
        policy = policy == null ? ActionPolicy.defaults(null) : policy;

        ActionPolicy workspacePolicy = readPolicy(workspacePath, "workspace");
        if (workspacePolicy != null) {
            policy = policy.merge(workspacePolicy);
        }
        return policy;
    }

    public ActionPolicy loadForWorkspace(Path workspace) throws IOException {
        Path globalPath = ConfigLoader.getDefaultPolicyPath();
        Path workspacePath = workspace == null ? null : workspace.resolve(".jclaw").resolve("policy.json");
        ActionPolicy policy = ActionPolicy.defaults(workspace);

        ActionPolicy globalPolicy = readPolicy(globalPath, "global");
        if (globalPolicy != null) {
            policy = policy.merge(globalPolicy);
        }
        ActionPolicy workspacePolicy = readPolicy(workspacePath, "workspace");
        if (workspacePolicy != null) {
            policy = policy.merge(workspacePolicy);
        }
        return policy;
    }

    public void save(Path path, ActionPolicy policy) throws IOException {
        if (path == null) {
            throw new IOException("policy path is required");
        }
        Files.createDirectories(path.getParent());
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), policy == null ? ActionPolicy.defaults(null) : policy);
    }

    private ActionPolicy readPolicy(Path path, String label) throws IOException {
        if (path == null || !Files.exists(path)) {
            return null;
        }
        try {
            JsonNode node = MAPPER.readTree(path.toFile());
            if (node != null && !node.isObject()) {
                throw new IOException("Invalid policy at " + path + ": root must be a JSON object");
            }
            return MAPPER.treeToValue(node, ActionPolicy.class);
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("Invalid policy")) {
                throw e;
            }
            String prefix = label == null ? "Invalid policy" : "Invalid policy (" + label + ")";
            throw new IOException(prefix + " at " + path + ": " + e.getMessage(), e);
        }
    }
}
