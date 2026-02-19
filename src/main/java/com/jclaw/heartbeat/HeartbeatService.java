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
import java.nio.file.StandardOpenOption;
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

    @FunctionalInterface
    public interface HeartbeatHandler {
        ToolResult handle(String prompt, String channel, String chatId);
    }

    public HeartbeatService(String workspace, int intervalMinutes, boolean enabled, HeartbeatHandler handler) {
        this.workspace = workspace;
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

        if (running) {
            log.info("Heartbeat service already running");
            return;
        }

        stopped = false;
        scheduler = Executors.newSingleThreadScheduledExecutor();
        running = true;

        // First heartbeat after 1 second, then periodic
        scheduler.schedule(this::executeHeartbeat, 1, TimeUnit.SECONDS);
        scheduler.scheduleAtFixedRate(
            this::executeHeartbeat,
            intervalMinutes,
            intervalMinutes,
            TimeUnit.MINUTES
        );

        log.info("Heartbeat service started (interval: {} minutes)", intervalMinutes);
    }

    public void stop() {
        if (!running) {
            return;
        }

        running = false;
        stopped = true;
        if (scheduler != null) {
            scheduler.shutdownNow();
            try {
                if (!scheduler.awaitTermination(2, TimeUnit.SECONDS)) {
                    scheduler.shutdownNow();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                scheduler.shutdownNow();
            }
            scheduler = null;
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
                logToFile("ERROR", "Heartbeat error: " + errorMessage);
                return;
            }

            if (result.async()) {
                String asyncMessage = !result.forLLM().isBlank() ? result.forLLM() : "background task started";
                log.info("Async heartbeat task started: {}", asyncMessage);
                logToFile("INFO", "Heartbeat async: " + asyncMessage);
                return;
            }

            if (result.silent()) {
                String silentMessage = !result.forLLM().isBlank() ? result.forLLM() : "Heartbeat completed silently";
                log.info("Heartbeat OK - silent");
                logToFile("INFO", "Heartbeat completed: " + silentMessage);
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
                // Fallback: just log if message bus not available
                logToFile("INFO", "Heartbeat result: " + content);
                log.info("Heartbeat completed: {}", content);
            }
        } catch (Exception e) {
            log.error("Heartbeat execution failed", e);
            logToFile("ERROR", "Heartbeat failed: " + e.getMessage());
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
            logToFile("ERROR", "Error reading HEARTBEAT.md: " + e.getMessage());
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
            logToFile("INFO", "Created default HEARTBEAT.md template");
        } catch (IOException e) {
            log.error("Failed to create default HEARTBEAT.md", e);
            logToFile("ERROR", "Failed to create default HEARTBEAT.md: " + e.getMessage());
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
                logToFile("WARN", "No delivery target - result: " + result);
                return;
            }

            // Format heartbeat notification
            String notification = "Heartbeat Alert: " + result;

            // Publish to message bus
            OutboundMessage outbound = new OutboundMessage(channel, chatId, notification, null);
            try {
                messageBus.publishOutboundOrThrow(outbound);
            } catch (MessagePublishException e) {
                if (e.reason() == PublishFailureReason.QUEUE_FULL) {
                    log.warn("Skipping heartbeat delivery because outbound queue is full for {}:{}", channel, chatId);
                    logToFile("WARN", "Heartbeat result dropped due to full outbound queue: " + notification);
                    return;
                }

                log.error("Failed to deliver heartbeat result for {}:{}", channel, chatId, e);
                logToFile("ERROR", "Heartbeat result failed to deliver: " + notification);
                return;
            }

            logToFile("INFO", "Heartbeat result delivered to " + channel + ":" + chatId);
            log.info("Heartbeat result sent to {}:{}", channel, chatId);

        } catch (Exception e) {
            log.error("Failed to deliver heartbeat to channel", e);
            logToFile("ERROR", "Delivery failed: " + e.getMessage());
            // Fallback: just log the result
            logToFile("INFO", "Heartbeat result: " + result);
        }
    }

    private void logToFile(String level, String message) {
        Path logFile = Path.of(workspace, "heartbeat.log");
        String timestamp = LocalDateTime.now().format(TIMESTAMP_FORMAT);
        String logLine = String.format("[%s] [%s] %s%n", timestamp, level, message);

        try {
            Files.writeString(logFile,
                logLine,
                Files.exists(logFile)
                    ? StandardOpenOption.APPEND
                    : StandardOpenOption.CREATE);
        } catch (IOException e) {
            log.error("Failed to write to heartbeat.log", e);
        }
    }
}
