package com.jclaw.providers.backends.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.jclaw.util.HttpResponseReader;
import com.jclaw.util.HttpClientSupport;
import com.jclaw.util.OkHttpClients;
import com.jclaw.providers.ProviderProxy;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.util.JsonMappers;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ConcurrentHashMap;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

public class HttpJsonClient {
    private static final Logger log = LoggerFactory.getLogger(HttpJsonClient.class);
    private static final String CONTENT_TYPE_JSON = "application/json";
    private static final MediaType JSON = MediaType.get(CONTENT_TYPE_JSON);
    private static final int MAX_POST_ATTEMPTS = 3;
    private static final long INITIAL_RETRY_DELAY_MS = 250L;
    private static final long MAX_RETRY_DELAY_MS = 2_000L;
    private static final Set<HttpJsonClient> ACTIVE_INSTANCES = ConcurrentHashMap.newKeySet();
    private static final Thread HTTP_EXECUTOR_SHUTDOWN_HOOK = new Thread(
        HttpJsonClient::shutdownExecutor,
        "jclaw-http-json-client-executor-shutdown"
    );
    private static final long EXECUTOR_SHUTDOWN_TIMEOUT_SECONDS = 5L;

    static {
        Runtime.getRuntime().addShutdownHook(HTTP_EXECUTOR_SHUTDOWN_HOOK);
    }

    private final OkHttpClient client;
    private final ExecutorService httpExecutor;
    private final AtomicBoolean shutdown = new AtomicBoolean();

    public HttpJsonClient() {
        this((String) null);
    }

    public HttpJsonClient(String proxy) {
        this(createClient(proxy));
    }

    HttpJsonClient(OkHttpClient client) {
        this.client = client;
        this.httpExecutor = createHttpExecutor();
        ACTIVE_INSTANCES.add(this);
    }

    public JsonNode postJson(
        String url,
        Map<String, String> headers,
        Map<String, Object> payload,
        ExecutionContext context
    ) throws Exception {
        ExecutionContext effectiveContext = context == null ? ExecutionContext.none() : context;
        effectiveContext.throwIfCancelled();

        String bodyJson = JsonMappers.json().writeValueAsString(payload == null ? Map.of() : payload);
        for (int attempt = 1; attempt <= MAX_POST_ATTEMPTS; attempt++) {
            Response response = null;
            try {
                RequestBody body = RequestBody.create(bodyJson.getBytes(StandardCharsets.UTF_8), JSON);
                Request.Builder requestBuilder = new Request.Builder()
                    .url(url)
                    .post(body);

                if (headers != null) {
                    for (Map.Entry<String, String> entry : headers.entrySet()) {
                        if (entry.getKey() == null || entry.getKey().isBlank() || entry.getValue() == null) {
                            continue;
                        }
                        requestBuilder.header(entry.getKey(), entry.getValue());
                    }
                }

                Call call = client.newCall(requestBuilder.build());
                Future<Response> future = httpExecutor.submit(call::execute);
                response = waitForResponse(call, future, effectiveContext);
                if (response == null) {
                    throw new RuntimeException("empty response");
                }

                ResponseBody responseBody = response.body();
                String responseBodyString = responseBody == null ? "" : HttpResponseReader.readBodyAsString(responseBody);
                if (response.isSuccessful()) {
                    return parseJsonResponse(responseBodyString);
                }
                int code = response.code();
                if (isRetryableStatusCode(code) && attempt < MAX_POST_ATTEMPTS) {
                    long retryDelayMs = resolveRetryDelay(response, attempt);
                    log.warn(
                        "Retryable HTTP {} from {} on attempt {}/{}; retrying after {}ms",
                        code,
                        url,
                        attempt,
                        MAX_POST_ATTEMPTS,
                        retryDelayMs
                    );
                    sleepForRetry(effectiveContext, retryDelayMs);
                    continue;
                }
                throw new RuntimeException("HTTP " + code + " calling " + url + ": " + responseBodyString);
            } catch (CancellationException e) {
                throw e;
            } finally {
                if (response != null) {
                    response.close();
                }
            }
        }
        throw new RuntimeException("request failed after retries: " + url);
    }

