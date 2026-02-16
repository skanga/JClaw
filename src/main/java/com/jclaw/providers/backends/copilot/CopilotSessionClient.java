package com.jclaw.providers.backends.copilot;

import com.jclaw.runtime.ExecutionContext;

public interface CopilotSessionClient {
    String send(ExecutionContext context, String model, String prompt) throws Exception;
}
