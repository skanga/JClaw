package com.jclaw.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

public final class JsonMappers {
    private static final ObjectMapper DEFAULT_MAPPER = new ObjectMapper();
    private static final ObjectMapper JAVA_TIME_MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    private JsonMappers() {
    }

    public static ObjectMapper json() {
        return DEFAULT_MAPPER;
    }

    public static ObjectMapper jsonWithJavaTime() {
        return JAVA_TIME_MAPPER;
    }
}