    private static boolean isRetryableStatusCode(int code) {
        return code == 429 || code == 502 || code == 503;
    }

    private static long resolveRetryDelay(Response response, int attempt) {
        String retryAfter = response == null ? null : response.header("Retry-After");
        long parsedDelayMs = parseRetryAfterHeader(retryAfter);
        if (parsedDelayMs >= 0) {
            return Math.min(parsedDelayMs, MAX_RETRY_DELAY_MS);
        }
        long exponentialDelayMs = INITIAL_RETRY_DELAY_MS * (1L << Math.max(0, attempt - 1));
        return Math.min(exponentialDelayMs, MAX_RETRY_DELAY_MS);
    }

    private static long parseRetryAfterHeader(String value) {
        if (value == null || value.isBlank()) {
            return -1;
        }
        String trimmed = value.trim();
        try {
            long delaySeconds = Long.parseLong(trimmed);
            return Math.max(0, delaySeconds * 1000L);
        } catch (NumberFormatException ignored) {
            // Some providers send HTTP-date style timestamps which are not supported here.
        }
        try {
            return Math.max(0, Instant.parse(trimmed).toEpochMilli() - Instant.now().toEpochMilli());
        } catch (Exception ignored) {
            return -1;
        }
    }

    private static void sleepForRetry(ExecutionContext context, long delayMs) {
        if (delayMs <= 0) {
            return;
        }
        context.throwIfCancelled();
        long remainingMs = context.remainingMillis();
        long safeDelayMs = remainingMs == Long.MAX_VALUE ? delayMs : Math.min(delayMs, remainingMs);
        if (safeDelayMs <= 0) {
            context.throwIfCancelled();
            throw new CancellationException("execution context timed out");
        }

        try {
            Thread.sleep(safeDelayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("thread interrupted");
        }
        context.throwIfCancelled();
    }

    private JsonNode parseJsonResponse(String responseBody) throws Exception {
        try {
            return JsonMappers.json().readTree(responseBody);
        } catch (Exception exception) {
            // Some providers return SSE event payloads instead of a single JSON object.
            JsonNode parsed = parseSseEvents(responseBody);
            if (parsed != null) {
                return parsed;
            }
            throw exception;
        }
    }

    private JsonNode parseSseEvents(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return null;
        }
        String[] lines = responseBody.split("\\r?\\n");
        JsonNode lastCandidate = null;
        JsonNode lastCompleted = null;
        StringBuilder streamedText = new StringBuilder();

        for (String line : lines) {
            if (!line.startsWith("data:")) {
                continue;
            }

            String data = line.substring("data:".length()).trim();
            if (data.isBlank() || "[DONE]".equals(data)) {
                continue;
            }

            try {
                JsonNode parsed = JsonMappers.json().readTree(data);
                appendStreamText(parsed, streamedText);
                JsonNode candidate = extractResponseFromStreamEvent(parsed);
                lastCandidate = candidate;
                if (isCompletedResponse(candidate)) {
                    lastCompleted = candidate;
                }
            } catch (Exception ignored) {
                // Ignore malformed SSE lines; preserve final parse behavior if none parse.
            }
        }

        if (lastCandidate == null) {
            return null;
        }
        if (lastCompleted != null && !hasOutput(lastCompleted)) {
            return withSynthesizedOutput(lastCompleted, streamedText);
        }
        if (lastCompleted != null) {
            return lastCompleted;
        }

        return withSynthesizedOutput(lastCandidate, streamedText);
    }

    private JsonNode extractResponseFromStreamEvent(JsonNode event) {
        JsonNode response = event.path("response");
        if (response.isObject()) {
            return response;
        }
        return event;
    }

    private boolean isCompletedResponse(JsonNode response) {
        if (response == null || response.isMissingNode() || response.isNull()) {
            return false;
        }
        String status = response.path("status").asText("");
        return "completed".equals(status) || "response.completed".equals(response.path("type").asText(""));
    }

    private boolean hasOutput(JsonNode response) {
        if (response == null || !response.isObject()) {
            return false;
        }
        JsonNode output = response.path("output");
        return output.isArray() && !output.isEmpty();
    }

