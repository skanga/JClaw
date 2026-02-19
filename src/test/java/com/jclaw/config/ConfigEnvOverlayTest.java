package com.jclaw.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.util.JsonMappers;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConfigEnvOverlayTest {
    private static final ObjectMapper MAPPER = JsonMappers.json();

    private static Class<?> envValueType() throws Exception {
        return Class.forName("com.jclaw.config.ConfigEnvOverlay$EnvValue");
    }

    private static Object envValue(String name, String value) throws Exception {
        var ctor = envValueType().getDeclaredConstructor(String.class, String.class);
        ctor.setAccessible(true);
        return ctor.newInstance(name, value);
    }

    private static Method parseBoolean() throws Exception {
        var method = ConfigEnvOverlay.class.getDeclaredMethod("parseBoolean", envValueType());
        method.setAccessible(true);
        return method;
    }

    private static Method parseInteger() throws Exception {
        var method = ConfigEnvOverlay.class.getDeclaredMethod("parseInteger", envValueType());
        method.setAccessible(true);
        return method;
    }

    private static Method parseDouble() throws Exception {
        var method = ConfigEnvOverlay.class.getDeclaredMethod("parseDouble", envValueType());
        method.setAccessible(true);
        return method;
    }

    private static Method parseStringList() throws Exception {
        var method = ConfigEnvOverlay.class.getDeclaredMethod(
            "parseStringList",
            ObjectMapper.class,
            envValueType()
        );
        method.setAccessible(true);
        return method;
    }

    private static String envValueName(Object envValue) throws Exception {
        var method = envValueType().getMethod("name");
        return (String) method.invoke(envValue);
    }

    private static String envValueValue(Object envValue) throws Exception {
        var method = envValueType().getMethod("value");
        return (String) method.invoke(envValue);
    }

    private static void assertThrowsIo(ExceptionTask task) throws Exception {
        InvocationTargetException thrown = assertThrows(
            InvocationTargetException.class,
            task::run
        );
        assertNotNull(thrown.getCause());
        assertEquals("java.io.IOException", thrown.getCause().getClass().getName());
    }

    @FunctionalInterface
    private interface ExceptionTask {
        void run() throws Exception;
    }

    @Test
    void testApplyNoOpWhenInputsAreMissing() {
        assertDoesNotThrow(
            () -> ConfigEnvOverlay.apply(null, MAPPER, Map.of("JCLAW_HEARTBEAT_ENABLED", "true"))
        );
        assertDoesNotThrow(
            () -> ConfigEnvOverlay.apply(MAPPER.createObjectNode(), null, Map.of("JCLAW_HEARTBEAT_ENABLED", "true"))
        );
        assertDoesNotThrow(() -> ConfigEnvOverlay.apply(MAPPER.createObjectNode(), MAPPER, null));
        assertDoesNotThrow(() -> ConfigEnvOverlay.apply(MAPPER.createObjectNode(), MAPPER, Map.of()));
    }

    @Test
    void testApplyAppliesTelegramMediumProxyAlias() throws Exception {
        ObjectNode root = MAPPER.createObjectNode();
        Map<String, String> environment = Map.of("JCLAW_CHANNELS_TELEGRAM_MEDIUM_PROXY", "http://127.0.0.1:8080");

        ConfigEnvOverlay.apply(root, MAPPER, environment);

        assertEquals("http://127.0.0.1:8080", root.path("channels").path("telegram").path("proxy").asText());
    }

    @Test
    void testApplyPrefersStandardTelegramProxyOverMediumAlias() throws Exception {
        ObjectNode root = MAPPER.createObjectNode();
        Map<String, String> environment = Map.of(
            "JCLAW_CHANNELS_TELEGRAM_MEDIUM_PROXY",
            "http://127.0.0.1:8080",
            "JCLAW_CHANNELS_TELEGRAM_PROXY",
            "http://127.0.0.1:9090"
        );

        ConfigEnvOverlay.apply(root, MAPPER, environment);

        assertEquals("http://127.0.0.1:9090", root.path("channels").path("telegram").path("proxy").asText());
    }

    @Test
    void testApplyAppliesTemperatureAndStringListValues() throws Exception {
        ObjectNode root = MAPPER.createObjectNode();
        Map<String, String> environment = Map.of(
            "JCLAW_AGENTS_DEFAULTS_TEMPERATURE", "0.75",
            "JCLAW_CHANNELS_TELEGRAM_ALLOW_FROM", "111,222,,333",
            "JCLAW_CHANNELS_DISCORD_ALLOW_FROM", "[\"alice\", 42, true, null, {\"team\":\"dev\"}]"
        );

        ConfigEnvOverlay.apply(root, MAPPER, environment);

        assertEquals(0.75, root.path("agents").path("defaults").path("temperature").asDouble());
        assertEquals("111", root.path("channels").path("telegram").path("allow_from").get(0).asText());
        assertEquals("222", root.path("channels").path("telegram").path("allow_from").get(1).asText());
        assertEquals("333", root.path("channels").path("telegram").path("allow_from").get(2).asText());

        var discord = root.path("channels").path("discord").path("allow_from");
        assertEquals("alice", discord.get(0).asText());
        assertEquals("42", discord.get(1).asText());
        assertEquals("true", discord.get(2).asText());
        assertEquals("null", discord.get(3).asText());
        assertEquals("{\"team\":\"dev\"}", discord.get(4).asText());
    }

    @Test
    void testParseBooleanHandlesAllExpectedPaths() throws Exception {
        Method parseBoolean = parseBoolean();

        assertEquals(true, parseBoolean.invoke(null, envValue("JCLAW_HEARTBEAT_ENABLED", "TrUe")));
        assertEquals(false, parseBoolean.invoke(null, envValue("JCLAW_DEVICES_ENABLED", "0")));

        assertThrowsIo(() -> parseBoolean.invoke(null, envValue("JCLAW_DEVICES_ENABLED", "maybe")));
        assertThrowsIo(() -> parseBoolean.invoke(null, envValue("JCLAW_DEVICES_ENABLED", null)));
    }

    @Test
    void testParseIntegerAndDoubleHandleWhitespaceAndErrors() throws Exception {
        Method parseInteger = parseInteger();
        Method parseDouble = parseDouble();

        assertEquals(4040, parseInteger.invoke(null, envValue("JCLAW_GATEWAY_PORT", " 4040 ")));
        assertThrowsIo(() -> parseInteger.invoke(null, envValue("JCLAW_GATEWAY_PORT", null)));

        assertEquals(3.125, parseDouble.invoke(null, envValue("JCLAW_AGENTS_DEFAULTS_TEMPERATURE", " 3.125 ")));
        assertThrowsIo(() -> parseDouble.invoke(null, envValue("JCLAW_AGENTS_DEFAULTS_TEMPERATURE", "NaNish")));
    }

    @Test
    void testParseStringListSupportsBlankAndJsonArrayFormats() throws Exception {
        Method parseStringList = parseStringList();

        ArrayNode nullValue = (ArrayNode) parseStringList.invoke(null, MAPPER, envValue("CHANNELS_TELEGRAM_ALLOW_FROM", null));
        assertEquals(0, nullValue.size());

        ArrayNode blankValue = (ArrayNode) parseStringList.invoke(null, MAPPER, envValue("CHANNELS_TELEGRAM_ALLOW_FROM", "  "));
        assertEquals(0, blankValue.size());

        ArrayNode fromJson = (ArrayNode) parseStringList.invoke(
            null,
            MAPPER,
            envValue("CHANNELS_DISCORD_ALLOW_FROM", "[\"alice\", 42, true, null, {\"team\":\"ops\"}]")
        );
        assertEquals("alice", fromJson.get(0).asText());
        assertEquals("42", fromJson.get(1).asText());
        assertEquals("true", fromJson.get(2).asText());
        assertEquals("null", fromJson.get(3).asText());
        assertEquals("{\"team\":\"ops\"}", fromJson.get(4).asText());

        ArrayNode fromComma = (ArrayNode) parseStringList.invoke(
            null,
            MAPPER,
            envValue("CHANNELS_SLACK_ALLOW_FROM", "a,  ,b,,c")
        );
        assertEquals(3, fromComma.size());
        assertEquals("a", fromComma.get(0).asText());
        assertEquals("b", fromComma.get(1).asText());
        assertEquals("c", fromComma.get(2).asText());
    }

    @Test
    void testLookupIgnoreCaseHandlesDirectAndLoopPaths() throws Exception {
        var lookup = ConfigEnvOverlay.class.getDeclaredMethod("lookupIgnoreCase", Map.class, String.class);
        lookup.setAccessible(true);

        Map<String, String> direct = new HashMap<>();
        direct.put("JCLAW_HEARTBEAT_ENABLED", "true");
        Object directHit = lookup.invoke(null, direct, "JCLAW_HEARTBEAT_ENABLED");
        assertEquals("JCLAW_HEARTBEAT_ENABLED", envValueName(directHit));
        assertEquals("true", envValueValue(directHit));

        Map<String, String> containsNull = new HashMap<>();
        containsNull.put("jclaw_heartbeat_enabled", null);
        Object caseInsensitiveHit = lookup.invoke(null, containsNull, "JCLAW_HEARTBEAT_ENABLED");
        assertEquals("jclaw_heartbeat_enabled", envValueName(caseInsensitiveHit));
        assertEquals(null, envValueValue(caseInsensitiveHit));

        Map<String, String> nullKeyFirst = new HashMap<>();
        nullKeyFirst.put(null, "ignore");
        nullKeyFirst.put("JCLAW_HEARTBEAT_ENABLED", "true");
        Object directWithNullKey = lookup.invoke(null, nullKeyFirst, "JCLAW_HEARTBEAT_ENABLED");
        assertEquals("JCLAW_HEARTBEAT_ENABLED", envValueName(directWithNullKey));

        assertEquals(null, lookup.invoke(null, Map.of("OTHER", "x"), "UNKNOWN"));
    }
}


