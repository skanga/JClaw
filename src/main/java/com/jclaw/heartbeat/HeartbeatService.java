package com.jclaw.heartbeat;

import com.jclaw.bus.MessageBus;
import com.jclaw.bus.PublishFailureReason;
import com.jclaw.bus.MessagePublishException;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.state.StateManager;
import com.jclaw.tools.ToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Periodic heartbeat service for proactive agent checks
 */
public class HeartbeatService {
    private static final Logger log = LoggerFactory.getLogger(HeartbeatService.class);
    private static final int MAX_HEARTBEAT_LOG_LENGTH = 512;
    private static final int MIN_INTERVAL_MINUTES = 5;
    private static final int DEFAULT_INTERVAL_MINUTES = 30;
    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final String workspace;
    private final int intervalMinutes;
    private final boolean enabled;
    private final HeartbeatHandler handler;
    private MessageBus messageBus;
    private StateManager stateManager;
    private ScheduledExecutorService scheduler;
    private volatile boolean running;
    private volatile boolean stopped;
    private final Object lifecycleLock = new Object();

    @FunctionalInterface
    public interface HeartbeatHandler {
        ToolResult handle(String prompt, String channel, String chatId);
    }

    public HeartbeatService(String workspace, int intervalMinutes, boolean enabled, HeartbeatHandler handler) {
        this.workspace = workspace;
        // Enforce a floor to avoid excessive heartbeat churn and clamp invalid/empty values.
        this.intervalMinutes = Math.max(intervalMinutes > 0 ? intervalMinutes : DEFAULT_INTERVAL_MINUTES, MIN_INTERVAL_MINUTES);
        this.enabled = enabled;
        this.handler = handler;
        this.running = false;
        this.stopped = false;
    }

    public void setMessageBus(MessageBus messageBus) {
        this.messageBus = messageBus;
    }

    public void setStateManager(StateManager stateManager) {
        this.stateManager = stateManager;
    }

    public void start() {
        if (!enabled) {
            log.info("Heartbeat service disabled");
            return;
        }

        synchronized (lifecycleLock) {
            // Ensure we don't create multiple schedulers for the same service instance.
            if (running) {
                log.info("Heartbeat service already running");
                return;
            }

            stopped = false;
            ScheduledExecutorService localScheduler = Executors.newSingleThreadScheduledExecutor();

            try {
                // First heartbeat after 1 second to catch immediate startup opportunities,
                // then periodic fixed-rate scheduling for regular checks.
                localScheduler.schedule(this::executeHeartbeat, 1, TimeUnit.SECONDS);
                localScheduler.scheduleAtFixedRate(
                    this::executeHeartbeat,
                    intervalMinutes,
                    intervalMinutes,
                    TimeUnit.MINUTES
                );

                scheduler = localScheduler;
                running = true;
                log.info("Heartbeat service started (interval: {} minutes)", intervalMinutes);
            } catch (RuntimeException e) {
                localScheduler.shutdownNow();
                throw e;
            }
        }
    }

