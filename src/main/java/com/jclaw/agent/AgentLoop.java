package com.jclaw.agent;

import com.jclaw.config.Config;
import com.jclaw.providers.LLMProvider;
import com.jclaw.session.Message;
import com.jclaw.session.SessionManager;
import com.jclaw.tools.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

public class AgentLoop {
    private static final Logger log = LoggerFactory.getLogger(AgentLoop.class);

    private final SessionManager sessionManager;
    private final ToolRegistry toolRegistry;
    private final LLMProvider provider;
    private final Config config;
    private final String workspace;

    public AgentLoop(String workspace, Config config, LLMProvider provider) {
        this.workspace = workspace;
        this.config = config;
        this.provider = provider;
        this.sessionManager = new SessionManager(workspace);
        this.toolRegistry = createToolRegistry(workspace, config);
    }

    private ToolRegistry createToolRegistry(String workspace, Config config) {
        boolean restrict = config.agents().defaults().restrictToWorkspace();
        ToolRegistry registry = new ToolRegistry();

        registry.register(new ReadFileTool(workspace, restrict));
        registry.register(new WriteFileTool(workspace, restrict));
        registry.register(new ListDirTool(workspace, restrict));
        registry.register(new ExecTool(workspace, restrict));

        return registry;
    }

    public String processDirect(String userMessage, String sessionKey) {
        sessionManager.addMessage(sessionKey, new Message("user", userMessage));

        List<Message> messages = sessionManager.getMessages(sessionKey);
        LLMProvider.LLMResponse response = provider.generate(
            messages,
            toolRegistry.getAllTools().stream().toList()
        );

        sessionManager.addMessage(sessionKey, new Message("assistant", response.content()));
        sessionManager.saveSession(sessionKey);

        return response.content();
    }

    public int getToolCount() {
        return toolRegistry.count();
    }
}
