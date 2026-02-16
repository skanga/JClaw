package com.jclaw.providers.backends.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.runtime.ExecutionContext;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class HttpJsonClient {
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ExecutorService HTTP_EXECUTOR = Executors.newCachedThreadPool();

    private final OkHttpClient client;

    public HttpJsonClient() {
        this(new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(120)).build());
    }

    HttpJsonClient(OkHttpClient client) {
        this.client = client;
    }

    public JsonNode postJson(
        String url,
        Map<String, String> headers,
        Map<String, Object> payload,
        ExecutionContext context
    ) throws Exception {
        ExecutionContext effectiveContext = context == null ? ExecutionContext.none() : context;
        effectiveContext.throwIfCancelled();

        String bodyJson = MAPPER.writeValueAsString(payload == null ? Map.of() : payload);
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
        Future<Response> future = HTTP_EXECUTOR.submit(call::execute);

        Response response = waitForResponse(call, future, effectiveContext);
        if (response == null) {
            throw new RuntimeException("empty response");
        }
        try (response) {
            String responseBody = response.body() != null ? response.body().string() : "";
            if (!response.isSuccessful()) {
                throw new RuntimeException(
                    "HTTP " + response.code() + " calling " + url + ": " + responseBody
                );
            }
            return MAPPER.readTree(responseBody);
        }
    }

    private static Response waitForResponse(Call call, Future<Response> future, ExecutionContext context) throws Exception {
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
}
