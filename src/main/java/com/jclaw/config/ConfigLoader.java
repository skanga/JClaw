package com.jclaw.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;

public class ConfigLoader {
    private static final ObjectMapper MAPPER = new ObjectMapper()
        .registerModule(new JavaTimeModule())
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public static Config load(Path configPath) throws IOException {
        if (!Files.exists(configPath)) {
            throw new IOException("Config file not found: " + configPath);
        }
        return MAPPER.readValue(configPath.toFile(), Config.class);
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
}
