package com.jclaw.util;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;
import okio.Buffer;
import okio.ForwardingSource;
import okio.Source;
import okio.Okio;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.nio.ByteBuffer;

public final class HttpClientSupport {
    public static final long DEFAULT_MAX_RESPONSE_BYTES = HttpResponseReader.DEFAULT_MAX_BYTES;

    private HttpClientSupport() {
    }

    public static OkHttpClient.Builder applyResponseLimits(
        OkHttpClient.Builder builder,
        long maxResponseBytes,
        Duration connectTimeout,
        Duration readTimeout,
        Duration callTimeout
    ) {
        OkHttpClient.Builder safeBuilder = builder == null ? new OkHttpClient.Builder() : builder;

        if (connectTimeout != null) {
            safeBuilder.connectTimeout(connectTimeout);
        }
        if (readTimeout != null) {
            safeBuilder.readTimeout(readTimeout);
        }
        if (callTimeout != null) {
            safeBuilder.callTimeout(callTimeout);
        }

        if (maxResponseBytes > 0) {
            safeBuilder.addNetworkInterceptor(new ResponseSizeLimitInterceptor(maxResponseBytes));
        }
        return safeBuilder;
    }

    public static HttpResponse.BodyHandler<InputStream> inputStreamBodyHandler(long maxResponseBytes) {
        long maxBytes = maxResponseBytes > 0 ? maxResponseBytes : DEFAULT_MAX_RESPONSE_BYTES;
        return responseInfo -> {
            OptionalLong contentLength = responseInfo.headers().firstValueAsLong("Content-Length");
            if (contentLength.isPresent() && contentLength.getAsLong() > maxBytes) {
                throw new IllegalStateException(
                    "HTTP response body too large: "
                        + contentLength.getAsLong()
                        + " bytes (limit " + maxBytes + ")"
                );
            }

            HttpResponse.BodySubscriber<InputStream> delegate =
                HttpResponse.BodyHandlers.ofInputStream().apply(responseInfo);
            return new BoundedBodySubscriber(delegate, maxBytes);
        };
    }

    private static final class ResponseSizeLimitInterceptor implements Interceptor {
        private final long maxResponseBytes;

        private ResponseSizeLimitInterceptor(long maxResponseBytes) {
            this.maxResponseBytes = maxResponseBytes;
        }

        @Override
        public Response intercept(Chain chain) throws IOException {
            Response response = chain.proceed(chain.request());
            if (response == null) {
                return null;
            }

            ResponseBody body = response.body();
            if (body == null) {
                return response;
            }

            long contentLength = body.contentLength();
            if (contentLength > maxResponseBytes) {
                body.close();
                throw new IOException(
                    "HTTP response body too large: "
                        + contentLength + " bytes (limit " + maxResponseBytes + ")"
                );
            }

            return response.newBuilder()
                .body(new ResponseSizeLimitedBody(body, maxResponseBytes))
                .build();
        }
    }

    private static final class ResponseSizeLimitedBody extends ResponseBody {
        private final ResponseBody delegate;
        private final long maxBytes;
        private final BufferedSource source;

        private ResponseSizeLimitedBody(ResponseBody delegate, long maxBytes) {
            this.delegate = delegate;
            this.maxBytes = maxBytes;
            this.source = Okio.buffer(new SourceBounded(delegate.source(), maxBytes));
        }

        @Override
        public MediaType contentType() {
            return delegate.contentType();
        }

        @Override
        public long contentLength() {
            long length = delegate.contentLength();
            if (length < 0) {
                return -1L;
            }
            return Math.min(length, maxBytes);
        }

        @Override
        public BufferedSource source() {
            return source;
        }

        private static final class SourceBounded extends ForwardingSource {
            private final long maxBytes;
            private long remaining;

            private SourceBounded(Source source, long maxBytes) {
                super(source);
                this.maxBytes = maxBytes;
                this.remaining = maxBytes;
            }

            @Override
            public long read(Buffer sink, long byteCount) throws IOException {
                if (remaining <= 0) {
                    long extra = super.read(sink, 1L);
                    if (extra == -1) {
                        return -1;
                    }
                    throw new IOException("HTTP response body exceeded limit of " + maxBytes + " bytes");
                }
                if (byteCount <= 0) {
                    return 0;
                }

                long allowed = Math.min(byteCount, remaining);
                long read = super.read(sink, allowed);
                if (read == -1) {
                    return -1;
                }

                remaining -= read;
                if (remaining < 0) {
                    throw new IOException("HTTP response body exceeded limit of " + maxBytes + " bytes");
                }
                return read;
            }
        }
    }

    private static final class BoundedBodySubscriber implements HttpResponse.BodySubscriber<InputStream> {
        private final HttpResponse.BodySubscriber<InputStream> delegate;
        private final long maxResponseBytes;
        private volatile boolean exceeded;
        private long received;

        private BoundedBodySubscriber(
            HttpResponse.BodySubscriber<InputStream> delegate,
            long maxResponseBytes
        ) {
            this.delegate = delegate;
            this.maxResponseBytes = maxResponseBytes;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            delegate.onSubscribe(subscription);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            if (exceeded) {
                return;
            }
            long incoming = items.stream().mapToLong(ByteBuffer::remaining).sum();
            if (incoming == 0) {
                delegate.onNext(items);
                return;
            }

            if (received + incoming > maxResponseBytes) {
                exceeded = true;
                delegate.onError(new IOException("HTTP response body exceeded limit of " + maxResponseBytes + " bytes"));
                return;
            }

            received += incoming;
            delegate.onNext(items);
        }

        @Override
        public void onError(Throwable throwable) {
            delegate.onError(throwable);
        }

        @Override
        public void onComplete() {
            delegate.onComplete();
        }

        @Override
        public CompletionStage<InputStream> getBody() {
            return delegate.getBody();
        }
    }
}
