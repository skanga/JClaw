package com.jclaw.providers.unified;

import com.jclaw.runtime.ExecutionContext;

public interface UnifiedProviderBackend {
    UnifiedProviderResponse generate(UnifiedProviderRequest request, ExecutionContext context) throws Exception;
}
