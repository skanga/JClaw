package com.jclaw.providers.backends.langchain;

import com.jclaw.util.OkHttpClients;
import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpClientBuilder;
import okhttp3.OkHttpClient;

import java.net.Proxy;
import java.time.Duration;

/**
 * LangChain4j HttpClientBuilder backed by the shared OkHttp pool.
 */
public class OkHttpLangChainClientBuilder implements HttpClientBuilder {
    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration DEFAULT_CALL_TIMEOUT = Duration.ofSeconds(120);

    private Duration connectTimeout;
    private Duration readTimeout;
    private Proxy proxy;

    public OkHttpLangChainClientBuilder() {
    }

    public OkHttpLangChainClientBuilder proxy(Proxy proxy) {
        this.proxy = proxy;
        return this;
    }

    @Override
    public Duration connectTimeout() {
        return connectTimeout;
    }

    @Override
    public HttpClientBuilder connectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
        return this;
    }

    @Override
    public Duration readTimeout() {
        return readTimeout;
    }

    @Override
    public HttpClientBuilder readTimeout(Duration readTimeout) {
        this.readTimeout = readTimeout;
        return this;
    }

    @Override
    public HttpClient build() {
        OkHttpClient.Builder builder = OkHttpClients.pooledBuilder()
            .connectTimeout(connectTimeout != null ? connectTimeout : DEFAULT_CONNECT_TIMEOUT)
            .readTimeout(readTimeout != null ? readTimeout : DEFAULT_READ_TIMEOUT)
            .callTimeout(DEFAULT_CALL_TIMEOUT);

        if (proxy != null) {
            builder.proxy(proxy);
        }

        return new OkHttpLangChainClient(builder.build());
    }
}
