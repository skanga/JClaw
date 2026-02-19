package com.jclaw.providers.backends.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.jclaw.util.HttpResponseReader;
import com.jclaw.util.HttpClientSupport;
import com.jclaw.providers.ProviderProxy;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.util.JsonMappers;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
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

public class HttpJsonClient {
    private static final Logger log = LoggerFactory.getLogger(HttpJsonClient.class);
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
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
        RequestBody body = RequestBody.create(bodyJson, JSON);
        Request.Builder requestBuilder = new Request.Builder()
            .url(url)
            .post(body)
            .header("Content-Type", "application/json");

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

        Response response = waitForResponse(call, future, effectiveContext);
        if (response == null) {
            throw new RuntimeException("empty response");
        }
        try (response) {
            String responseBody = HttpResponseReader.readBodyAsString(response.body());
            if (!response.isSuccessful()) {
                throw new RuntimeException(
                    "HTTP " + response.code() + " calling " + url + ": " + responseBody
                );
            }
            return JsonMappers.json().readTree(responseBody);
        }
    }

    private Response waitForResponse(Call call, Future<Response> future, ExecutionContext context) throws Exception {
        while (true) {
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
        OkHttpClient.Builder builder = new OkHttpClient.Builder();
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
