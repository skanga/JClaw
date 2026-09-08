package com.jclaw.cli;

import com.jclaw.agent.AgentLoop;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.cron.CronJob;
import com.jclaw.state.StateManager;
import com.jclaw.tools.ExecTool;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CronCommandTest {

    @Test
    void executeCronJobReturnsErrorForMissingPayload() {
        String result = CronCommand.executeCronJob(
            mock(AgentLoop.class),
            new MessageBus(10),
            mock(StateManager.class),
            mock(ExecTool.class),
            new CronJob(
                "job-id",
                "name",
                true,
                null,
                null,
                null,
                0L,
                0L,
                false
            )
        );

        assertEquals("Cron job missing payload", result);
    }

    @Test
    void executeCronJobInvokesAgentForDeliverFalse() {
        AgentLoop agent = mock(AgentLoop.class);
        when(agent.processDirect("run cleanup", "cron:cron-job")).thenReturn("done");

        String result = CronCommand.executeCronJob(
            agent,
            new MessageBus(10),
            mock(StateManager.class),
            mock(ExecTool.class),
            new CronJob(
                "cron-job",
                "cleanup",
                true,
                null,
                new CronJob.CronPayload("message", "run cleanup", null, false, null, null),
                null,
                0L,
                0L,
                false
            )
        );

        verify(agent).processDirect("run cleanup", "cron:cron-job");
        assertEquals("done", result);
    }

    @Test
    void executeCronJobPublishesToBusWhenDeliverEnabled() throws InterruptedException {
        MessageBus bus = new MessageBus(10);
        String result = CronCommand.executeCronJob(
            mock(AgentLoop.class),
            bus,
            mock(StateManager.class),
            mock(ExecTool.class),
            new CronJob(
                "cron-job",
                "cleanup",
                true,
                null,
                new CronJob.CronPayload("message", "run cleanup", null, true, null, null),
                null,
                0L,
                0L,
                false
            )
        );

        OutboundMessage outbound = bus.subscribeOutbound(2, TimeUnit.SECONDS);
        assertNotNull(outbound);
        assertEquals("cli", outbound.channel());
        assertEquals("direct", outbound.chatId());
        assertEquals("run cleanup", outbound.content());
        assertEquals("run cleanup", result);
    }

    @Test
    void executeCronJobRejectsDisallowedCommandPayload() throws InterruptedException {
        ExecTool execTool = mock(ExecTool.class);
        AgentLoop agent = mock(AgentLoop.class);
        when(agent.executeScheduledCommand(org.mockito.ArgumentMatchers.any()))
            .thenReturn(com.jclaw.tools.ToolResult.error("Command blocked by policy: rm"));
        MessageBus bus = new MessageBus(10);

        String result = CronCommand.executeCronJob(
            agent,
            bus,
            mock(StateManager.class),
            execTool,
            new CronJob(
                "cron-job",
                "cleanup",
                true,
                null,
                new CronJob.CronPayload("command", null, "rm -rf /", false, null, null),
                null,
                0L,
                0L,
                false
            )
        );

        assertTrue(result.contains("Error executing scheduled command 'rm -rf /':"));
        assertTrue(result.contains("Command blocked by policy"));
        assertNotNull(bus.subscribeOutbound(1, TimeUnit.SECONDS));
        verify(agent).executeScheduledCommand(org.mockito.ArgumentMatchers.any());
        verify(execTool, never()).execute(anyMap());
    }

    @Test
    void resolveCronPayloadReturnsNullWhenMissingMessageAndCommand() {
        assertNull(CronCommand.resolveCronPayload(new CronJob(
            "cron-job",
            "cleanup",
            true,
            null,
            new CronJob.CronPayload("empty", "", null, false, null, null),
            null,
            0L,
            0L,
            false
        )));
    }

    @Test
    void pickDeliveryValuesFallBackToState() {
        StateManager state = mock(StateManager.class);
        when(state.getLastChannel()).thenReturn("discord");
        when(state.getLastChatID()).thenReturn("chat-1");

        assertEquals("discord", CronCommand.pickDeliveryChannel(state, ""));
        assertEquals("discord", CronCommand.pickDeliveryChannel(state, "   "));
        assertEquals("chat-1", CronCommand.pickDeliveryTo(state, "  "));
    }

    @Test
    void pickDeliveryValuesReturnConfiguredWhenPresent() {
        StateManager state = mock(StateManager.class);
        when(state.getLastChannel()).thenReturn("discord");
        when(state.getLastChatID()).thenReturn("chat-1");

        assertEquals("configured-channel", CronCommand.pickDeliveryChannel(state, "configured-channel"));
        assertEquals("configured-chat", CronCommand.pickDeliveryTo(state, "configured-chat"));
    }

    @Test
    void pickDeliveryChannelFallsBackToStateAndNulls() {
        StateManager state = mock(StateManager.class);
        when(state.getLastChannel()).thenReturn("discord");
        when(state.getLastChatID()).thenReturn("chat-1");

        assertEquals("discord", CronCommand.pickDeliveryChannel(state, ""));
        assertEquals("discord", CronCommand.pickDeliveryChannel(state, "   "));
        assertEquals("discord", CronCommand.pickDeliveryChannel(state, null));
        assertEquals("chat-1", CronCommand.pickDeliveryTo(state, "   "));
        assertNull(CronCommand.pickDeliveryTo(null, null));
        assertNull(CronCommand.pickDeliveryChannel(null, null));
        assertNull(CronCommand.pickDeliveryTo(null, "  "));
    }
}
