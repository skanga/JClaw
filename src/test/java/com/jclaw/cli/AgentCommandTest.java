package com.jclaw.cli;

import com.jclaw.agent.AgentLoop;
import com.jclaw.config.Config;
import com.jclaw.cron.CronService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class AgentCommandTest {

    @Test
    void registerAgentCronToolReturnsNullForMissingInputs() {
        assertNull(AgentCommand.registerAgentCronTool(null, null));
        assertNull(AgentCommand.registerAgentCronTool(mock(AgentLoop.class), null));
    }

    @Test
    void registerAgentCronToolStartsCronServiceAndRegistersTool(@TempDir Path workspace) {
        Config.AgentDefaults agentDefaults = new Config.AgentDefaults(
            workspace.toString(),
            true,
            "anthropic",
            "claude-3-5-sonnet-20241022",
            8192,
            0.7,
            20
        );
        Config config = Config.createDefault().withAgents(new Config.AgentsConfig(agentDefaults));
        AgentLoop agent = mock(AgentLoop.class);

        CronService cronService = null;
        try {
            cronService = AgentCommand.registerAgentCronTool(agent, config);

            assertNotNull(cronService);
            assertTrue(cronService.isRunning());
            verify(agent).registerCronTool(cronService);
        } finally {
            if (cronService != null) {
                cronService.shutdown();
            }
            assertFalse(cronService != null && cronService.isRunning());
        }
    }
}
