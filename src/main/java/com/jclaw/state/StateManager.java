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
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Manages persistent workspace state with atomic saves and efficient locking.
 *
 * Thread Safety:
 * - Uses ReadWriteLock for efficient concurrent reads
 * - Write lock for updates (exclusive)
 * - Read lock for queries (shared, multiple readers allowed)
 *
 * Atomicity:
 * - All saves use temp file + atomic rename pattern
 * - Prevents corruption on crashes
 * - Matches Go's picoclaw/pkg/state/state.go semantics
 *
 * Migration:
 * - Automatically migrates from old location (workspace/state.json)
 * - To new location (workspace/state/state.json)
 * - Backward compatible upgrade path
 */
public class StateManager {
    private static final Logger log = LoggerFactory.getLogger(StateManager.class);
    private static final ObjectMapper MAPPER = new ObjectMapper()
        .registerModule(new JavaTimeModule());

    private final ReadWriteLock lock = new ReentrantReadWriteLock();
    private final Path stateFile;
    private State state;

    public StateManager(String workspace) {
        Path stateDir = Path.of(workspace, "state");
        this.stateFile = stateDir.resolve("state.json");
        Path oldStateFile = Path.of(workspace, "state.json");  // Old location

        try {
            Files.createDirectories(stateDir);
        } catch (IOException e) {
            log.error("Failed to create state directory", e);
        }

        // Migration: Try new location first, fallback to old location
        if (!Files.exists(stateFile) && Files.exists(oldStateFile)) {
            // Migrate from old location
            try {
                String json = Files.readString(oldStateFile);
                this.state = MAPPER.readValue(json, State.class);
                saveAtomic();  // Save to new location
                log.info("Migrated state from {} to {}", oldStateFile, stateFile);
            } catch (IOException e) {
                log.warn("Failed to migrate state from old location, using empty state", e);
                this.state = new State(null, null, Instant.now());
            }
        } else {
            this.state = load();
        }
    }

    /**
     * Set the last active channel.
     * Atomically updates and persists the state.
     *
     * @param channel the channel identifier
     * @throws IOException if state cannot be saved
     */
    public void setLastChannel(String channel) throws IOException {
        lock.writeLock().lock();  // Exclusive write lock
        try {
            state = new State(channel, state.lastChatId(), Instant.now());
            saveAtomic();
            log.debug("Set last channel: {}", channel);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Set the last active chat ID.
     * Atomically updates and persists the state.
     *
     * @param chatId the chat identifier
     * @throws IOException if state cannot be saved
     */
    public void setLastChatID(String chatId) throws IOException {
        lock.writeLock().lock();  // Exclusive write lock
        try {
            state = new State(state.lastChannel(), chatId, Instant.now());
            saveAtomic();
            log.debug("Set last chat ID: {}", chatId);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Get the last active channel.
     * Multiple concurrent readers allowed.
     *
     * @return the last channel, or null if not set
     */
    public String getLastChannel() {
        lock.readLock().lock();  // Shared read lock (multiple readers OK)
        try {
            return state.lastChannel();
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Get the last active chat ID.
     * Multiple concurrent readers allowed.
     *
     * @return the last chat ID, or null if not set
     */
    public String getLastChatID() {
        lock.readLock().lock();  // Shared read lock
        try {
            return state.lastChatId();
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Get the timestamp of the last state update.
     * Multiple concurrent readers allowed.
     *
     * @return the timestamp of the last update
     */
    public Instant getTimestamp() {
        lock.readLock().lock();  // Shared read lock
        try {
            return state.timestamp();
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Load state from disk.
     * Returns empty state if file doesn't exist.
     *
     * @return loaded state or empty state
     */
    private State load() {
        if (!Files.exists(stateFile)) {
            log.debug("State file not found, using empty state");
            return new State(null, null, Instant.now());
        }

        try {
            String json = Files.readString(stateFile);
            State loaded = MAPPER.readValue(json, State.class);
            log.debug("Loaded state from {}", stateFile);
            return loaded;
        } catch (IOException e) {
            log.warn("Failed to load state from {}, using empty state", stateFile, e);
            return new State(null, null, Instant.now());
        }
    }

    /**
     * Atomically save state to disk using temp file + rename.
     * Pattern:
     * 1. Write to state.json.tmp
     * 2. Rename state.json.tmp -> state.json (atomic on POSIX)
     * 3. If rename fails, cleanup temp file
     *
     * Must be called with write lock held.
     *
     * @throws IOException if save fails
     */
    private void saveAtomic() throws IOException {
        try {
            // Ensure parent directory exists
            Files.createDirectories(stateFile.getParent());

            // Write to temp file
            Path tempFile = Path.of(stateFile.toString() + ".tmp");
            String json = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(state);
            Files.writeString(tempFile, json);

            // Atomic rename (ATOMIC_MOVE may not be supported on all filesystems)
            try {
                Files.move(tempFile, stateFile,
                          StandardCopyOption.REPLACE_EXISTING,
                          StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                // Fallback to non-atomic move if ATOMIC_MOVE not supported
                log.debug("ATOMIC_MOVE not supported, falling back to regular move");
                Files.move(tempFile, stateFile, StandardCopyOption.REPLACE_EXISTING);
            }

            log.debug("Saved state atomically to {}", stateFile);

        } catch (IOException e) {
            // Cleanup temp file on failure
            Path tempFile = Path.of(stateFile.toString() + ".tmp");
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException cleanupErr) {
                log.warn("Failed to cleanup temp file {}", tempFile, cleanupErr);
            }

            log.error("Failed to save state atomically", e);
            throw e;  // Propagate to caller
        }
    }

    /**
     * Represents the persistent workspace state.
     * Tracks last active channel and chat for context routing.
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
