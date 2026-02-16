package com.jclaw.integration;

import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.cron.CronJob;
import com.jclaw.cron.CronService;
import com.jclaw.heartbeat.HeartbeatService;
import com.jclaw.state.StateManager;
import com.jclaw.tools.ToolResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests for services (message bus, cron, heartbeat, state)
 */
class ServicesIntegrationTest {

    @Test
    void testMessageBusIntegration() throws Exception {
        MessageBus bus = new MessageBus();

        // Register handler
        AtomicInteger handlerCalls = new AtomicInteger(0);
        bus.registerHandler("test", msg -> handlerCalls.incrementAndGet());

        // Publish inbound
        InboundMessage inbound = new InboundMessage(
            "test", "user1", "chat1", "Hello", null, "session1", null
        );
        bus.publishInbound(inbound);

        // Consume
        InboundMessage received = bus.consumeInbound(1, TimeUnit.SECONDS);
        assertNotNull(received);
        assertEquals("Hello", received.content());

        // Publish outbound
        OutboundMessage outbound = new OutboundMessage("test", "chat1", "Response", null);
        bus.publishOutbound(outbound);

        // Subscribe
        OutboundMessage outReceived = bus.subscribeOutbound(1, TimeUnit.SECONDS);
        assertNotNull(outReceived);
        assertEquals("Response", outReceived.content());
    }

    @Test
    void testCronServiceIntegration(@TempDir Path tempDir) throws Exception {
        Path storePath = tempDir.resolve("cron.json");
        AtomicInteger execCount = new AtomicInteger(0);

        CronService service = new CronService(storePath.toString(), job -> {
            execCount.incrementAndGet();
            return "executed";
        });
        service.start();

        // Add job
        CronJob job = service.addJob(
            "test-job",
            "Test message",
            null,
            true,
            2, // 2 seconds from now
            null,
            null,
            true // delete after run
        );

        assertNotNull(job);
        assertEquals("test-job", job.name());

        // Wait for execution
        Thread.sleep(3000);

        // Verify execution
        assertTrue(execCount.get() > 0);

        // Verify job was deleted
        List<CronJob> jobs = service.listJobs();
        assertEquals(0, jobs.size());

        service.shutdown();
    }

    @Test
    void testHeartbeatServiceIntegration(@TempDir Path tempDir) throws Exception {
        AtomicInteger heartbeatCalls = new AtomicInteger(0);

        HeartbeatService service = new HeartbeatService(
            tempDir.toString(),
            5,
            true,
            (prompt, channel, chatId) -> {
                heartbeatCalls.incrementAndGet();
                return ToolResult.silent("HEARTBEAT_OK");
            }
        );

        // First execution creates template
        service.executeHeartbeat();

        // Should create HEARTBEAT.md template
        assertTrue(tempDir.resolve("HEARTBEAT.md").toFile().exists());

        // Second execution processes the template
        service.executeHeartbeat();

        // Verify execution
        assertEquals(1, heartbeatCalls.get());
    }

    @Test
    void testHeartbeatChannelDelivery(@TempDir Path tempDir) throws Exception {
        MessageBus bus = new MessageBus();
        StateManager stateManager = new StateManager(tempDir.toString());

        // Set last channel
        stateManager.setLastChannel("telegram");
        stateManager.setLastChatID("123456");

        // Create HEARTBEAT.md
        Path heartbeatFile = tempDir.resolve("HEARTBEAT.md");
        Files.writeString(heartbeatFile, "Check system status");

        HeartbeatService service = new HeartbeatService(
            tempDir.toString(),
            5,
            true,
            (prompt, channel, chatId) -> ToolResult.user("Alert: System check needed!")
        );
        service.setMessageBus(bus);
        service.setStateManager(stateManager);

        // Execute heartbeat
        service.executeHeartbeat();

        // Check message was published to bus
        OutboundMessage msg = bus.subscribeOutbound(1, TimeUnit.SECONDS);
        assertNotNull(msg);
        assertEquals("telegram", msg.channel());
        assertEquals("123456", msg.chatId());
        assertTrue(msg.content().contains("Heartbeat Alert"));
        assertTrue(msg.content().contains("System check needed"));
    }

    @Test
    void testStateManagerIntegration(@TempDir Path tempDir) throws Exception {
        StateManager state1 = new StateManager(tempDir.toString());

        // Set state
        state1.setLastChannel("telegram:123");
        state1.setLastChatID("chat456");

        // Create new manager (should load persisted state)
        StateManager state2 = new StateManager(tempDir.toString());

        // Verify persistence
        assertEquals("telegram:123", state2.getLastChannel());
        assertEquals("chat456", state2.getLastChatID());
        assertNotNull(state2.getTimestamp());
    }

    @Test
    void testFullWorkflow(@TempDir Path tempDir) throws Exception {
        // Create message bus
        MessageBus bus = new MessageBus();

        // Create state manager
        StateManager state = new StateManager(tempDir.toString());

        // Create heartbeat service
        HeartbeatService heartbeat = new HeartbeatService(
            tempDir.toString(),
            5,
            true,
            (prompt, channel, chatId) -> ToolResult.silent("HEARTBEAT_OK")
        );
        heartbeat.setMessageBus(bus);

        // Simulate user interaction
        state.setLastChannel("cli:user");

        // Execute heartbeat
        heartbeat.executeHeartbeat();

        // Verify state persisted
        assertEquals("cli:user", state.getLastChannel());
    }
}
