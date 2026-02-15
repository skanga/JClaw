package com.jclaw.state;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;

/**
 * Manages persistent state for the workspace
 * Tracks last active channel and chat for context
 */
public class StateManager {
    private static final Logger log = LoggerFactory.getLogger(StateManager.class);
    private static final ObjectMapper MAPPER = new ObjectMapper()
        .registerModule(new JavaTimeModule());

    private final Path stateFile;
    private State state;

    public StateManager(String workspace) {
        Path stateDir = Path.of(workspace, "state");
        this.stateFile = stateDir.resolve("state.json");

        try {
            Files.createDirectories(stateDir);
        } catch (IOException e) {
            log.error("Failed to create state directory", e);
        }

        this.state = load();
    }

    /**
     * Set the last active channel
     */
    public synchronized void setLastChannel(String channel) {
        state = new State(channel, state.lastChatId(), Instant.now());
        save();
    }

    /**
     * Set the last active chat ID
     */
    public synchronized void setLastChatID(String chatId) {
        state = new State(state.lastChannel(), chatId, Instant.now());
        save();
    }

    /**
     * Get the last active channel
     */
    public synchronized String getLastChannel() {
        return state.lastChannel();
    }

    /**
     * Get the last active chat ID
     */
    public synchronized String getLastChatID() {
        return state.lastChatId();
    }

    /**
     * Get the timestamp of the last state update
     */
    public synchronized Instant getTimestamp() {
        return state.timestamp();
    }

    /**
     * Load state from disk
     */
    private State load() {
        if (!Files.exists(stateFile)) {
            return new State(null, null, Instant.now());
        }

        try {
            String json = Files.readString(stateFile);
            State loaded = MAPPER.readValue(json, State.class);
            log.debug("Loaded state from {}", stateFile);
            return loaded;
        } catch (IOException e) {
            log.warn("Failed to load state, using empty state", e);
            return new State(null, null, Instant.now());
        }
    }

    /**
     * Atomically save state to disk using temp file + rename
     */
    private void save() {
        try {
            // Ensure parent directory exists
            Files.createDirectories(stateFile.getParent());

            // Write to temp file
            Path tempFile = Path.of(stateFile.toString() + ".tmp");
            String json = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(state);
            Files.writeString(tempFile, json);

            // Atomic rename (ATOMIC_MOVE may not be supported on all filesystems)
            try {
                Files.move(tempFile, stateFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                // Fallback to non-atomic move if ATOMIC_MOVE not supported
                Files.move(tempFile, stateFile, StandardCopyOption.REPLACE_EXISTING);
            }

            log.debug("Saved state to {}", stateFile);
        } catch (IOException e) {
            log.error("Failed to save state", e);
            throw new RuntimeException("Failed to save state", e);
        }
    }

    /**
     * Represents the persistent state
     */
    public record State(
        @JsonProperty("last_channel") String lastChannel,
        @JsonProperty("last_chat_id") String lastChatId,
        Instant timestamp
    ) {
        public State {
            if (timestamp == null) {
                timestamp = Instant.now();
            }
        }
    }
}
