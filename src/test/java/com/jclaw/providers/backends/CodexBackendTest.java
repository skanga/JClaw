package com.jclaw.providers.backends;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.util.JsonMappers;
import com.jclaw.providers.backends.http.HttpJsonClient;
import com.jclaw.providers.common.ProviderRequest;
import com.jclaw.providers.common.ProviderResponse;
import com.jclaw.runtime.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodexBackendTest {
    private static final ObjectMapper MAPPER = JsonMappers.json();

    @Test
    void sendsRequestsToResponsesEndpointWithExpectedHeadersAndPayload() throws Exception {
        CapturingHttpJsonClient client = new CapturingHttpJsonClient(
            """
            {
              "status": "completed",
              "output": [
                {
                  "type": "message",
                  "content": [
                    {"type": "output_text", "text": "Hi from Codex"}
                  ]
                }
              ]
            }
            """
        );

        CodexBackendGenerator backend = new CodexBackendGenerator(
            "https://chatgpt.com/backend-api/codex",
            "test-token",
            "acc-123",
            client
        );

        backend.generate(sampleRequest(), ExecutionContext.none());

        assertEquals("https://chatgpt.com/backend-api/codex/responses", client.url);
        assertEquals("Bearer test-token", client.headers.get("Authorization"));
        assertEquals("acc-123", client.headers.get("Chatgpt-Account-Id"));
        assertNotNull(client.payload);
        assertEquals("gpt-4o", client.payload.get("model"));
        assertEquals(false, client.payload.get("store"));

        List<?> input = castList(client.payload.get("input"));
        assertFalse(input.isEmpty());

        List<?> tools = castList(client.payload.get("tools"));
        assertEquals(1, tools.size());
        Map<?, ?> tool = castMap(tools.getFirst());
        assertEquals("function", tool.get("type"));
    }

    @Test
    void parsesOutputTextAndFunctionCalls() throws Exception {
        CapturingHttpJsonClient client = new CapturingHttpJsonClient(
            """
            {
              "status": "completed",
              "output": [
                {
                  "type": "message",
                  "content": [
                    {"type": "output_text", "text": "Checking weather."}
                  ]
                },
                {
                  "type": "function_call",
                  "call_id": "call_1",
                  "name": "get_weather",
                  "arguments": "{\\"city\\":\\"SF\\"}"
                }
              ]
            }
            """
        );

        CodexBackendGenerator backend = new CodexBackendGenerator("https://chatgpt.com/backend-api/codex", "test-token", null, client);
        ProviderResponse response = backend.generate(sampleRequest(), ExecutionContext.none());

        assertEquals("Checking weather.", response.content());
        assertEquals("tool_calls", response.stopReason());
        assertEquals(1, response.toolCalls().size());
        assertEquals("call_1", response.toolCalls().getFirst().id());
        assertEquals("get_weather", response.toolCalls().getFirst().name());
        assertEquals("SF", response.toolCalls().getFirst().arguments().get("city"));
    }

    @Test
    void mapsIncompleteStatusToMaxTokens() throws Exception {
        CapturingHttpJsonClient client = new CapturingHttpJsonClient(
            """
            {
              "status": "incomplete",
              "output": [
                {
                  "type": "message",
                  "content": [
                    {"type": "output_text", "text": "Partial response"}
                  ]
                }
              ]
            }
            """
        );

        CodexBackendGenerator backend = new CodexBackendGenerator("https://chatgpt.com/backend-api/codex", "test-token", null, client);
        ProviderResponse response = backend.generate(sampleRequest(), ExecutionContext.none());
        assertEquals("max_tokens", response.stopReason());
    }

    @Test
    void prefersDynamicTokenSourceWhenProvided() throws Exception {
        CapturingHttpJsonClient client = new CapturingHttpJsonClient(
            """
            {
              "status": "completed",
              "output": [
                {
                  "type": "message",
                  "content": [
                    {"type": "output_text", "text": "ok"}
                  ]
                }
              ]
            }
            """
        );
        AtomicInteger calls = new AtomicInteger();
        CodexBackendGenerator backend = new CodexBackendGenerator(
            "https://chatgpt.com/backend-api/codex",
            "static-token",
            "static-account",
            () -> new CodexBackendGenerator.AuthToken(
                "dynamic-token-" + calls.incrementAndGet(),
                "dynamic-account"
            ),
            client
        );

        backend.generate(sampleRequest(), ExecutionContext.none());
        assertEquals("Bearer dynamic-token-1", client.headersHistory.get(0).get("Authorization"));
        assertEquals("dynamic-account", client.headersHistory.get(0).get("Chatgpt-Account-Id"));

        backend.generate(sampleRequest(), ExecutionContext.none());
        assertEquals("Bearer dynamic-token-2", client.headersHistory.get(1).get("Authorization"));
        assertEquals(2, calls.get());
    }

    private static ProviderRequest sampleRequest() {
        return new ProviderRequest(
            List.of(
                new ProviderRequest.RequestMessage("system", "You are helpful", List.of(), null),
                new ProviderRequest.RequestMessage("user", "Hello", List.of(), null)
            ),
            List.of(
                new ProviderRequest.RequestTool(
                    "get_weather",
                    "Get weather",
                    Map.of(
                        "type", "object",
                        "properties", Map.of("city", Map.of("type", "string"))
                    )
                )
            ),
            "gpt-4o",
            Map.of("max_tokens", 2048, "temperature", 0.2)
        );
    }

    @SuppressWarnings("unchecked")
    private static List<?> castList(Object value) {
        return (List<?>) value;
    }

    @SuppressWarnings("unchecked")
    private static Map<?, ?> castMap(Object value) {
        return (Map<?, ?>) value;
    }

    private static final class CapturingHttpJsonClient extends HttpJsonClient {
        private final JsonNode response;
        private String url;
        private Map<String, String> headers;
        private Map<String, Object> payload;
        private final ArrayList<Map<String, String>> headersHistory = new ArrayList<>();

        private CapturingHttpJsonClient(String responseJson) throws Exception {
            this.response = MAPPER.readTree(responseJson);
        }

        @Override
        public JsonNode postJson(
            String url,
            Map<String, String> headers,
            Map<String, Object> payload,
            ExecutionContext context
        ) {
            this.url = url;
            this.headers = headers;
            this.payload = payload;
            this.headersHistory.add(new LinkedHashMap<>(headers));
            return response;
        }
    }
}