    private JsonNode withSynthesizedOutput(JsonNode response, StringBuilder streamedText) {
        if (response == null || response.isMissingNode() || response.isNull() || streamedText == null) {
            return response;
        }
        if (!(response.isObject())) {
            return response;
        }
        String text = streamedText.toString();
        if (text.isBlank() || hasOutput(response)) {
            return response;
        }

        ObjectNode synthesized = response.deepCopy();
        ArrayNode output = JsonMappers.json().createArrayNode();
        ObjectNode message = JsonMappers.json().createObjectNode();
        ArrayNode content = JsonMappers.json().createArrayNode();

        ObjectNode contentText = JsonMappers.json().createObjectNode();
        contentText.put("type", "output_text");
        contentText.put("text", text);

        content.add(contentText);
        message.put("type", "message");
        message.set("content", content);
        output.add(message);
        synthesized.set("output", output);
        synthesized.put("status", "completed");
        return synthesized;
    }

    private void appendStreamText(JsonNode event, StringBuilder streamedText) {
        if (event == null || streamedText == null) {
            return;
        }

        // Some providers emit either delta chunks or full output_text payloads across SSE events.
        String type = event.path("type").asText("");
        if (type.startsWith("response.output_text.")) {
            String delta = event.path("delta").asText("");
            if (!delta.isBlank()) {
                streamedText.append(delta);
            }
            return;
        }

        if ("response.output_text".equals(type) || "output_text".equals(type)) {
            String text = event.path("text").asText("");
            if (!text.isBlank()) {
                streamedText.append(text);
            }
        }
    }

    private Response waitForResponse(Call call, Future<Response> future, ExecutionContext context) throws Exception {
        while (true) {
            // Poll in small slices so cancellation and context deadlines can be observed promptly.
            context.throwIfCancelled();
            long remainingMs = context.remainingMillis();
            long waitMs = remainingMs == Long.MAX_VALUE ? 200L : Math.max(1L, Math.min(200L, remainingMs));

            try {
                return future.get(waitMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
                if (context.isCancelled()) {
                    call.cancel();
                    future.cancel(true);
                    throw new CancellationException(context.cancellationReason());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                call.cancel();
                future.cancel(true);
                throw new CancellationException("thread interrupted");
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof Exception exception) {
                    throw exception;
                }
                throw new RuntimeException(cause);
            }
        }
    }

    private static OkHttpClient createClient(String proxy) {
        OkHttpClient.Builder builder = OkHttpClients.pooledBuilder();
        HttpClientSupport.applyResponseLimits(
            builder,
            HttpResponseReader.DEFAULT_MAX_BYTES,
            Duration.ofSeconds(30),
            Duration.ofSeconds(60),
            Duration.ofSeconds(120)
        );
        ProviderProxy.ProxyConfig proxyConfig = ProviderProxy.parse(proxy);
        if (proxyConfig != null) {
            builder.proxy(proxyConfig.toJavaNetProxy());
            log.debug("Configured provider HTTP proxy: {}:{}", proxyConfig.host(), proxyConfig.port());
        }
        return builder.build();
    }

    public static void shutdownExecutor() {
        shutdownAllExecutors();
    }

    static Thread shutdownHookForTesting() {
        return HTTP_EXECUTOR_SHUTDOWN_HOOK;
    }

    static Set<HttpJsonClient> activeInstancesForTesting() {
        return Set.copyOf(ACTIVE_INSTANCES);
    }

    private static void shutdownAllExecutors() {
        for (HttpJsonClient client : Set.copyOf(ACTIVE_INSTANCES)) {
            client.shutdownInternal();
        }
        ACTIVE_INSTANCES.clear();
    }

    private void shutdownInternal() {
        if (!shutdown.compareAndSet(false, true)) {
            return;
        }
        ACTIVE_INSTANCES.remove(this);
        httpExecutor.shutdown();
        try {
            if (!httpExecutor.awaitTermination(EXECUTOR_SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                httpExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            httpExecutor.shutdownNow();
        }
    }

    private static ExecutorService createHttpExecutor() {
        AtomicInteger threadCounter = new AtomicInteger(1);
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "jclaw-http-json-client-" + threadCounter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
        return Executors.newCachedThreadPool(threadFactory);
    }
}
