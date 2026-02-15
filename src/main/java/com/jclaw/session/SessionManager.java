// src/main/java/com/jclaw/session/SessionManager.java
package com.jclaw.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class SessionManager {
    private static final Logger log = LoggerFactory.getLogger(SessionManager.class);
    private static final ObjectMapper MAPPER = new ObjectMapper()
        .registerModule(new JavaTimeModule());

    private final Path sessionsDir;
    private final Map<String, List<Message>> sessions = new ConcurrentHashMap<>();

    public SessionManager(String workspace) {
        this.sessionsDir = Path.of(workspace, "sessions");
        try {
            Files.createDirectories(sessionsDir);
        } catch (IOException e) {
            log.error("Failed to create sessions directory", e);
        }
    }

    public void addMessage(String sessionKey, Message message) {
        sessions.computeIfAbsent(sessionKey, k -> loadSessionFromDisk(k))
               .add(message);
    }

    public List<Message> getMessages(String sessionKey) {
        return sessions.computeIfAbsent(sessionKey, k -> loadSessionFromDisk(k));
    }

    public void saveSession(String sessionKey) {
        List<Message> messages = sessions.get(sessionKey);
        if (messages == null || messages.isEmpty()) {
            return;
        }

        try {
            Path sessionFile = sessionsDir.resolve(sessionKey.replace(":", "_") + ".json");
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(sessionFile.toFile(), messages);
        } catch (IOException e) {
            log.error("Failed to save session {}", sessionKey, e);
        }
    }

    private List<Message> loadSessionFromDisk(String sessionKey) {
        Path sessionFile = sessionsDir.resolve(sessionKey.replace(":", "_") + ".json");
        if (!Files.exists(sessionFile)) {
            return new ArrayList<>();
        }

        try {
            Message[] messages = MAPPER.readValue(sessionFile.toFile(), Message[].class);
            return new ArrayList<>(List.of(messages));
        } catch (IOException e) {
            log.error("Failed to load session {}", sessionKey, e);
            return new ArrayList<>();
        }
    }

    public void clearSession(String sessionKey) {
        sessions.remove(sessionKey);
        Path sessionFile = sessionsDir.resolve(sessionKey.replace(":", "_") + ".json");
        try {
            Files.deleteIfExists(sessionFile);
        } catch (IOException e) {
            log.error("Failed to delete session file {}", sessionKey, e);
        }
    }
}
