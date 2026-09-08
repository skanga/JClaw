package com.jclaw.session;

import com.fasterxml.jackson.annotation.JsonProperty;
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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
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
    private static final int DEFAULT_MAX_IN_MEMORY_SESSIONS = 500;
    private static final Duration DEFAULT_SESSION_IDLE_TIMEOUT = Duration.ofHours(24);

    private final Path sessionsDir;
    private final ReadWriteLock lock = new ReentrantReadWriteLock();
    private final Map<String, SessionState> sessions = new ConcurrentHashMap<>();
    private final int maxInMemorySessions;
    private final Duration sessionIdleTimeout;

    public SessionManager(String workspace) {
        this(workspace, DEFAULT_MAX_IN_MEMORY_SESSIONS, DEFAULT_SESSION_IDLE_TIMEOUT);
    }

    public SessionManager(String workspace, int maxInMemorySessions) {
        this(workspace, maxInMemorySessions, DEFAULT_SESSION_IDLE_TIMEOUT);
    }

    public SessionManager(String workspace, int maxInMemorySessions, Duration sessionIdleTimeout) {
        this.sessionsDir = Path.of(workspace, "sessions");
        this.maxInMemorySessions = maxInMemorySessions <= 0
            ? DEFAULT_MAX_IN_MEMORY_SESSIONS
            : maxInMemorySessions;
        this.sessionIdleTimeout = sessionIdleTimeout == null || sessionIdleTimeout.isNegative() || sessionIdleTimeout.isZero()
            ? DEFAULT_SESSION_IDLE_TIMEOUT
            : sessionIdleTimeout;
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
            persistSessionOnMutation(sessionKey);
            trimInMemorySessionsLocked();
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
        SessionState session = getSession(sessionKey);
        lock.writeLock().lock();
        try {
            SessionState cachedSession = sessions.computeIfAbsent(sessionKey, this::loadSessionFromDisk);
            cachedSession.touch();
            if (session == null || session != cachedSession) {
                trimInMemorySessionsLocked();
            }
            return new ArrayList<>(cachedSession.messages());  // Defensive copy
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Get summary text for a session.
     */
    public String getSummary(String sessionKey) {
        SessionState session = getSession(sessionKey);
        lock.writeLock().lock();
        try {
            SessionState cachedSession = sessions.computeIfAbsent(sessionKey, this::loadSessionFromDisk);
            cachedSession.touch();
            if (session == null || session != cachedSession) {
                trimInMemorySessionsLocked();
            }
            return cachedSession.summary();
        } finally {
            lock.writeLock().unlock();
        }
    }

    public record SummarySnapshot(String key, List<Message> history, String summary, int rounds, Object token) {}

    public SummarySnapshot summarySnapshot(String key) {
        lock.writeLock().lock();
        try {
            SessionState state = sessions.computeIfAbsent(key, this::loadSessionFromDisk);
            return new SummarySnapshot(key, List.copyOf(state.messages()), state.summary(), state.summarizationRounds(), state);
        } finally { lock.writeLock().unlock(); }
    }

    /** Commit exactly the summarized prefix, never a moving tail of the current history. */
    public boolean commitSummary(SummarySnapshot snapshot, int covered, String summary) throws IOException {
        if (summary == null || summary.isBlank() || covered <= 0 || covered > snapshot.history().size()) return false;
        lock.writeLock().lock();
        try {
            SessionState state = sessions.get(snapshot.key());
            if (state == null || state != snapshot.token() || state.summarizationRounds() != snapshot.rounds()
                || state.messages().size() < covered
                || !state.messages().subList(0, covered).equals(snapshot.history().subList(0, covered))) return false;
            List<Message> before = new ArrayList<>(state.messages());
            state.messages().subList(0, covered).clear();
            state.summary(summary);
            state.touch();
            try { saveSessionLocked(snapshot.key()); }
            catch (IOException e) {
                state.messages().clear();
                state.messages().addAll(before);
                state.summary = snapshot.summary();
                state.summarizationRounds = snapshot.rounds();
                throw e;
            }
            return true;
        } finally { lock.writeLock().unlock(); }
    }

    private SessionState getSession(String sessionKey) {
        lock.readLock().lock();
        try {
            return sessions.get(sessionKey);
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Get the number of times this session's history has been summarized.
     * Returns 0 for new or never-summarized sessions.
     */
    public int getSummarizationRounds(String sessionKey) {
        lock.writeLock().lock();
        try {
            SessionState cachedSession = sessions.computeIfAbsent(sessionKey, this::loadSessionFromDisk);
            cachedSession.touch();
            trimInMemorySessionsLocked();
            return cachedSession.summarizationRounds();
        } finally {
            lock.writeLock().unlock();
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
            trimInMemorySessionsLocked();
            persistSessionOnMutation(sessionKey);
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
                trimInMemorySessionsLocked();
                persistSessionOnMutation(sessionKey);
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
            trimInMemorySessionsLocked();
            persistSessionOnMutation(sessionKey);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private void persistSessionOnMutation(String sessionKey) {
        try {
            saveSessionLocked(sessionKey);
        } catch (IOException e) {
            log.warn("Failed to persist session {} after mutation", sessionKey, e);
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
            saveSessionLocked(sessionKey);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private void trimInMemorySessionsLocked() {
        if (sessions.isEmpty()) {
            return;
        }

        List<Map.Entry<String, SessionState>> ordered = new ArrayList<>();

        if (!sessionIdleTimeout.isZero() && !sessionIdleTimeout.isNegative()) {
            Instant staleBefore = Instant.now().minus(sessionIdleTimeout);

            ordered = new ArrayList<>(sessions.entrySet());
            ordered.sort(Comparator.comparing(entry -> entry.getValue().updated()));

            for (Map.Entry<String, SessionState> entry : ordered) {
                if (entry.getValue().updated().isBefore(staleBefore)) {
                    evictFromMemory(entry.getKey(), entry.getValue());
                }
            }
        }

        if (sessions.size() <= maxInMemorySessions) {
            return;
        }

        ordered = new ArrayList<>(sessions.entrySet());
        ordered.sort(Comparator.comparing(entry -> entry.getValue().updated()));

        for (Map.Entry<String, SessionState> entry : ordered) {
            if (sessions.size() <= maxInMemorySessions) {
                return;
            }
            evictFromMemory(entry.getKey(), entry.getValue());
        }
    }

    private boolean evictFromMemory(String sessionKey, SessionState session) {
        try {
            saveSessionLocked(sessionKey);
        } catch (IOException e) {
            log.warn("Failed to flush session {} before eviction", sessionKey, e);
            return false;
        }

        SessionState removed = sessions.remove(sessionKey);
        return removed != null || session == null;
    }

    private void saveSessionLocked(String sessionKey) throws IOException {
        assertWriteLockHeld();

        SessionState session = sessions.get(sessionKey);
        if (session == null || (session.messages().isEmpty() && session.summary().isBlank())) {
            log.debug("No messages to save for session {}", sessionKey);
            return;
        }

        Files.createDirectories(sessionsDir);
        Path sessionFile = sessionsDir.resolve(sanitizeSessionKey(sessionKey) + ".json");
        Path tempFile = Path.of(sessionFile + ".tmp");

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
    }

    private void assertWriteLockHeld() {
        if (lock instanceof ReentrantReadWriteLock rw && !rw.isWriteLockedByCurrentThread()) {
            throw new IllegalStateException("saveSessionLocked requires write lock held by current thread");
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
        Path sessionFile = sessionPathForRead(sessionKey);
        if (!Files.exists(sessionFile)) {
            // New session id's should start clean instead of failing on missing file.
            log.debug("Session file not found for {}, starting new session", sessionKey);
            return new SessionState(new ArrayList<>(), "", Instant.now(), Instant.now());
        }

        try {
            JsonNode root = MAPPER.readTree(sessionFile.toFile());
            if (root == null || !root.isObject() || !sessionKey.equals(root.path("key").asText(null))) {
                log.warn("Session {} has ambiguous or mismatched ownership; explicit recovery is required", sessionFile);
                return new SessionState(new ArrayList<>(), "", Instant.now(), Instant.now());
            }

            SessionSnapshot snapshot = MAPPER.treeToValue(root, SessionSnapshot.class);
            List<Message> messages = snapshot.messages() == null
                ? new ArrayList<>()
                : new ArrayList<>(snapshot.messages());
            String summary = snapshot.summary() == null ? "" : snapshot.summary();
            int summarizationRounds = snapshot.summarizationRounds();
            Instant created = snapshot.created() == null ? Instant.now() : snapshot.created();
            Instant updated = snapshot.updated() == null ? Instant.now() : snapshot.updated();

            log.debug("Loaded session {} from disk ({} messages)", sessionKey, messages.size());
            return new SessionState(messages, summary, summarizationRounds, created, updated);
        } catch (IOException e) {
            // Malformed data can happen during interrupted writes; recover with empty session
            // to keep app functioning and allow persistence to overwrite it later.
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
        // Heuristics for JSON parsing corruption; everything else is treated as I/O failure.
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
                Path legacy = sessionsDir.resolve(legacySessionKey(sessionKey) + ".json");
                if (Files.exists(legacy)) {
                    JsonNode node = MAPPER.readTree(legacy.toFile());
                    if (node != null && node.isObject() && sessionKey.equals(node.path("key").asText(null)))
                        Files.deleteIfExists(legacy);
                }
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

            // Not in memory, check disk (including ownership-validated legacy loading).
            Path sessionFile = sessionPathForRead(sessionKey);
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
    public static String sessionFilename(String sessionKey) {
        return "s-" + hashSessionKey(sessionKey) + ".json";
    }

    private String sanitizeSessionKey(String sessionKey) {
        return "s-" + hashSessionKey(sessionKey);
    }

    private Path sessionPathForRead(String key) {
        Path current = sessionsDir.resolve(sessionFilename(key));
        if (Files.exists(current)) return current;
        Path legacy = sessionsDir.resolve(legacySessionKey(key) + ".json");
        return Files.exists(legacy) ? legacy : current;
    }

    private String legacySessionKey(String sessionKey) {
        String raw = sessionKey == null ? "" : sessionKey;
        String cleaned = raw.replaceAll("[^A-Za-z0-9._-]", "_");
        cleaned = cleaned.replaceAll("_+", "_");
        cleaned = cleaned.replaceAll("^[_\\.]+", ""); // avoid leading underscores/dots and hidden files

        if (cleaned.isBlank()) {
            cleaned = "session";
        }

        final int maxLen = 120;
        if (cleaned.length() > maxLen) {
            String hash = hashSessionKey(raw);
            cleaned = cleaned.substring(0, Math.max(1, maxLen - 17)) + "-" + hash.substring(0, 16);
        }
        return cleaned;
    }

    private static String hashSessionKey(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest((value == null ? "" : value).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required", e);
        }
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
                    saveSessionLocked(sessionKey);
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
        @JsonProperty("summarization_rounds") int summarizationRounds,
        Instant created,
        Instant updated
    ) {
        private static SessionSnapshot from(String key, SessionState state) {
            return new SessionSnapshot(
                key,
                new ArrayList<>(state.messages()),
                state.summary(),
                state.summarizationRounds(),
                state.created(),
                state.updated()
            );
        }
    }

    private static final class SessionState {
        private final List<Message> messages;
        private String summary;
        private int summarizationRounds;
        private final Instant created;
        private volatile Instant updated;

        private SessionState(List<Message> messages, String summary, Instant created, Instant updated) {
            this(messages, summary, 0, created, updated);
        }

        private SessionState(List<Message> messages, String summary, int summarizationRounds,
                             Instant created, Instant updated) {
            this.messages = messages;
            this.summary = summary == null ? "" : summary;
            this.summarizationRounds = Math.max(0, summarizationRounds);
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
            this.summarizationRounds++;
        }

        private int summarizationRounds() {
            return summarizationRounds;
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
