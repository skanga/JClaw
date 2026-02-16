package com.jclaw.providers.backends;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.providers.backends.copilot.CopilotSessionClient;
import com.jclaw.providers.backends.copilot.GrpcCopilotSessionClient;
import com.jclaw.providers.unified.UnifiedProviderBackend;
import com.jclaw.providers.unified.UnifiedProviderRequest;
import com.jclaw.providers.unified.UnifiedProviderResponse;
import com.jclaw.runtime.ExecutionContext;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class GitHubCopilotBackend implements UnifiedProviderBackend {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String apiBase;
    private final String connectMode;
    private final String defaultModel;
    private final CopilotSessionClient grpcClient;

    public GitHubCopilotBackend(String apiBase, String connectMode, String defaultModel) {
        this(apiBase, connectMode, defaultModel, new GrpcCopilotSessionClient(apiBase));
    }

    public GitHubCopilotBackend(
        String apiBase,
        String connectMode,
        String defaultModel,
        CopilotSessionClient grpcClient
    ) {
        this.apiBase = apiBase;
        this.connectMode = connectMode;
        this.defaultModel = defaultModel;
        this.grpcClient = grpcClient;
    }

    @Override
    public UnifiedProviderResponse generate(UnifiedProviderRequest request, ExecutionContext context) throws Exception {
        ExecutionContext effectiveContext = context == null ? ExecutionContext.none() : context;
        effectiveContext.throwIfCancelled();

        String mode = connectMode == null || connectMode.isBlank()
            ? "grpc"
            : connectMode.strip().toLowerCase(Locale.ROOT);

        if (!"grpc".equals(mode)) {
            throw new IllegalArgumentException(
                "Unsupported github_copilot connect_mode '" + mode + "'. Supported: grpc"
            );
        }

        String model = request.model() != null && !request.model().isBlank() ? request.model() : defaultModel;
        String prompt = serializePrompt(request.messages());
        String content = grpcClient.send(effectiveContext, model, prompt);

        return new UnifiedProviderResponse(content, List.of(), "end_turn");
    }

    private String serializePrompt(List<UnifiedProviderRequest.RequestMessage> messages) throws Exception {
        List<Map<String, String>> output = new ArrayList<>();
        if (messages != null) {
            for (UnifiedProviderRequest.RequestMessage message : messages) {
                if (message == null) {
                    continue;
                }
                Map<String, String> entry = new LinkedHashMap<>();
                entry.put("role", message.role() == null || message.role().isBlank() ? "user" : message.role());
                entry.put("content", message.content() == null ? "" : message.content());
                output.add(entry);
            }
        }
        return MAPPER.writeValueAsString(output);
    }
}
