package com.jclaw.util;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;

/**
 * Thin synchronous HTTP executor on top of OkHttp with optional per-request timeouts.
 */
public class OkHttpRequestExecutor {
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private final OkHttpClient baseClient;

    public OkHttpRequestExecutor(OkHttpClient client) {
        this.baseClient = client == null ? OkHttpClients.shared() : client;
    }

    public Response get(String url, Map<String, String> headers) throws IOException {
        return execute(buildGet(url, headers), null);
    }

    public Response postJson(String url, Map<String, String> headers, String body) throws IOException {
        RequestBody requestBody = body == null
            ? RequestBody.create(new byte[0], JSON)
            : RequestBody.create(body, JSON);
        Request.Builder builder = new Request.Builder()
            .url(url)
            .post(requestBody);
        if (headers != null) {
            headers.forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null) {
                    builder.addHeader(k, v);
                }
            });
        }
        return execute(builder.build(), null);
    }

    public Response execute(Request request, Duration callTimeout) throws IOException {
        if (request == null) {
            throw new IllegalArgumentException("request is required");
        }
        OkHttpClient client = callTimeout == null
            ? baseClient
            : baseClient.newBuilder().callTimeout(callTimeout).build();
        return client.newCall(request).execute();
    }

    private Request buildGet(String url, Map<String, String> headers) {
        Request.Builder builder = new Request.Builder().url(url).get();
        if (headers != null) {
            headers.forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null) {
                    builder.addHeader(k, v);
                }
            });
        }
        return builder.build();
    }
}
