package com.jclaw.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

public final class AuthStore {
    private static final String FILE_NAME = "auth.json";
    private static final String APP_DIR = ".jclaw";
    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    private AuthStore() {}

    public record AuthCredential(
        @JsonProperty("access_token") String accessToken,
        @JsonProperty("auth_method") String authMethod,
        @JsonProperty("account_id") String accountId,
        @JsonProperty("refresh_token") String refreshToken,
        @JsonProperty("expires_at") Instant expiresAt
    ) {
        public AuthCredential(String accessToken, String authMethod) {
            this(accessToken, authMethod, null, null, null);
        }
    }

    private record CredentialStore(
        Map<String, AuthCredential> credentials
    ) {}

    public static AuthCredential loadCredential(String provider) {
        String normalized = normalizeProvider(provider);
        if (normalized == null) {
            return null;
        }
        CredentialStore store = readStore();
        return store.credentials().get(normalized);
    }

    public static String loadAccessToken(String provider) {
        AuthCredential credential = loadCredential(provider);
        if (credential == null) {
            return null;
        }
        return credential.accessToken();
    }

    public static void saveCredential(String provider, String accessToken, String authMethod) {
        saveCredential(provider, new AuthCredential(accessToken, authMethod));
    }

    public static void saveCredential(String provider, AuthCredential credential) {
        String normalized = normalizeProvider(provider);
        if (normalized == null) {
            return;
        }

        Map<String, AuthCredential> credentials = new HashMap<>(readStore().credentials());
        if (credential == null || credential.accessToken() == null || credential.accessToken().isBlank()) {
            credentials.remove(normalized);
        } else {
            credentials.put(normalized, credential);
        }
        writeStore(new CredentialStore(credentials));
    }

    public static void deleteCredential(String provider) {
        saveCredential(provider, null, null);
    }

    public static void deleteAll() {
        writeStore(new CredentialStore(new HashMap<>()));
    }

    public static boolean hasCredential(String provider) {
        String token = loadAccessToken(provider);
        return token != null && !token.isBlank();
    }

    private static CredentialStore readStore() {
        Path path = authStorePath();
        if (!Files.exists(path)) {
            return new CredentialStore(new HashMap<>());
        }

        try {
            CredentialStore store = MAPPER.readValue(path.toFile(), CredentialStore.class);
            if (store == null || store.credentials() == null) {
                return new CredentialStore(new HashMap<>());
            }
            return store;
        } catch (IOException e) {
            return new CredentialStore(new HashMap<>());
        }
    }

    private static void writeStore(CredentialStore store) {
        Path path = authStorePath();
        try {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), store);
        } catch (IOException ignored) {
            // best effort persistence
        }
    }

    private static String normalizeProvider(String provider) {
        return provider == null || provider.isBlank() ? null : provider.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private static Path authStorePath() {
        String override = System.getProperty("jclaw.auth.store");
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        return Path.of(System.getProperty("user.home"), APP_DIR, FILE_NAME);
    }
}
