package com.jclaw.providers.common;

import com.jclaw.runtime.ExecutionContext;

public interface BackendGenerator {
    ProviderResponse generate(ProviderRequest request, ExecutionContext context) throws Exception;
}
