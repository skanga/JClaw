package com.jclaw.auth;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class AuthStoreTest {
    @Test
    void authTokenRoundTrip() throws Exception {
        Path dir = Files.createTempDirectory("jclaw-auth-store-test");
        Path storePath = dir.resolve("auth.json");

        String previous = System.getProperty("jclaw.auth.store");
        try {
            System.setProperty("jclaw.auth.store", storePath.toString());

            AuthStore.saveCredential("openai", "test-token", "token");
            assertEquals("test-token", AuthStore.loadAccessToken("openai"));
            assertTrue(AuthStore.hasCredential("openai"));

            AuthStore.deleteCredential("openai");
            assertFalse(AuthStore.hasCredential("openai"));
            assertNull(AuthStore.loadAccessToken("openai"));
        } finally {
            if (previous == null) {
                System.clearProperty("jclaw.auth.store");
            } else {
                System.setProperty("jclaw.auth.store", previous);
            }

            if (Files.exists(storePath)) {
                Files.delete(storePath);
            }
            Files.delete(dir);
        }
    }

    @Test
    void credentialMetadataRoundTrip() throws Exception {
        Path dir = Files.createTempDirectory("jclaw-auth-store-test");
        Path storePath = dir.resolve("auth.json");

        String previous = System.getProperty("jclaw.auth.store");
        try {
            System.setProperty("jclaw.auth.store", storePath.toString());
            Instant expiresAt = Instant.parse("2026-03-01T00:00:00Z");

            AuthStore.saveCredential(
                "openai",
                new AuthStore.AuthCredential(
                    "access-token",
                    "oauth",
                    "account-123",
                    "refresh-token",
                    expiresAt
                )
            );

            AuthStore.AuthCredential loaded = AuthStore.loadCredential("openai");
            assertNotNull(loaded);
            assertEquals("access-token", loaded.accessToken());
            assertEquals("oauth", loaded.authMethod());
            assertEquals("account-123", loaded.accountId());
            assertEquals("refresh-token", loaded.refreshToken());
            assertEquals(expiresAt, loaded.expiresAt());
            assertEquals("access-token", AuthStore.loadAccessToken("openai"));
        } finally {
            if (previous == null) {
                System.clearProperty("jclaw.auth.store");
            } else {
                System.setProperty("jclaw.auth.store", previous);
            }

            if (Files.exists(storePath)) {
                Files.delete(storePath);
            }
            Files.delete(dir);
        }
    }

    @Test
    void backwardCompatibleLoadForLegacyStoreShape() throws Exception {
        Path dir = Files.createTempDirectory("jclaw-auth-store-test");
        Path storePath = dir.resolve("auth.json");

        String previous = System.getProperty("jclaw.auth.store");
        try {
            System.setProperty("jclaw.auth.store", storePath.toString());
            Files.writeString(storePath, """
                {
                  "credentials": {
                    "openai": {
                      "access_token": "legacy-token",
                      "auth_method": "token"
                    }
                  }
                }
                """);

            AuthStore.AuthCredential loaded = AuthStore.loadCredential("openai");
            assertNotNull(loaded);
            assertEquals("legacy-token", loaded.accessToken());
            assertEquals("token", loaded.authMethod());
            assertNull(loaded.accountId());
            assertNull(loaded.refreshToken());
            assertNull(loaded.expiresAt());
        } finally {
            if (previous == null) {
                System.clearProperty("jclaw.auth.store");
            } else {
                System.setProperty("jclaw.auth.store", previous);
            }

            if (Files.exists(storePath)) {
                Files.delete(storePath);
            }
            Files.delete(dir);
        }
    }

    @Test
    void writeFailureIsNotSwallowed() throws Exception {
        Path dir = Files.createTempDirectory("jclaw-auth-store-test");
        Path storePath = dir.resolve("read-only-path");
        Files.createDirectory(storePath);

        String previous = System.getProperty("jclaw.auth.store");
        try {
            System.setProperty("jclaw.auth.store", storePath.toString());

            IllegalStateException exception = assertThrows(
                IllegalStateException.class,
                () -> AuthStore.saveCredential("openai", "test-token", "token")
            );

            assertTrue(exception.getMessage().contains("Failed to persist auth store at " + storePath));
        } finally {
            if (previous == null) {
                System.clearProperty("jclaw.auth.store");
            } else {
                System.setProperty("jclaw.auth.store", previous);
            }

            if (Files.exists(storePath)) {
                Files.delete(storePath);
            }
            Files.delete(dir);
        }
    }

    @Test
    void permissionHardeningFailureIsNonFatalOnWindows() throws Exception {
        Path dir = Files.createTempDirectory("jclaw-auth-store-test");
        Path storePath = dir.resolve("auth.json");

        String previousPath = System.getProperty("jclaw.auth.store");
        String previousOsName = System.getProperty("os.name");
        try {
            System.setProperty("jclaw.auth.store", storePath.toString());
            System.setProperty("os.name", "Windows 11");
            assertDoesNotThrow(() -> AuthStore.saveCredential("openai", "test-token", "token"));
            assertEquals("test-token", AuthStore.loadAccessToken("openai"));
            assertTrue(Files.exists(storePath));
        } finally {
            if (previousPath == null) {
                System.clearProperty("jclaw.auth.store");
            } else {
                System.setProperty("jclaw.auth.store", previousPath);
            }
            if (previousOsName == null) {
                System.clearProperty("os.name");
            } else {
                System.setProperty("os.name", previousOsName);
            }

            if (Files.exists(storePath)) {
                Files.delete(storePath);
            }
            Files.delete(dir);
        }
    }

    @Test
    void credentialRefreshWindowHelpers() {
        AuthStore.AuthCredential noExpiry = new AuthStore.AuthCredential(
            "token",
            "oauth",
            null,
            "refresh",
            null
        );
        assertFalse(noExpiry.isExpired());
        assertFalse(noExpiry.needsRefresh());

        AuthStore.AuthCredential expired = new AuthStore.AuthCredential(
            "token",
            "oauth",
            null,
            "refresh",
            Instant.now().minusSeconds(10)
        );
        assertTrue(expired.isExpired());
        assertTrue(expired.needsRefresh());

        AuthStore.AuthCredential refreshSoon = new AuthStore.AuthCredential(
            "token",
            "oauth",
            null,
            "refresh",
            Instant.now().plusSeconds(120)
        );
        assertFalse(refreshSoon.isExpired());
        assertTrue(refreshSoon.needsRefresh());

        AuthStore.AuthCredential farFuture = new AuthStore.AuthCredential(
            "token",
            "oauth",
            null,
            "refresh",
            Instant.now().plusSeconds(3600)
        );
        assertFalse(farFuture.isExpired());
        assertFalse(farFuture.needsRefresh());
    }
}
