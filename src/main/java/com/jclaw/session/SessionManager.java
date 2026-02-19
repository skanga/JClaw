package com.jclaw.session;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonParseException;
import com.jclaw.util.JsonMappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Manages conversation session persistence with atomic saves and thread safety.
 *
 * Thread Safety:
 * - Uses ReentrantReadWriteLock for concurrent reads and exclusive writes
 * - Returns defensive copies to prevent external modification
 * - Uses ConcurrentHashMap for session storage
 *
 * Atomicity:
 * - Saves use temp file + atomic rename pattern
 * - Prevents corruption on crashes
 */
public class SessionManager {
    private static final Logger log = LoggerFactory.getLogger(SessionManager.class);
    private static final ObjectMapper MAPPER = JsonMappers.jsonWithJavaTime();

    private final Path sessionsDir;
    private final ReadWriteLock lock = new ReentrantReadWriteLock();
    private final Map<String, SessionState> sessions = new ConcurrentHashMap<>();

    public SessionManager(String workspace) {
        this.sessionsDir = Path.of(workspace, "sessions");
        try {
            Files.createDirectories(sessionsDir);
        } catch (IOException e) {
            log.error("Failed to create sessions directory", e);
        }
    }

    /**
     * Add a message to a session.
     * Thread-safe and loads session from disk if not in memory.
     *
     * @param sessionKey the session identifier
     * @param message the message to add
     */
    public void addMessage(String sessionKey, Message message) {
        lock.writeLock().lock();
        try {
            SessionState session = sessions.computeIfAbsent(sessionKey, this::loadSessionFromDisk);
            session.messages().add(message);
            session.touch();
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Get all messages for a session.
     * Returns a defensive copy to prevent external modification.
     *
     * @param sessionKey the session identifier
     * @return defensive copy of messages (modifications won't affect stored session)
     */
    public List<Message> getMessages(String sessionKey) {
        lock.readLock().lock();
        try {
            SessionState session = sessions.computeIfAbsent(sessionKey, this::loadSessionFromDisk);
            return new ArrayList<>(session.messages());  // Defensive copy
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Get summary text for a session.
     */
    public String getSummary(String sessionKey) {
        lock.readLock().lock();
        try {
            SessionState session = sessions.computeIfAbsent(sessionKey, this::loadSessionFromDisk);
            return session.summary();
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Set summary text for a session.
     */
    public void setSummary(String sessionKey, String summary) {
        lock.writeLock().lock();
        try {
            SessionState session = sessions.computeIfAbsent(sessionKey, this::loadSessionFromDisk);
            session.summary(summary == null ? "" : summary);
            session.touch();
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Truncate session history to keep only the newest N messages.
     */
    public void truncateHistory(String sessionKey, int keepLast) {
        lock.writeLock().lock();
        try {
            SessionState session = sessions.computeIfAbsent(sessionKey, this::loadSessionFromDisk);
            List<Message> messages = session.messages();

            if (keepLast <= 0) {
                messages.clear();
                session.touch();
                return;
            }

            if (messages.size() <= keepLast) {
                return;
            }

            int startIndex = messages.size() - keepLast;
            List<Message> tail = new ArrayList<>(messages.subList(startIndex, messages.size()));
            messages.clear();
            messages.addAll(tail);
            session.touch();
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Atomically save a session to disk.
     * Uses temp file + rename pattern to prevent corruption on crashes.
     *
     * Pattern:
     * 1. Write to sessionFile.tmp
     * 2. Rename sessionFile.tmp -> sessionFile (atomic on POSIX)
     * 3. If rename fails, cleanup temp file
     *
     * @param sessionKey the session identifier
     * @throws IOException if save fails (caller can retry or handle)
     */
    public void saveSession(String sessionKey) throws IOException {
        lock.writeLock().lock();
        try {
            SessionState session = sessions.get(sessionKey);
            if (session == null || (session.messages().isEmpty() && session.summary().isBlank())) {
                log.debug("No messages to save for session {}", sessionKey);
                return;
            }

            Files.createDirectories(sessionsDir);
            Path sessionFile = sessionsDir.resolve(sanitizeSessionKey(sessionKey) + ".json");
            Path tempFile = Path.of(sessionFile.toString() + ".tmp");

            try {
                // 1. Write to temp file
                SessionSnapshot snapshot = SessionSnapshot.from(sessionKey, session);
                MAPPER.writerWithDefaultPrettyPrinter().writeValue(tempFile.toFile(), snapshot);

                // 2. Atomic rename (POSIX guarantees atomicity)
                try {
                    Files.move(tempFile, sessionFile,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException e) {
                    // Fallback to non-atomic move if ATOMIC_MOVE not supported
                    log.debug("ATOMIC_MOVE not supported, falling back to regular move");
                    Files.move(tempFile, sessionFile, StandardCopyOption.REPLACE_EXISTING);
                }

                log.debug("Saved session {} atomically ({} messages)", sessionKey, session.messages().size());
            } catch (IOException e) {
                // 3. Cleanup temp file on failure
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException cleanupErr) {
                    log.warn("Failed to cleanup temp file {}", tempFile, cleanupErr);
                }

                log.error("Failed to save session {} atomically", sessionKey, e);
                throw e; // Propagate to caller
            }

            log.debug("Saved session {} successfully", sessionKey);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Load session from disk.
     * Called lazily on first access to a session.
     *
     * @param sessionKey the session identifier
     * @return loaded messages or empty list if file doesn't exist
     */
    private SessionState loadSessionFromDisk(String sessionKey) {
        Path sessionFile = sessionsDir.resolve(sanitizeSessionKey(sessionKey) + ".json");
        if (!Files.exists(sessionFile)) {
            log.debug("Session file not found for {}, starting new session", sessionKey);
            return new SessionState(new ArrayList<>(), "", Instant.now(), Instant.now());
        }

        try {
            JsonNode root = MAPPER.readTree(sessionFile.toFile());
            if (root.isArray()) {
                Message[] messages = MAPPER.treeToValue(root, Message[].class);
                log.debug("Loaded legacy session {} from disk ({} messages)", sessionKey, messages.length);
                return new SessionState(
                    new ArrayList<>(List.of(messages)),
                    "",
                    Instant.now(),
                    Instant.now()
                );
            }

            SessionSnapshot snapshot = MAPPER.treeToValue(root, SessionSnapshot.class);
            List<Message> messages = snapshot.messages() == null
                ? new ArrayList<>()
                : new ArrayList<>(snapshot.messages());
            String summary = snapshot.summary() == null ? "" : snapshot.summary();
            Instant created = snapshot.created() == null ? Instant.now() : snapshot.created();
            Instant updated = snapshot.updated() == null ? Instant.now() : snapshot.updated();

            log.debug("Loaded session {} from disk ({} messages)", sessionKey, messages.size());
            return new SessionState(messages, summary, created, updated);
        } catch (IOException e) {
            if (isParseFailure(e)) {
                String message = e.getMessage() == null ? "unknown error" : e.getMessage();
                log.warn("Failed to load session {}, starting fresh: {}", sessionKey, message);
            } else {
                log.error("Failed to load session {}, starting fresh", sessionKey, e);
            }
            return new SessionState(new ArrayList<>(), "", Instant.now(), Instant.now());
        }
    }

    private boolean isParseFailure(IOException e) {
        if (e == null || e.getMessage() == null) {
            return false;
        }
        if (e instanceof JsonParseException) {
            return true;
        }
        String message = e.getMessage().toLowerCase();
        return message.contains("unexpected character")
            || message.contains("json parse")
            || message.contains("unrecognized token")
            || message.contains("expected")
            || message.contains("cannot construct instance")
            || message.contains("cannot deserialize");
    }

    /**
     * Clear a session from memory and disk.
     * Atomically deletes the session file.
     *
     * @param sessionKey the session identifier
     * @throws IOException if file deletion fails
     */
    public void clearSession(String sessionKey) throws IOException {
        lock.writeLock().lock();
        try {
            sessions.remove(sessionKey);
            Path sessionFile = sessionsDir.resolve(sanitizeSessionKey(sessionKey) + ".json");

            try {
                boolean deleted = Files.deleteIfExists(sessionFile);
                if (deleted) {
                    log.info("Cleared session {}", sessionKey);
                } else {
                    log.debug("Session file not found for {}, nothing to clear", sessionKey);
                }
            } catch (IOException e) {
                log.error("Failed to delete session file {}", sessionKey, e);
                throw e;  // Propagate to caller
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Get the number of messages in a session without loading into memory.
     *
     * @param sessionKey the session identifier
     * @return message count, or 0 if session doesn't exist
     */
    public int getMessageCount(String sessionKey) {
        lock.readLock().lock();
        try {
            SessionState session = sessions.get(sessionKey);
            if (session != null) {
                return session.messages().size();
            }

            // Not in memory, check disk
            Path sessionFile = sessionsDir.resolve(sanitizeSessionKey(sessionKey) + ".json");
            if (!Files.exists(sessionFile)) {
                return 0;
            }

            SessionState loaded = loadSessionFromDisk(sessionKey);
            return loaded.messages().size();
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Sanitize session key for use as filename.
     * Replaces colons and other problematic characters.
     *
     * @param sessionKey the session identifier
     * @return sanitized filename-safe string
     */
    private String sanitizeSessionKey(String sessionKey) {
        return sessionKey.replace(":", "_")
                        .replace("/", "_")
                        .replace("\\", "_")
                        .replace(" ", "_");
    }

    /**
     * Force save all in-memory sessions to disk.
     * Useful for shutdown or backup scenarios.
     *
     * @throws IOException if any save fails
     */
    public void saveAll() throws IOException {
        lock.writeLock().lock();
        try {
            log.info("Saving all {} in-memory sessions", sessions.size());
            IOException firstError = null;

            for (String sessionKey : sessions.keySet()) {
                try {
                    saveSession(sessionKey);
                } catch (IOException e) {
                    log.error("Failed to save session {} during saveAll", sessionKey, e);
                    if (firstError == null) {
                        firstError = e;
                    }
                }
            }

            if (firstError != null) {
                throw new IOException("Failed to save one or more sessions", firstError);
            }

            log.info("Successfully saved all sessions");
        } finally {
            lock.writeLock().unlock();
        }
    }

    private record SessionSnapshot(
        String key,
        List<Message> messages,
        String summary,
        Instant created,
        Instant updated
    ) {
        private static SessionSnapshot from(String key, SessionState state) {
            return new SessionSnapshot(
                key,
                new ArrayList<>(state.messages()),
                state.summary(),
                state.created(),
                state.updated()
            );
        }
    }

    private static final class SessionState {
        private final List<Message> messages;
        private String summary;
        private final Instant created;
        private Instant updated;

        private SessionState(List<Message> messages, String summary, Instant created, Instant updated) {
            this.messages = messages;
            this.summary = summary == null ? "" : summary;
            this.created = created == null ? Instant.now() : created;
            this.updated = updated == null ? Instant.now() : updated;
        }

        private List<Message> messages() {
            return messages;
        }

        private String summary() {
            return summary;
        }

        private void summary(String value) {
            this.summary = value == null ? "" : value;
        }

        private Instant created() {
            return created;
        }

        private Instant updated() {
            return updated;
        }

        private void touch() {
            this.updated = Instant.now();
        }
    }
}
