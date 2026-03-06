package com.jclaw.auth;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.util.JsonMappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileOwnerAttributeView;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Set;
import java.util.TreeMap;

public final class AuthStore {
    private static final Logger log = LoggerFactory.getLogger(AuthStore.class);
    private static final ObjectMapper MAPPER = JsonMappers.jsonWithJavaTime();

    private static final String FILE_NAME = "auth.json";
    private static final String APP_DIR = ".jclaw";
    private static final String CHECKSUM_ALGORITHM = "SHA-256";
    private static final int CURRENT_VERSION = 1;
    private static final Object STORE_LOCK = new Object();
    private static final String DEFAULT_CHECKSUM = "absent";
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
        int version,
        String checksumAlgorithm,
        String checksum,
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
            writeStore(new CredentialStore(CURRENT_VERSION, CHECKSUM_ALGORITHM, DEFAULT_CHECKSUM, credentials));
        }
    }

    public static void deleteCredential(String provider) {
        saveCredential(provider, null, null);
    }

    public static void deleteAll() {
        synchronized (STORE_LOCK) {
            writeStore(new CredentialStore(CURRENT_VERSION, CHECKSUM_ALGORITHM, DEFAULT_CHECKSUM, new HashMap<>()));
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
            return emptyStore();
        }

        try {
            CredentialStore store = MAPPER.readValue(path.toFile(), CredentialStore.class);
            if (store == null) {
                return emptyStore();
            }
            if (store.version() == 0) {
                Map<String, AuthCredential> credentials = sanitizeCredentials(store.credentials());
                return new CredentialStore(0, CHECKSUM_ALGORITHM, DEFAULT_CHECKSUM, credentials);
            }
            if (store.version() != CURRENT_VERSION) {
                log.warn("Unsupported auth store version {} at {}, ignoring file contents", store.version(), path);
                return emptyStore();
            }
            if (!isChecksumValid(store)) {
                log.warn("Auth store checksum invalid at {}, ignoring file contents", path);
                return emptyStore();
            }
            return new CredentialStore(
                store.version(),
                store.checksumAlgorithm(),
                store.checksum(),
                sanitizeCredentials(store.credentials())
            );
        } catch (IOException e) {
            log.warn("Failed to read auth store at {}, using empty credentials: {}", path, e.getMessage());
            return emptyStore();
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
            assert parent != null;
            Path tempPath = Files.createTempFile(
                parent,
                "auth",
                ".json"
            );
            try {
                Map<String, AuthCredential> normalizedCredentials = sanitizeCredentials(store.credentials());
                String checksum = checksum(normalizedCredentials);
                CredentialStore normalizedStore = new CredentialStore(
                    CURRENT_VERSION,
                    CHECKSUM_ALGORITHM,
                    checksum,
                    normalizedCredentials
                );
                String json = MAPPER
                    .writerWithDefaultPrettyPrinter()
                    .writeValueAsString(normalizedStore);
                writeAndSync(tempPath, json);
                hardenPermissions(tempPath);
                moveAtomic(tempPath, absolutePath);
            } finally {
                if (Files.exists(tempPath)) {
                    Files.deleteIfExists(tempPath);
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to persist auth store at " + path, e);
        }
    }

    private static boolean isChecksumValid(CredentialStore store) {
        return CHECKSUM_ALGORITHM.equals(store.checksumAlgorithm())
            && store.checksum() != null
            && store.checksum().equals(checksum(sanitizeCredentials(store.credentials())));
    }

    private static Map<String, AuthCredential> sanitizeCredentials(Map<String, AuthCredential> credentials) {
        if (credentials == null) {
            return new HashMap<>();
        }
        Map<String, AuthCredential> sanitized = new TreeMap<>();
        for (Map.Entry<String, AuthCredential> entry : credentials.entrySet()) {
            if (entry == null || entry.getKey() == null || entry.getKey().isBlank()) {
                continue;
            }
            sanitized.put(entry.getKey().trim().toLowerCase(Locale.ROOT), entry.getValue());
        }
        return sanitized;
    }

    private static String checksum(Map<String, AuthCredential> credentials) {
        try {
            Map<String, AuthCredential> sorted = new TreeMap<>(sanitizeCredentials(credentials));
            String canonical = MAPPER.writeValueAsString(sorted);
            MessageDigest digest = MessageDigest.getInstance(CHECKSUM_ALGORITHM);
            byte[] bytes = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to compute auth store checksum", e);
        }
    }

    private static void writeAndSync(Path path, String content) throws IOException {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        try (FileChannel channel = FileChannel.open(
            path,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE
        )) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
    }

    private static CredentialStore emptyStore() {
        return new CredentialStore(CURRENT_VERSION, CHECKSUM_ALGORITHM, DEFAULT_CHECKSUM, new HashMap<>());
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
        try {
            if (osName.contains("win")) {
                hardenWindowsPermissions(path);
            } else {
                hardenPosixPermissions(path);
            }
        } catch (Exception e) {
            log.warn("Failed to harden auth store permissions for {}. Continuing with filesystem defaults.", path, e);
        }
    }

    private static void hardenPosixPermissions(Path path) throws IOException {
        Files.setPosixFilePermissions(
            path,
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE
            )
        );
    }

    private static void hardenWindowsPermissions(Path path) throws IOException {
        AclFileAttributeView aclFileAttributeView = Files.getFileAttributeView(path, AclFileAttributeView.class);
        if (aclFileAttributeView == null) {
            throw new IOException("ACL attributes are unavailable for " + path);
        }

        FileOwnerAttributeView ownerAttributeView = Files.getFileAttributeView(path, FileOwnerAttributeView.class);
        if (ownerAttributeView == null) {
            throw new IOException("Owner attributes are unavailable for " + path);
        }
        UserPrincipal owner = ownerAttributeView.getOwner();
        if (owner == null) {
            throw new IOException("File owner is unavailable for " + path);
        }

        UserPrincipalLookupService lookupService = path.getFileSystem().getUserPrincipalLookupService();
        UserPrincipal everyone = null;
        for (String principal : Set.of("Everyone", "everyone", "BUILTIN\\Everyone")) {
            try {
                everyone = lookupService.lookupPrincipalByName(principal);
                break;
            } catch (IOException ignored) {
                // Try alternate principal aliases.
            }
        }

        java.util.List<AclEntry> acl = new ArrayList<>();
        acl.add(
            AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .build()
        );
        if (everyone != null) {
            acl.add(
                AclEntry.newBuilder()
                    .setType(AclEntryType.DENY)
                    .setPrincipal(everyone)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                    .build()
            );
        } else {
            throw new IOException("Unable to resolve Everyone principal for " + path);
        }

        aclFileAttributeView.setAcl(acl);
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
