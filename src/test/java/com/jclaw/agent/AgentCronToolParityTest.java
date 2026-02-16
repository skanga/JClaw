package com.jclaw.agent;

import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import com.jclaw.cron.CronService;
import com.jclaw.providers.LLMProvider;
import com.jclaw.tools.Tool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentCronToolParityTest {

    @Test
    void testCronToolCanBeRegisteredForGatewayRuntime(@TempDir Path tempDir) {
        Config config = ConfigLoader.createDefault();
        AtomicReference<Set<String>> toolNames = new AtomicReference<>(Set.of());

        LLMProvider mockProvider = (messages, tools) -> {
            toolNames.set(extractNames(tools));
            return new LLMProvider.LLMResponse("ok", List.of(), "end_turn");
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, mockProvider);
        CronService cronService = new CronService(
            tempDir.resolve("cron").resolve("jobs.json").toString(),
            job -> "ok"
        );
        agent.registerCronTool(cronService);

        agent.processDirect("test", "telegram:123");

        assertTrue(toolNames.get().contains("cron"));
    }

    private Set<String> extractNames(List<Tool> tools) {
        Set<String> names = new HashSet<>();
        for (Tool tool : tools) {
            names.add(tool.name());
        }
        return names;
    }
}
