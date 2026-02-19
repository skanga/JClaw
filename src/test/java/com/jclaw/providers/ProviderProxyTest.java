package com.jclaw.providers;

import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;

import static org.junit.jupiter.api.Assertions.*;

class ProviderProxyTest {

    @Test
    void parseReturnsNullForBlankInput() {
        assertNull(ProviderProxy.parse(null));
        assertNull(ProviderProxy.parse(""));
        assertNull(ProviderProxy.parse("   "));
    }

    @Test
    void parseDefaultsToHttpWhenSchemeMissing() {
        ProviderProxy.ProxyConfig config = ProviderProxy.parse("127.0.0.1:8080");

        assertNotNull(config);
        assertEquals(Proxy.Type.HTTP, config.type());
        assertEquals("127.0.0.1", config.host());
        assertEquals(8080, config.port());
    }

    @Test
    void parseSupportsHttpSchemeDefaultsPort() {
        ProviderProxy.ProxyConfig config = ProviderProxy.parse("http://127.0.0.1");

        assertNotNull(config);
        assertEquals(Proxy.Type.HTTP, config.type());
        assertEquals(80, config.port());
    }

    @Test
    void parseSupportsHttpsSchemeDefaultsPort() {
        ProviderProxy.ProxyConfig config = ProviderProxy.parse("https://127.0.0.1");

        assertNotNull(config);
        assertEquals(Proxy.Type.HTTP, config.type());
        assertEquals(443, config.port());
    }

    @Test
    void parseSupportsSocksWithDefaultPortAndOverrides() {
        ProviderProxy.ProxyConfig socksExplicit = ProviderProxy.parse("socks5://proxy.example:111");
        assertNotNull(socksExplicit);
        assertEquals(Proxy.Type.SOCKS, socksExplicit.type());
        assertEquals("proxy.example", socksExplicit.host());
        assertEquals(111, socksExplicit.port());

        ProviderProxy.ProxyConfig socksDefault = ProviderProxy.parse("socks://proxy.example");
        assertNotNull(socksDefault);
        assertEquals(1080, socksDefault.port());
    }

    @Test
    void parseRejectsUnsupportedSchemeOrInvalidUri() {
        assertNull(ProviderProxy.parse("ftp://bad.example"));
        assertNull(ProviderProxy.parse("://not-valid"));
    }

    @Test
    void toJavaNetProxyAndSelectorContainConfiguredHostPort() {
        ProviderProxy.ProxyConfig config = ProviderProxy.parse("http://127.0.0.1:9000");

        assertNotNull(config);
        Proxy proxy = config.toJavaNetProxy();
        InetSocketAddress address = assertInstanceOf(InetSocketAddress.class, proxy.address());
        assertEquals("127.0.0.1", address.getHostString());
        assertEquals(9000, address.getPort());

        var selector = config.toProxySelector();
        assertEquals(1, selector.select(URI.create("https://example.com")).size());
        assertEquals(proxy, selector.select(URI.create("https://example.com")).getFirst());
    }
}
