package com.jclaw.auth;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.jclaw.config.Config;
import com.jclaw.util.OkHttpClients;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class OpenAIOAuthServiceTest {
    @Test
    void openAIOAuthConfigUsesCustomAndDefaultProperties() {
        String previousIssuer = System.getProperty("jclaw.openai.oauth.issuer");
        String previousClientId = System.getProperty("jclaw.openai.oauth.client_id");
        String previousScopes = System.getProperty("jclaw.openai.oauth.scopes");
        String previousOriginator = System.getProperty("jclaw.openai.oauth.originator");
        String previousPort = System.getProperty("jclaw.openai.oauth.port");

        try {
            System.setProperty("jclaw.openai.oauth.issuer", "https://example-openai.com");
            System.setProperty("jclaw.openai.oauth.client_id", "client-123");
            System.setProperty("jclaw.openai.oauth.scopes", "profile email");
            System.setProperty("jclaw.openai.oauth.originator", "tests");
            System.setProperty("jclaw.openai.oauth.port", "1999");

            OpenAIOAuthService.OAuthConfig config = OpenAIOAuthService.openAIOAuthConfig();
            assertEquals("https://example-openai.com", config.issuer());
            assertEquals("client-123", config.clientId());
            assertEquals("profile email", config.scopes());
            assertEquals("tests", config.originator());
            assertEquals(1999, config.port());
        } finally {
            setOrClear("jclaw.openai.oauth.issuer", previousIssuer);
            setOrClear("jclaw.openai.oauth.client_id", previousClientId);
            setOrClear("jclaw.openai.oauth.scopes", previousScopes);
            setOrClear("jclaw.openai.oauth.originator", previousOriginator);
            setOrClear("jclaw.openai.oauth.port", previousPort);
        }
    }

    @Test
    void openAIOAuthConfigUsesProviderOAuthClientId() {
        OpenAIOAuthService.OAuthConfig config = OpenAIOAuthService.openAIOAuthConfig(
            new Config.ProviderInfo(null, null, null, null, null, "provider-client-id", false)
        );
        assertEquals("provider-client-id", config.clientId());
    }

    @Test
    void openAIOAuthConfigFallsBackOnInvalidPortValue() {
        String previousPort = System.getProperty("jclaw.openai.oauth.port");
        try {
            System.setProperty("jclaw.openai.oauth.port", "bad-port");
            OpenAIOAuthService.OAuthConfig config = OpenAIOAuthService.openAIOAuthConfig();
            assertEquals(1455, config.port());
        } finally {
            setOrClear("jclaw.openai.oauth.port", previousPort);
        }
    }

    @Test
    void openAIOAuthServiceAllowsBrowserUrlOnlyForConfiguredIssuerHost() throws Exception {
        OpenAIOAuthService service = new OpenAIOAuthService(
            OkHttpClients.shared(),
            new OpenAIOAuthService.OAuthConfig(
                "https://auth.openai.com",
                "test-client",
                "openid profile email",
                "codex_cli_rs",
                1455
            )
        );

        var isSafeBrowserUrl = OpenAIOAuthService.class.getDeclaredMethod("isSafeBrowserUrl", String.class);
        isSafeBrowserUrl.setAccessible(true);

        assertTrue((Boolean) isSafeBrowserUrl.invoke(service, "https://auth.openai.com/oauth/authorize?foo=bar"));
        assertFalse((Boolean) isSafeBrowserUrl.invoke(service, "https://evil.openai.com"));
        assertFalse((Boolean) isSafeBrowserUrl.invoke(service, "ftp://auth.openai.com"));
        assertFalse((Boolean) isSafeBrowserUrl.invoke(service, "https://example.com"));
    }

    @Test
    void parseQueryParsesEncodedValuesAndNullableInputs() throws Exception {
        var parseQuery = OpenAIOAuthService.class.getDeclaredMethod("parseQuery", String.class);
        parseQuery.setAccessible(true);

        @SuppressWarnings("unchecked")
        var nullResult = (Map<String, String>) parseQuery.invoke(null, new Object[] { null });
        assertTrue(nullResult.isEmpty());

        @SuppressWarnings("unchecked")
        var emptyResult = (Map<String, String>) parseQuery.invoke(null, "  ");
        assertTrue(emptyResult.isEmpty());

        @SuppressWarnings("unchecked")
        var parsed = (Map<String, String>) parseQuery.invoke(
            null,
            "code=abc%20123&state=st%2Ate&flag&empty="
        );
        assertEquals("abc 123", parsed.get("code"));
        assertEquals("st*te", parsed.get("state"));
        assertEquals("", parsed.get("empty"));
        assertFalse(parsed.containsKey("missing"));
    }

    @Test
    void generatePkceAndStateOutputLooksValid() throws Exception {
        OpenAIOAuthService.PkceCodes first = OpenAIOAuthService.generatePkce();
        OpenAIOAuthService.PkceCodes second = OpenAIOAuthService.generatePkce();
        assertNotNull(first.codeVerifier());
        assertNotNull(first.codeChallenge());
        assertNotNull(second.codeVerifier());
        assertNotNull(second.codeChallenge());
        assertNotEquals(first.codeVerifier(), second.codeVerifier());
        assertNotEquals(first.codeChallenge(), second.codeChallenge());
        assertFalse(first.codeVerifier().isBlank());
        assertFalse(first.codeChallenge().isBlank());

        String state = OpenAIOAuthService.generateState();
        assertNotNull(state);
        assertTrue(state.matches("[0-9a-f]{64}"));
    }

    @Test
    void parseTokenResponseParsesValidAndRejectsMissingAccessToken() throws Exception {
        var parseTokenResponse = OpenAIOAuthService.class.getDeclaredMethod("parseTokenResponse", String.class);
        parseTokenResponse.setAccessible(true);
        OpenAIOAuthService service = new OpenAIOAuthService();

        String validBody = """
            {
              "access_token": "access-token",
              "refresh_token": "refresh-token",
              "expires_in": 100,
              "id_token": "%s"
            }
            """.formatted(jwtWithAccount("acct-parse"));

        AuthStore.AuthCredential parsed = (AuthStore.AuthCredential) parseTokenResponse.invoke(service, validBody);
        assertEquals("access-token", parsed.accessToken());
        assertEquals("refresh-token", parsed.refreshToken());
        assertEquals("acct-parse", parsed.accountId());
        assertNotNull(parsed.expiresAt());

        Exception parseFailure = assertThrows(
            Exception.class,
            () -> parseTokenResponse.invoke(
                service,
                """
                {"refresh_token": "missing-access"}
                """
            )
        );
        assertTrue(parseFailure.getCause() != null && parseFailure.getCause().getMessage().contains("no access token"));
    }


    @Test
    void refreshAccessTokenExchangesRefreshTokenAndUpdatesCredential() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/oauth/token", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> form = parseForm(body);
            assertEquals("refresh_token", form.get("grant_type"));
            assertEquals("old-refresh", form.get("refresh_token"));
            assertEquals("test-client", form.get("client_id"));

            respondJson(
                exchange,
                200,
                """
                {
                  "access_token": "new-access",
                  "refresh_token": "new-refresh",
                  "expires_in": 3600,
                  "id_token": "%s"
                }
                """.formatted(jwtWithAccount("acct-42"))
            );
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            OpenAIOAuthService service = new OpenAIOAuthService(
                OkHttpClients.shared(),
                new OpenAIOAuthService.OAuthConfig(
                    "http://localhost:" + port,
                    "test-client",
                    "openid profile email offline_access",
                    "codex_cli_rs",
                    1455
                )
            );

            AuthStore.AuthCredential refreshed = service.refreshAccessToken(
                new AuthStore.AuthCredential(
                    "old-access",
                    "oauth",
                    null,
                    "old-refresh",
                    Instant.now().minusSeconds(60)
                )
            );

            assertNotNull(refreshed);
            assertEquals("new-access", refreshed.accessToken());
            assertEquals("new-refresh", refreshed.refreshToken());
            assertEquals("oauth", refreshed.authMethod());
            assertEquals("acct-42", refreshed.accountId());
            assertNotNull(refreshed.expiresAt());
            assertTrue(refreshed.expiresAt().isAfter(Instant.now().plusSeconds(3000)));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void loginDeviceCodeCompletesWhenTokenEndpointReturnsAuthorizationCode() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext(
            "/api/accounts/deviceauth/usercode",
            exchange -> respondJson(
                exchange,
                200,
                """
                {
                  "device_auth_id": "device-auth-id",
                  "user_code": "ABCD-EFGH",
                  "interval": "1"
                }
                """
            )
        );
        server.createContext(
            "/api/accounts/deviceauth/token",
            exchange -> respondJson(
                exchange,
                200,
                """
                {
                  "authorization_code": "auth-code",
                  "code_verifier": "code-verifier",
                  "code_challenge": "unused"
                }
                """
            )
        );
        server.createContext("/oauth/token", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> form = parseForm(body);
            assertEquals("authorization_code", form.get("grant_type"));
            assertEquals("auth-code", form.get("code"));
            assertEquals("code-verifier", form.get("code_verifier"));
            assertEquals("http://localhost:" + server.getAddress().getPort() + "/deviceauth/callback", form.get("redirect_uri"));

            respondJson(
                exchange,
                200,
                """
                {
                  "access_token": "device-access",
                  "refresh_token": "device-refresh",
                  "expires_in": 1200,
                  "id_token": "%s"
                }
                """.formatted(jwtWithAccount("acct-device"))
            );
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            OpenAIOAuthService service = new OpenAIOAuthService(
                OkHttpClients.shared(),
                new OpenAIOAuthService.OAuthConfig(
                    "http://localhost:" + port,
                    "test-client",
                    "openid profile email offline_access",
                    "codex_cli_rs",
                    1455
                )
            );

            AuthStore.AuthCredential credential = service.loginDeviceCode();

            assertEquals("device-access", credential.accessToken());
            assertEquals("device-refresh", credential.refreshToken());
            assertEquals("acct-device", credential.accountId());
            assertEquals("oauth", credential.authMethod());
            assertNotNull(credential.expiresAt());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void buildAuthorizeUrlIncludesExpectedOAuthAndCodexParameters() {
        OpenAIOAuthService.OAuthConfig config = new OpenAIOAuthService.OAuthConfig(
            "https://auth.openai.com",
            "client-id",
            "openid profile email offline_access",
            "codex_cli_rs",
            1455
        );

        OpenAIOAuthService.PkceCodes pkce = new OpenAIOAuthService.PkceCodes("verifier", "challenge");
        String url = OpenAIOAuthService.buildAuthorizeUrl(
            config,
            pkce,
            "state-123",
            "http://localhost:1455/auth/callback"
        );

        assertTrue(url.contains("/oauth/authorize?"));
        assertTrue(url.contains("client_id=client-id"));
        assertTrue(url.contains("code_challenge=challenge"));
        assertTrue(url.contains("code_challenge_method=S256"));
        assertTrue(url.contains("codex_cli_simplified_flow=true"));
        assertTrue(url.contains("id_token_add_organizations=true"));
        assertTrue(url.contains("state=state-123"));
    }

    @Test
    void normalizeDevicePollIntervalUsesFiveSecondDefault() {
        assertEquals(5, OpenAIOAuthService.normalizeDevicePollInterval(0));
        assertEquals(5, OpenAIOAuthService.normalizeDevicePollInterval(-1));
        assertEquals(3, OpenAIOAuthService.normalizeDevicePollInterval(3));
    }

    @Test
    void parseFlexibleIntSupportsTextAndThrowsForInvalidValues() {
        assertEquals(7, OpenAIOAuthService.parseFlexibleInt(new IntNode(7)));
        assertEquals(15, OpenAIOAuthService.parseFlexibleInt(new TextNode("15")));

        assertThrows(IllegalArgumentException.class, () ->
            OpenAIOAuthService.parseFlexibleInt(new TextNode("n/a")));
        assertThrows(IllegalArgumentException.class,
            () -> OpenAIOAuthService.parseFlexibleInt(new ObjectNode(
                JsonNodeFactory.instance)
            )
        );
    }

    @Test
    void parseDeviceCodeResponseParsesFields() throws Exception {
        OpenAIOAuthService.DeviceCodeResponse parsed = OpenAIOAuthService.parseDeviceCodeResponse(
            "{\"device_auth_id\":\"abc\",\"user_code\":\"CODE\",\"interval\":\"9\"}"
        );

        assertEquals("abc", parsed.deviceAuthId());
        assertEquals("CODE", parsed.userCode());
        assertEquals(9, parsed.interval());
    }

    @Test
    void parseAndExtractAccountIdFromJwtPayload() {
        String token = jwtWithAccount("acct-77");
        assertEquals("acct-77", OpenAIOAuthService.extractAccountId(token));
        assertEquals("", OpenAIOAuthService.extractAccountId("bad-token"));
        assertEquals("", OpenAIOAuthService.extractAccountId("a.b"));
    }

    @Test
    void loginDeviceCodeContinuesAfterTransientPollError() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext(
            "/api/accounts/deviceauth/usercode",
            exchange -> respondJson(
                exchange,
                200,
                """
                {
                  "device_auth_id": "device-auth-id",
                  "user_code": "ABCD-EFGH",
                  "interval": "1"
                }
                """
            )
        );
        AtomicInteger pollCalls = new AtomicInteger();
        server.createContext("/api/accounts/deviceauth/token", exchange -> {
            int call = pollCalls.incrementAndGet();
            if (call == 1) {
                respondJson(
                    exchange,
                    200,
                    """
                    {
                      "authorization_code": "",
                      "code_verifier": ""
                    }
                    """
                );
            } else {
                respondJson(
                    exchange,
                    200,
                    """
                    {
                      "authorization_code": "auth-code",
                      "code_verifier": "code-verifier",
                      "code_challenge": "unused"
                    }
                    """
                );
            }
        });
        server.createContext("/oauth/token", exchange -> respondJson(
            exchange,
            200,
            """
            {
              "access_token": "device-access",
              "refresh_token": "device-refresh",
              "expires_in": 1200
            }
            """
        ));
        server.start();

        try {
            int port = server.getAddress().getPort();
            OpenAIOAuthService service = new OpenAIOAuthService(
                OkHttpClients.shared(),
                new OpenAIOAuthService.OAuthConfig(
                    "http://localhost:" + port,
                    "test-client",
                    "openid profile email offline_access",
                    "codex_cli_rs",
                    1455
                )
            );

            AuthStore.AuthCredential credential = service.loginDeviceCode();
            assertEquals("device-access", credential.accessToken());
            assertTrue(pollCalls.get() >= 2);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void loginDeviceCodeSuppressesInstructionsWhenTestQuietEnabled() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext(
            "/api/accounts/deviceauth/usercode",
            exchange -> respondJson(
                exchange,
                200,
                """
                {
                  "device_auth_id": "device-auth-id",
                  "user_code": "ABCD-EFGH",
                  "interval": "1"
                }
                """
            )
        );
        server.createContext(
            "/api/accounts/deviceauth/token",
            exchange -> respondJson(
                exchange,
                200,
                """
                {
                  "authorization_code": "auth-code",
                  "code_verifier": "code-verifier"
                }
                """
            )
        );
        server.createContext("/oauth/token", exchange -> respondJson(
            exchange,
            200,
            """
            {
              "access_token": "device-access",
              "refresh_token": "device-refresh",
              "expires_in": 1200
            }
            """
        ));
        server.start();

        var previousOut = System.out;
        var previousErr = System.err;
        var previousQuiet = System.getProperty("jclaw.test.quiet");
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();

        try {
            System.setProperty("jclaw.test.quiet", "true");
            System.setOut(new java.io.PrintStream(out));
            System.setErr(new java.io.PrintStream(out));
            int port = server.getAddress().getPort();
            OpenAIOAuthService service = new OpenAIOAuthService(
                OkHttpClients.shared(),
                new OpenAIOAuthService.OAuthConfig(
                    "http://localhost:" + port,
                    "test-client",
                    "openid profile email offline_access",
                    "codex_cli_rs",
                    1455
                )
            );

            AuthStore.AuthCredential credential = service.loginDeviceCode();
            assertEquals("device-access", credential.accessToken());
            assertEquals("", out.toString(StandardCharsets.UTF_8));
        } finally {
            if (previousQuiet == null) {
                System.clearProperty("jclaw.test.quiet");
            } else {
                System.setProperty("jclaw.test.quiet", previousQuiet);
            }
            System.setOut(previousOut);
            System.setErr(previousErr);
            server.stop(0);
        }
    }

    private static String jwtWithAccount(String accountId) {
        String header = "{\"alg\":\"none\"}";
        String payload = """
            {
              \"https://api.openai.com/auth\": {
                \"chatgpt_account_id\": \"%s\"
              }
            }
            """.formatted(accountId).replace("\n", "").replace("  ", "").trim();

        return base64Url(header) + "." + base64Url(payload) + ".sig";
    }

    private static void setOrClear(String property, String value) {
        if (value == null) {
            System.clearProperty(property);
        } else {
            System.setProperty(property, value);
        }
    }

    private static String base64Url(String value) {
        return Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, String> parseForm(String value) {
        Map<String, String> result = new HashMap<>();
        if (value == null || value.isBlank()) {
            return result;
        }
        for (String pair : value.split("&")) {
            String[] parts = pair.split("=", 2);
            String key = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
            String val = parts.length > 1 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "";
            result.put(key, val);
        }
        return result;
    }

    private static void respondJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
