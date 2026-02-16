package com.jclaw.providers.backends.copilot;

import com.jclaw.runtime.ExecutionContext;

public class GrpcCopilotSessionClient implements CopilotSessionClient {
    private final String apiBase;

    public GrpcCopilotSessionClient(String apiBase) {
        this.apiBase = apiBase;
    }

    @Override
    public String send(ExecutionContext context, String model, String prompt) {
        throw new UnsupportedOperationException(
            "GitHub Copilot gRPC transport is not configured in this build. "
                + "Set up an external Copilot CLI endpoint at " + apiBase + " and provide an implementation."
        );
    }
}
