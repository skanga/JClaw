package com.jclaw.auth;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class AuthStoreTest {
    @Test
    void testAuthTokenRoundTrip() throws Exception {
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
    void testCredentialMetadataRoundTrip() throws Exception {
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
    void testBackwardCompatibleLoadForLegacyStoreShape() throws Exception {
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
}
