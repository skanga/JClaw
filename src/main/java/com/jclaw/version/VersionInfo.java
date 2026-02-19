package com.jclaw.version;

import com.jclaw.util.TextUtils;

import java.io.InputStream;
import java.util.Properties;

public final class VersionInfo {
    private static final String VERSION_RESOURCE = "/jclaw-version.properties";
    private static final String VERSION_PROPERTY_KEY = "version";
    private static final String VERSION = resolveVersion();

    private VersionInfo() {
    }

    public static String version() {
        return VERSION;
    }

    private static String resolveVersion() {
        String impl = VersionInfo.class.getPackage().getImplementationVersion();
        if (TextUtils.hasText(impl)) {
            return impl;
        }

        try {
            Properties props = new Properties();
            InputStream stream = VersionInfo.class.getResourceAsStream(VERSION_RESOURCE);
            if (stream != null) {
                try (var ignored = stream) {
                    props.load(stream);
                }
                String resourceVersion = props.getProperty(VERSION_PROPERTY_KEY);
                if (TextUtils.hasText(resourceVersion) && !resourceVersion.contains("${")) {
                    return resourceVersion;
                }
            }
        } catch (Exception ignored) {
            // intentional fallback
        }

        String propertyVersion = System.getProperty("jclaw.version");
        if (TextUtils.hasText(propertyVersion)) {
            return propertyVersion;
        }

        return "unknown";
    }
}
