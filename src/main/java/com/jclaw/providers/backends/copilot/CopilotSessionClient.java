package com.jclaw.providers.backends.copilot;

import com.jclaw.runtime.ExecutionContext;

public interface CopilotSessionClient {
    CopilotSessionResponse send(ExecutionContext context, String model, String prompt) throws Exception;

    record CopilotSessionResponse(String content, String stopReason) {}
}
