// src/main/java/com/jclaw/providers/ProviderFactory.java
package com.jclaw.providers;

import com.jclaw.config.Config;

public class ProviderFactory {
    public static LLMProvider create(Config config) {
        String provider = config.agents().defaults().provider();
        String model = config.agents().defaults().model();
        int maxTokens = config.agents().defaults().maxTokens();
        double temperature = config.agents().defaults().temperature();

        return switch (provider) {
            case "anthropic" -> new AnthropicProvider(
                config.providers().anthropic() != null ? config.providers().anthropic().apiKey() : null,
                model,
                maxTokens,
                temperature
            );
            // Add more providers as needed
            default -> throw new IllegalArgumentException("Unknown provider: " + provider);
        };
    }
}