    public void stop() {
        ScheduledExecutorService activeScheduler;

        synchronized (lifecycleLock) {
            if (!running) {
                return;
            }
            running = false;
            stopped = true;
            activeScheduler = scheduler;
            scheduler = null;
        }

        if (activeScheduler != null) {
            activeScheduler.shutdownNow();
            try {
                if (!activeScheduler.awaitTermination(2, TimeUnit.SECONDS)) {
                    activeScheduler.shutdownNow();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                activeScheduler.shutdownNow();
            }
        }

        log.info("Heartbeat service stopped");
    }

    public boolean isRunning() {
        return running;
    }

    public void executeHeartbeat() {
        if (!enabled) {
            return;
        }
        if (stopped) {
            return;
        }

        log.debug("Executing heartbeat");

        String prompt = buildPrompt();
        if (prompt == null || prompt.isEmpty()) {
            log.info("No heartbeat prompt (HEARTBEAT.md empty or missing)");
            return;
        }

        try {
            // Resolve last routing context lazily from state to keep heartbeats going even
            // when explicit runtime routing info is not provided.
            String channel = stateManager != null ? stateManager.getLastChannel() : null;
            String chatId = stateManager != null ? stateManager.getLastChatID() : null;

            ToolResult result = handler.handle(prompt, channel, chatId);

            if (result == null) {
                log.info("Heartbeat handler returned null");
                return;
            }

            if (result.isError()) {
                String errorMessage = result.getContentForLLM();
                log.error("Heartbeat handler returned error: {}", errorMessage);
                if (result.error() != null) {
                    log.debug("Heartbeat handler error details: {}", result.error().getClass().getName());
                    log.debug("Heartbeat handler error message: {}", result.error().getMessage());
                }
                return;
            }

            if (result.async()) {
                String asyncMessage = !result.forLLM().isBlank() ? result.forLLM() : "background task started";
                log.info("Async heartbeat task started: {}", asyncMessage);
                return;
            }

            if (result.silent()) {
                String silentMessage = !result.forLLM().isBlank() ? result.forLLM() : "Heartbeat completed silently";
                log.info("Heartbeat OK - silent");
                return;
            }

            String content = !result.forUser().isBlank() ? result.forUser() : result.forLLM();
            if (content == null || content.isBlank()) {
                log.info("Heartbeat result empty after processing");
                return;
            }

            // Send result to user via message bus
            if (messageBus != null) {
                deliverToChannel(content, channel, chatId);
            } else {
                // Fallback: log heartbeat result only.
                log.info("Heartbeat completed: {}", content);
            }
        } catch (Exception e) {
            log.error("Heartbeat execution failed", e);
        }
    }

    private String buildPrompt() {
        Path heartbeatPath = Path.of(workspace, "HEARTBEAT.md");

        if (!Files.exists(heartbeatPath)) {
            createDefaultHeartbeatTemplate();
            return null;
        }

        try {
            String content = Files.readString(heartbeatPath);
            if (content.trim().isEmpty()) {
                return null;
            }

            String now = LocalDateTime.now().format(TIMESTAMP_FORMAT);
            return String.format("""
                # Heartbeat Check

                Current time: %s

                You are a proactive AI assistant. This is a scheduled heartbeat check.
                Review the following tasks and execute any necessary actions using available skills.
                If there is nothing that requires attention, respond ONLY with: HEARTBEAT_OK

                %s
                """, now, content);
        } catch (IOException e) {
            log.error("Error reading HEARTBEAT.md", e);
            return null;
        }
    }

    private void createDefaultHeartbeatTemplate() {
        Path heartbeatPath = Path.of(workspace, "HEARTBEAT.md");

        String defaultContent = """
            # Heartbeat Check List

            This file contains tasks for the heartbeat service to check periodically.

            ## Examples

            - Check for unread messages
            - Review upcoming calendar events
            - Check system status

            ## Instructions

            - Execute ALL tasks listed below. Do NOT skip any task.
            - For simple tasks, respond directly.
            - For complex tasks that may take time, delegate as appropriate.
            - Only respond with HEARTBEAT_OK when ALL tasks are done AND nothing needs attention.

            ---

            Add your heartbeat tasks below this line:
            """;

        try {
            Files.writeString(heartbeatPath, defaultContent);
            log.info("Created default HEARTBEAT.md template at {}", heartbeatPath);
        } catch (IOException e) {
            log.error("Failed to create default HEARTBEAT.md", e);
        }
    }

    /**
     * Deliver heartbeat result to the last active channel
     */
    private void deliverToChannel(String result, String channel, String chatId) {
        try {
            if ((channel == null || channel.isBlank()) && stateManager != null) {
                channel = stateManager.getLastChannel();
            }
            if ((chatId == null || chatId.isBlank()) && stateManager != null) {
                chatId = stateManager.getLastChatID();
            }

            if (channel == null || chatId == null) {
                log.warn("No last channel/chatId in state - cannot deliver heartbeat result");
                log.warn("No delivery target - result: {}", truncateLogValue(result));
                return;
            }

            // Format heartbeat notification
            String notification = "Heartbeat Alert: " + result;

            // Publish to message bus if possible, with explicit behavior for full queue.
            OutboundMessage outbound = new OutboundMessage(channel, chatId, notification, null, null);
            try {
                messageBus.publishOutboundOrThrow(outbound);
            } catch (MessagePublishException e) {
                if (e.reason() == PublishFailureReason.QUEUE_FULL) {
                    log.warn("Skipping heartbeat delivery because outbound queue is full for {}:{}", channel, chatId);
                    log.warn("Heartbeat result dropped due to full outbound queue: {}", truncateLogValue(notification));
                    return;
                }

                log.error("Failed to deliver heartbeat result for {}:{}", channel, chatId, e);
                return;
            }

            log.info("Heartbeat result delivered to {}:{}", channel, chatId);
            log.info("Heartbeat result sent to {}:{}", channel, chatId);

        } catch (Exception e) {
            log.error("Failed to deliver heartbeat to channel", e);
            log.warn("Heartbeat result for fallback logging: {}", truncateLogValue(result));
        }
    }

    private static String truncateLogValue(String value) {
        if (value == null || value.length() <= MAX_HEARTBEAT_LOG_LENGTH) {
            return value;
        }
        // Keep logs compact and safe while retaining a stable prefix for correlation.
        return value.substring(0, MAX_HEARTBEAT_LOG_LENGTH) + "...";
    }
}
