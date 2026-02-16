package com.jclaw.providers.backends;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.providers.backends.copilot.CopilotSessionClient;
import com.jclaw.providers.unified.UnifiedProviderRequest;
import com.jclaw.providers.unified.UnifiedProviderResponse;
import com.jclaw.runtime.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitHubCopilotBackendTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void defaultsToGrpcAndSerializesPromptMessages() throws Exception {
        CapturingClient client = new CapturingClient("copilot says hi");
        GitHubCopilotBackend backend = new GitHubCopilotBackend(
            "localhost:4321",
            null,
            "gpt-4.1",
            client
        );

        UnifiedProviderResponse response = backend.generate(sampleRequest(), ExecutionContext.none());

        assertEquals("copilot says hi", response.content());
        assertEquals("end_turn", response.stopReason());
        assertTrue(response.toolCalls().isEmpty());
        assertEquals("gpt-4.1", client.model);

        JsonNode prompt = MAPPER.readTree(client.prompt);
        assertTrue(prompt.isArray());
        assertEquals(2, prompt.size());
        assertEquals("user", prompt.get(0).path("role").asText());
        assertEquals("Hello", prompt.get(0).path("content").asText());
        assertEquals("assistant", prompt.get(1).path("role").asText());
        assertEquals("Hi there", prompt.get(1).path("content").asText());
    }

    @Test
    void unsupportedConnectModeProducesDeterministicConfigError() {
        CapturingClient client = new CapturingClient("unused");
        GitHubCopilotBackend backend = new GitHubCopilotBackend(
            "localhost:4321",
            "stdio",
            "gpt-4.1",
            client
        );

        IllegalArgumentException error = assertThrows(
            IllegalArgumentException.class,
            () -> backend.generate(sampleRequest(), ExecutionContext.none())
        );
        assertTrue(error.getMessage().contains("connect_mode"));
        assertTrue(error.getMessage().contains("grpc"));
    }

    private static UnifiedProviderRequest sampleRequest() {
        return new UnifiedProviderRequest(
            List.of(
                new UnifiedProviderRequest.RequestMessage("user", "Hello", List.of(), null),
                new UnifiedProviderRequest.RequestMessage("assistant", "Hi there", List.of(), null)
            ),
            List.of(),
            "gpt-4.1",
            Map.of()
        );
    }

    private static final class CapturingClient implements CopilotSessionClient {
        private final String response;
        private String prompt;
        private String model;

        private CapturingClient(String response) {
            this.response = response;
        }

        @Override
        public String send(ExecutionContext context, String model, String prompt) {
            this.prompt = prompt;
            this.model = model;
            return response;
        }
    }
}
