package com.jclaw.util;

import okhttp3.OkHttpClient;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Central factory for OkHttpClient instances with shared limits/timeouts.
 */
public final class OkHttpClients {
    private static final long MAX_RESPONSE_BYTES = HttpClientSupport.DEFAULT_MAX_RESPONSE_BYTES;
    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration DEFAULT_CALL_TIMEOUT = Duration.ofSeconds(120);

    private static final OkHttpClient SHARED = HttpClientSupport.applyResponseLimits(
        new OkHttpClient.Builder()
            .connectTimeout(DEFAULT_CONNECT_TIMEOUT)
            .readTimeout(DEFAULT_READ_TIMEOUT)
            .callTimeout(DEFAULT_CALL_TIMEOUT),
        MAX_RESPONSE_BYTES,
        null,
        null,
        null
    ).build();

    private OkHttpClients() {
    }

    /**
     * Shared client with sane defaults and response-size limiting.
     */
    public static OkHttpClient shared() {
        return SHARED;
    }

    /**
    * Builder that shares the pooled resources (dispatcher, connection pool) of the shared client
    * but starts with a clean interceptor list so call sites can reapply limits/timeouts as needed.
    */
    public static OkHttpClient.Builder pooledBuilder() {
        return new OkHttpClient.Builder()
            .dispatcher(SHARED.dispatcher())
            .connectionPool(SHARED.connectionPool());
    }

    /**
     * Build a new client with custom timeouts while retaining response-size limits.
     */
    public static OkHttpClient withTimeouts(Duration connect, Duration read, Duration call) {
        OkHttpClient.Builder builder = pooledBuilder();
        if (connect != null) {
            builder.connectTimeout(connect);
        }
        if (read != null) {
            builder.readTimeout(read);
        }
        if (call != null) {
            builder.callTimeout(call);
        }
        // Keep defaults if omitted
        if (connect == null) {
            builder.connectTimeout(DEFAULT_CONNECT_TIMEOUT);
        }
        if (read == null) {
            builder.readTimeout(DEFAULT_READ_TIMEOUT);
        }
        if (call == null) {
            builder.callTimeout(DEFAULT_CALL_TIMEOUT);
        }
        return HttpClientSupport.applyResponseLimits(
            builder,
            MAX_RESPONSE_BYTES,
            null,
            null,
            null
        ).build();
    }

    /**
     * Return a client with a specific call timeout override for a single call site.
     */
    public static OkHttpClient withCallTimeout(Duration callTimeout) {
        OkHttpClient.Builder builder = pooledBuilder()
            .callTimeout(callTimeout == null ? DEFAULT_CALL_TIMEOUT : callTimeout)
            .readTimeout(DEFAULT_READ_TIMEOUT)
            .connectTimeout(DEFAULT_CONNECT_TIMEOUT);
        return HttpClientSupport.applyResponseLimits(
            builder,
            MAX_RESPONSE_BYTES,
            null,
            null,
            null
        ).build();
    }
}
