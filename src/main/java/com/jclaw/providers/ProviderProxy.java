package com.jclaw.providers;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import static com.jclaw.util.TextUtils.hasText;

public final class ProviderProxy {
    private static final Logger log = LoggerFactory.getLogger(ProviderProxy.class);

    private ProviderProxy() {}

    public static ProxyConfig parse(String proxyValue) {
        if (!hasText(proxyValue)) {
            return null;
        }

        String trimmed = proxyValue.strip();
        String candidate = trimmed.contains("://") ? trimmed : "http://" + trimmed;

        URI uri;
        try {
            uri = new URI(candidate);
        } catch (URISyntaxException e) {
            log.warn("Ignoring invalid provider proxy '{}': {}", proxyValue, e.getMessage());
            return null;
        }

        String scheme = uri.getScheme() == null ? "http" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (!hasText(host)) {
            log.warn("Ignoring provider proxy without host: '{}'", proxyValue);
            return null;
        }

        Proxy.Type type;
        int defaultPort;
        switch (scheme) {
            case "http" -> {
                type = Proxy.Type.HTTP;
                defaultPort = 80;
            }
            case "https" -> {
                type = Proxy.Type.HTTP;
                defaultPort = 443;
            }
            case "socks", "socks5" -> {
                type = Proxy.Type.SOCKS;
                defaultPort = 1080;
            }
            default -> {
                log.warn("Ignoring unsupported provider proxy scheme '{}': '{}'", scheme, proxyValue);
                return null;
            }
        }

        int port = uri.getPort() > 0 ? uri.getPort() : defaultPort;
        return new ProxyConfig(type, host, port);
    }

    public record ProxyConfig(Proxy.Type type, String host, int port) {
        public Proxy toJavaNetProxy() {
            return new Proxy(type, new InetSocketAddress(host, port));
        }

        public ProxySelector toProxySelector() {
            return new FixedProxySelector(toJavaNetProxy());
        }
    }

    private static final class FixedProxySelector extends ProxySelector {
        private final List<Proxy> proxies;

        private FixedProxySelector(Proxy proxy) {
            this.proxies = List.of(proxy);
        }

        @Override
        public List<Proxy> select(URI uri) {
            return proxies;
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            // No-op: caller handles downstream connection errors.
        }
    }
}
