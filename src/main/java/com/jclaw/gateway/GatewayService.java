package com.jclaw.gateway;

import com.jclaw.agent.AgentLoop;
import com.jclaw.config.Config;
import io.javalin.Javalin;
import io.javalin.http.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

/**
 * HTTP Gateway Service for REST API access
 * Provides endpoints for agent interaction and system management
 */
public class GatewayService {
    private static final Logger log = LoggerFactory.getLogger(GatewayService.class);

    private final Config config;
    private final AgentLoop agent;
    private Javalin app;
    private volatile boolean running;

    public GatewayService(Config config, AgentLoop agent) {
        this.config = config;
        this.agent = agent;
        this.running = false;
    }

    /**
     * Start the gateway service
     */
    public void start() {
        if (running) {
            log.warn("Gateway already running");
            return;
        }

        String host = config.gateway() != null ? config.gateway().host() : "0.0.0.0";
        int port = config.gateway() != null ? config.gateway().port() : 8080;

        app = Javalin.create(cfg -> {
            cfg.showJavalinBanner = false;
        });

        // Health check
        app.get("/health", ctx -> {
            ctx.json(Map.of(
                "status", "ok",
                "service", "jclaw",
                "version", "1.0.0-dev"
            ));
        });

        // Agent message endpoint
        app.post("/agent/message", this::handleAgentMessage);

        // Agent status
        app.get("/agent/status", ctx -> {
            ctx.json(Map.of(
                "status", "running",
                "tools", agent.getToolCount()
            ));
        });

        // Version info
        app.get("/version", ctx -> {
            ctx.json(Map.of(
                "version", "1.0.0-dev",
                "java", System.getProperty("java.version")
            ));
        });

        app.start(host, port);
        running = true;

        log.info("Gateway service started on {}:{}", host, port);
    }

    /**
     * Stop the gateway service
     */
    public void stop() {
        if (!running) {
            return;
        }

        if (app != null) {
            app.stop();
        }

        running = false;
        log.info("Gateway service stopped");
    }

    /**
     * Handle agent message endpoint
     */
    private void handleAgentMessage(Context ctx) {
        try {
            Map<String, Object> body = ctx.bodyAsClass(Map.class);

            String message = (String) body.get("message");
            String session = (String) body.getOrDefault("session", "gateway:default");

            if (message == null || message.isEmpty()) {
                ctx.status(400).json(Map.of("error", "message is required"));
                return;
            }

            // Process message through agent
            String response = agent.processDirect(message, session);

            ctx.json(Map.of(
                "response", response,
                "session", session
            ));

        } catch (Exception e) {
            log.error("Error processing agent message", e);
            ctx.status(500).json(Map.of("error", e.getMessage()));
        }
    }

    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return app != null ? app.port() : 0;
    }
}
