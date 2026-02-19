package com.jclaw.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import com.jclaw.util.JsonMappers;
import com.jclaw.util.HttpClientSupport;
import com.jclaw.util.HttpResponseReader;

import java.awt.Desktop;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * OpenAI OAuth browser/device-code login + token refresh.
 */
public class OpenAIOAuthService {
    private static final SecureRandom RNG = new SecureRandom();
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration BROWSER_LOGIN_TIMEOUT = Duration.ofMinutes(5);
    private static final Duration DEVICE_LOGIN_TIMEOUT = Duration.ofMinutes(15);

    private static final String DEFAULT_ISSUER = "https://auth.openai.com";
    private static final String DEFAULT_CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann";
    private static final String DEFAULT_SCOPES = "openid profile email offline_access";
    private static final String DEFAULT_ORIGINATOR = "codex_cli_rs";
    private static final int DEFAULT_PORT = 1455;
    private static final long MAX_RESPONSE_BYTES = HttpResponseReader.DEFAULT_MAX_BYTES;

    private final HttpClient httpClient;
    private final OAuthConfig config;
    private final Duration browserTimeout;
    private final Duration deviceTimeout;

    public OpenAIOAuthService() {
        this(
            HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT).build(),
            openAIOAuthConfig(),
            BROWSER_LOGIN_TIMEOUT,
            DEVICE_LOGIN_TIMEOUT
        );
    }

    public OpenAIOAuthService(HttpClient httpClient, OAuthConfig config) {
        this(httpClient, config, BROWSER_LOGIN_TIMEOUT, DEVICE_LOGIN_TIMEOUT);
    }

    OpenAIOAuthService(HttpClient httpClient, OAuthConfig config, Duration browserTimeout, Duration deviceTimeout) {
        this.httpClient = httpClient == null
            ? HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT).build()
            : httpClient;
        this.config = config == null ? openAIOAuthConfig() : config;
        this.browserTimeout = browserTimeout;
        this.deviceTimeout = deviceTimeout;
    }

    public static OAuthConfig openAIOAuthConfig() {
        String issuer = readProperty("jclaw.openai.oauth.issuer", DEFAULT_ISSUER);
        String clientId = readProperty("jclaw.openai.oauth.client_id", DEFAULT_CLIENT_ID);
        String scopes = readProperty("jclaw.openai.oauth.scopes", DEFAULT_SCOPES);
        String originator = readProperty("jclaw.openai.oauth.originator", DEFAULT_ORIGINATOR);
        int port = readIntProperty("jclaw.openai.oauth.port", DEFAULT_PORT);
        return new OAuthConfig(issuer, clientId, scopes, originator, port);
    }

    public AuthStore.AuthCredential loginBrowser() throws Exception {
        PkceCodes pkce = generatePkce();
        String state = generateState();
        String redirectUri = "http://localhost:" + config.port() + "/auth/callback";
        String authorizeUrl = buildAuthorizeUrl(config, pkce, state, redirectUri);

        CompletableFuture<String> codeFuture = new CompletableFuture<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", config.port()), 0);
        server.createContext("/auth/callback", exchange -> {
            try {
                Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
                String callbackState = query.getOrDefault("state", "");
                if (!state.equals(callbackState)) {
                    byte[] body = "State mismatch".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(400, body.length);
                    exchange.getResponseBody().write(body);
                    codeFuture.completeExceptionally(new IllegalStateException("state mismatch"));
                    return;
                }

                String code = query.getOrDefault("code", "");
                if (code.isBlank()) {
                    String error = query.getOrDefault("error", "no code received");
                    byte[] body = "No authorization code received".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(400, body.length);
                    exchange.getResponseBody().write(body);
                    codeFuture.completeExceptionally(new IllegalStateException(error));
                    return;
                }

                String ok = "<html><body><h2>Authentication successful.</h2><p>You can close this window.</p></body></html>";
                byte[] body = ok.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                codeFuture.complete(code);
            } finally {
                exchange.close();
            }
        });
        server.start();

        try {
            System.out.println("Open this URL to authenticate:");
            System.out.println();
            System.out.println(authorizeUrl);
            System.out.println();
            if (!openBrowser(authorizeUrl)) {
                System.out.println("Could not open browser automatically. Open the URL manually.");
            }
            System.out.println("If you are in a headless environment, use: jclaw auth login --provider openai --device-code");
            System.out.println("Waiting for authentication in browser...");

            String code = codeFuture.get(browserTimeout.toMillis(), TimeUnit.MILLISECONDS);
            return exchangeCodeForTokens(code, pkce.codeVerifier(), redirectUri);
        } catch (TimeoutException e) {
            throw new IOException("authentication timed out after 5 minutes", e);
        } finally {
            server.stop(0);
        }
    }

    public AuthStore.AuthCredential loginDeviceCode() throws Exception {
        String payload = JsonMappers.json().writeValueAsString(Map.of("client_id", config.clientId()));
        HttpResponse<InputStream> response = postJson(trimTrailingSlash(config.issuer()) + "/api/accounts/deviceauth/usercode", payload);
        String responseBody = readResponseBody(response);
        if (response.statusCode() != 200) {
            throw new IOException("device code request failed: " + responseBody);
        }

        DeviceCodeResponse deviceCode = parseDeviceCodeResponse(responseBody);
        int intervalSeconds = normalizeDevicePollInterval(deviceCode.interval());

        System.out.println();
        System.out.println("To authenticate, open this URL in your browser:");
        System.out.println();
        System.out.println("  " + trimTrailingSlash(config.issuer()) + "/codex/device");
        System.out.println();
        System.out.println("Then enter this code: " + deviceCode.userCode());
        System.out.println();
        System.out.println("Waiting for authentication...");

        Instant deadline = Instant.now().plus(deviceTimeout);
        while (Instant.now().isBefore(deadline)) {
            try {
                AuthStore.AuthCredential credential = pollDeviceCode(deviceCode.deviceAuthId(), deviceCode.userCode());
                if (credential != null) {
                    return credential;
                }
            } catch (Exception ignored) {
                // Keep polling until timeout; transient poll failures are expected.
            }
            Thread.sleep(intervalSeconds * 1000L);
        }
        throw new IOException("device code authentication timed out after 15 minutes");
    }

    public AuthStore.AuthCredential refreshAccessToken(AuthStore.AuthCredential credential) throws Exception {
        if (credential == null || credential.refreshToken() == null || credential.refreshToken().isBlank()) {
            throw new IllegalArgumentException("no refresh token available");
        }

        String form = buildForm(Map.of(
            "client_id", config.clientId(),
            "grant_type", "refresh_token",
            "refresh_token", credential.refreshToken(),
            "scope", "openid profile email"
        ));

        HttpResponse<InputStream> response = postForm(trimTrailingSlash(config.issuer()) + "/oauth/token", form);
        String responseBody = readResponseBody(response);
        if (response.statusCode() != 200) {
            throw new IOException("token refresh failed: " + responseBody);
        }

        AuthStore.AuthCredential refreshed = parseTokenResponse(responseBody);
        if ((refreshed.accountId() == null || refreshed.accountId().isBlank())
            && credential.accountId() != null
            && !credential.accountId().isBlank()) {
            return new AuthStore.AuthCredential(
                refreshed.accessToken(),
                refreshed.authMethod(),
                credential.accountId(),
                refreshed.refreshToken(),
                refreshed.expiresAt()
            );
        }
        return refreshed;
    }

    static String buildAuthorizeUrl(OAuthConfig config, PkceCodes pkce, String state, String redirectUri) {
        Map<String, String> params = new HashMap<>();
        params.put("response_type", "code");
        params.put("client_id", config.clientId());
        params.put("redirect_uri", redirectUri);
        params.put("scope", config.scopes());
        params.put("code_challenge", pkce.codeChallenge());
        params.put("code_challenge_method", "S256");
        params.put("id_token_add_organizations", "true");
        params.put("codex_cli_simplified_flow", "true");
        params.put("state", state);
        if (config.originator() != null && !config.originator().isBlank()) {
            params.put("originator", config.originator());
        }
        return trimTrailingSlash(config.issuer()) + "/oauth/authorize?" + buildForm(params);
    }

    private AuthStore.AuthCredential pollDeviceCode(String deviceAuthId, String userCode) throws Exception {
        String payload = JsonMappers.json().writeValueAsString(Map.of(
            "device_auth_id", deviceAuthId,
            "user_code", userCode
        ));
        HttpResponse<InputStream> response = postJson(trimTrailingSlash(config.issuer()) + "/api/accounts/deviceauth/token", payload);
        String responseBody = readResponseBody(response);
        if (response.statusCode() != 200) {
            return null;
        }

        JsonNode json = JsonMappers.json().readTree(responseBody);
        String authorizationCode = json.path("authorization_code").asText("");
        String codeVerifier = json.path("code_verifier").asText("");
        if (authorizationCode.isBlank() || codeVerifier.isBlank()) {
            throw new IOException("device code response missing authorization_code/code_verifier");
        }

        String redirectUri = trimTrailingSlash(config.issuer()) + "/deviceauth/callback";
        return exchangeCodeForTokens(authorizationCode, codeVerifier, redirectUri);
    }

    private AuthStore.AuthCredential exchangeCodeForTokens(String code, String codeVerifier, String redirectUri) throws Exception {
        String form = buildForm(Map.of(
            "grant_type", "authorization_code",
            "code", code,
            "redirect_uri", redirectUri,
            "client_id", config.clientId(),
            "code_verifier", codeVerifier
        ));

        HttpResponse<InputStream> response = postForm(trimTrailingSlash(config.issuer()) + "/oauth/token", form);
        String responseBody = readResponseBody(response);
        if (response.statusCode() != 200) {
            throw new IOException("token exchange failed: " + responseBody);
        }
        return parseTokenResponse(responseBody);
    }

    private AuthStore.AuthCredential parseTokenResponse(String body) throws Exception {
        JsonNode tokenResponse = JsonMappers.json().readTree(body);
        String accessToken = tokenResponse.path("access_token").asText("");
        if (accessToken.isBlank()) {
            throw new IOException("no access token in response");
        }

        String refreshToken = tokenResponse.path("refresh_token").asText("");
        int expiresIn = parseFlexibleInt(tokenResponse.get("expires_in"));
        Instant expiresAt = expiresIn > 0 ? Instant.now().plusSeconds(expiresIn) : null;

        String accountId = extractAccountId(accessToken);
        if (accountId.isBlank()) {
            accountId = extractAccountId(tokenResponse.path("id_token").asText(""));
        }

        return new AuthStore.AuthCredential(
            accessToken,
            "oauth",
            accountId.isBlank() ? null : accountId,
            refreshToken.isBlank() ? null : refreshToken,
            expiresAt
        );
    }

    static String extractAccountId(String jwtLikeToken) {
        if (jwtLikeToken == null || jwtLikeToken.isBlank()) {
            return "";
        }

        String[] parts = jwtLikeToken.split("\\.");
        if (parts.length < 2) {
            return "";
        }

        String payload = parts[1];
        int mod = payload.length() % 4;
        if (mod == 2) {
            payload += "==";
        } else if (mod == 3) {
            payload += "=";
        }

        try {
            byte[] decoded = Base64.getUrlDecoder().decode(payload);
            JsonNode claims = JsonMappers.json().readTree(decoded);
            JsonNode auth = claims.path("https://api.openai.com/auth");
            if (!auth.isObject()) {
                return "";
            }
            return auth.path("chatgpt_account_id").asText("");
        } catch (Exception ignored) {
            return "";
        }
    }

    private HttpResponse<InputStream> postJson(String url, String jsonBody) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(REQUEST_TIMEOUT)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
            .build();
        return sendRequest(request);
    }

    private HttpResponse<InputStream> postForm(String url, String formBody) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(REQUEST_TIMEOUT)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(formBody, StandardCharsets.UTF_8))
            .build();
        return sendRequest(request);
    }

    private HttpResponse<InputStream> sendRequest(HttpRequest request) throws Exception {
        return httpClient.send(request, HttpClientSupport.inputStreamBodyHandler(MAX_RESPONSE_BYTES));
    }

    private String readResponseBody(HttpResponse<InputStream> response) throws IOException {
        try (InputStream stream = response == null ? null : response.body()) {
            return HttpResponseReader.readBodyAsString(stream, MAX_RESPONSE_BYTES);
        }
    }

    static DeviceCodeResponse parseDeviceCodeResponse(String body) throws Exception {
        JsonNode json = JsonMappers.json().readTree(body);
        String deviceAuthId = json.path("device_auth_id").asText("");
        String userCode = json.path("user_code").asText("");
        int interval = parseFlexibleInt(json.get("interval"));
        return new DeviceCodeResponse(deviceAuthId, userCode, interval);
    }

    static int normalizeDevicePollInterval(int intervalSeconds) {
        return intervalSeconds < 1 ? 5 : intervalSeconds;
    }

    static int parseFlexibleInt(JsonNode raw) {
        if (raw == null || raw.isNull()) {
            return 0;
        }
        if (raw.isInt() || raw.isLong()) {
            return raw.asInt();
        }
        if (raw.isTextual()) {
            String value = raw.asText("").trim();
            if (value.isBlank()) {
                return 0;
            }
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("invalid integer value: " + value, e);
            }
        }
        throw new IllegalArgumentException("invalid integer value: " + raw);
    }

    static PkceCodes generatePkce() throws Exception {
        byte[] verifierBytes = new byte[32];
        RNG.nextBytes(verifierBytes);
        String verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(verifierBytes);

        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        byte[] digest = sha256.digest(verifier.getBytes(StandardCharsets.UTF_8));
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest);

        return new PkceCodes(verifier, challenge);
    }

    static String generateState() {
        byte[] state = new byte[32];
        RNG.nextBytes(state);
        StringBuilder sb = new StringBuilder(state.length * 2);
        for (byte b : state) {
            sb.append(String.format(Locale.ROOT, "%02x", b));
        }
        return sb.toString();
    }

    private static boolean openBrowser(String url) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
                return true;
            }

            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            Process process;
            if (os.contains("win")) {
                process = new ProcessBuilder("cmd", "/c", "start", "", url).start();
            } else if (os.contains("mac")) {
                process = new ProcessBuilder("open", url).start();
            } else {
                process = new ProcessBuilder("xdg-open", url).start();
            }
            return process.isAlive() || process.exitValue() == 0;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> result = new HashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return result;
        }
        for (String pair : rawQuery.split("&")) {
            String[] parts = pair.split("=", 2);
            String key = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
            String value = parts.length > 1 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "";
            result.put(key, value);
        }
        return result;
    }

    private static String buildForm(Map<String, String> values) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (!first) {
                sb.append("&");
            }
            first = false;
            sb.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8));
            sb.append("=");
            sb.append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    private static String trimTrailingSlash(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return value.substring(0, end);
    }

    private static String readProperty(String key, String defaultValue) {
        String value = System.getProperty(key);
        return value == null || value.isBlank() ? defaultValue : value;
    }

    private static int readIntProperty(String key, int defaultValue) {
        String value = System.getProperty(key);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public record OAuthConfig(
        String issuer,
        String clientId,
        String scopes,
        String originator,
        int port
    ) {}

    public record PkceCodes(String codeVerifier, String codeChallenge) {}

    record DeviceCodeResponse(String deviceAuthId, String userCode, int interval) {}
}

