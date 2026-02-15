// src/test/java/com/jclaw/providers/ProviderFactoryTest.java
package com.jclaw.providers;

import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProviderFactoryTest {
    @Test
    void testCreateAnthropicProvider() {
        Config config = ConfigLoader.createDefault();
        // Test creation doesn't fail (actual API calls won't work without key)
        assertDoesNotThrow(() -> ProviderFactory.create(config));
    }
}
