package com.jclaw.agent;

import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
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

class AgentCoreToolParityTest {

    @Test
    void testCoreToolsAreRegistered(@TempDir Path tempDir) {
        Config config = ConfigLoader.createDefault();
        AtomicReference<Set<String>> toolNames = new AtomicReference<>(Set.of());

        LLMProvider mockProvider = (messages, tools) -> {
            toolNames.set(extractNames(tools));
            return new LLMProvider.LLMResponse("ok", List.of(), "end_turn");
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, mockProvider);
        agent.processDirect("test", "telegram:123");

        Set<String> names = toolNames.get();
        assertTrue(names.contains("read_file"));
        assertTrue(names.contains("write_file"));
        assertTrue(names.contains("list_dir"));
        assertTrue(names.contains("edit_file"));
        assertTrue(names.contains("append_file"));
        assertTrue(names.contains("exec"));
        assertTrue(names.contains("web_fetch"));
        assertTrue(names.contains("message"));
        assertTrue(names.contains("spawn"));
        assertTrue(names.contains("subagent"));
    }

    private Set<String> extractNames(List<Tool> tools) {
        Set<String> names = new HashSet<>();
        for (Tool tool : tools) {
            names.add(tool.name());
        }
        return names;
    }
}
