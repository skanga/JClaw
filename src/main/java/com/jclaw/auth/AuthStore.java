package com.jclaw.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.jclaw.util.JsonMappers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.time.Instant;
import java.nio.file.AtomicMoveNotSupportedException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class AuthStore {
    private static final String FILE_NAME = "auth.json";
    private static final String APP_DIR = ".jclaw";
    private static final Object STORE_LOCK = new Object();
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

        @JsonIgnore
        public boolean isExpired() {
            return expiresAt != null && Instant.now().isAfter(expiresAt);
        }

        @JsonIgnore
        public boolean needsRefresh() {
            return expiresAt != null && Instant.now().plus(Duration.ofMinutes(5)).isAfter(expiresAt);
        }
    }

    private record CredentialStore(
        Map<String, AuthCredential> credentials
    ) {}

    public static AuthCredential loadCredential(String provider) {
        synchronized (STORE_LOCK) {
            String normalized = normalizeProvider(provider);
            if (normalized == null) {
                return null;
            }
            CredentialStore store = readStore();
            return store.credentials().get(normalized);
        }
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
        synchronized (STORE_LOCK) {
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
    }

    public static void deleteCredential(String provider) {
        saveCredential(provider, null, null);
    }

    public static void deleteAll() {
        synchronized (STORE_LOCK) {
            writeStore(new CredentialStore(new HashMap<>()));
        }
    }

    public static boolean hasCredential(String provider) {
        String token = loadAccessToken(provider);
        return token != null && !token.isBlank();
    }

    public static Map<String, AuthCredential> loadCredentials() {
        synchronized (STORE_LOCK) {
            return new HashMap<>(readStore().credentials());
        }
    }

    private static CredentialStore readStore() {
        Path path = authStorePath();
        if (!Files.exists(path)) {
            return new CredentialStore(new HashMap<>());
        }

        try {
            CredentialStore store = JsonMappers.jsonWithJavaTime().readValue(path.toFile(), CredentialStore.class);
            if (store == null || store.credentials() == null) {
                return new CredentialStore(new HashMap<>());
            }
            return store;
        } catch (IOException e) {
            System.err.println("Failed to read auth store at " + path + ", using empty credentials: " + e.getMessage());
            return new CredentialStore(new HashMap<>());
        }
    }

    private static void writeStore(CredentialStore store) {
        Path path = authStorePath();
        Path absolutePath = path.toAbsolutePath();
        try {
            Path parent = absolutePath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tempPath = Files.createTempFile(
                parent,
                "auth",
                ".json"
            );
            try {
                JsonMappers.jsonWithJavaTime()
                    .writerWithDefaultPrettyPrinter()
                    .writeValue(tempPath.toFile(), store);
                hardenPermissions(tempPath);
                moveAtomic(tempPath, absolutePath);
            } finally {
                if (Files.exists(tempPath)) {
                    Files.deleteIfExists(tempPath);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to persist auth store at " + path, e);
        }
    }

    private static void moveAtomic(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void hardenPermissions(Path path) {
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (osName.contains("win")) {
            return;
        }
        try {
            Files.setPosixFilePermissions(
                path,
                Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE
                )
            );
        } catch (UnsupportedOperationException | IOException ignored) {
            // Best effort only.
        }
    }

    private static String normalizeProvider(String provider) {
        return provider == null || provider.isBlank() ? null : provider.trim().toLowerCase(Locale.ROOT);
    }

    private static Path authStorePath() {
        String override = System.getProperty("jclaw.auth.store");
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        return Path.of(System.getProperty("user.home"), APP_DIR, FILE_NAME);
    }
}


