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

        // Filesystem tools
        registry.register(new ReadFileTool(workspace, restrict));
        registry.register(new WriteFileTool(workspace, restrict));
        registry.register(new ListDirTool(workspace, restrict));
        registry.register(new ExecTool(workspace, restrict));

        // Web search tool
        registerWebSearchTool(registry, config);

        // Web fetch tool (always enabled)
        registry.register(new WebFetchTool(50000));

        return registry;
    }

    private void registerWebSearchTool(ToolRegistry registry, Config config) {
        if (config.tools() == null || config.tools().web() == null) {
            return;
        }

        var webConfig = config.tools().web();
        SearchProvider provider = null;
        int maxResults = 5;

        // Priority: Brave > DuckDuckGo
        if (webConfig.brave() != null && webConfig.brave().enabled() &&
            webConfig.brave().apiKey() != null && !webConfig.brave().apiKey().isEmpty()) {
            provider = new BraveSearchProvider(webConfig.brave().apiKey());
            maxResults = webConfig.brave().maxResults() > 0 ? webConfig.brave().maxResults() : 5;
        } else if (webConfig.duckduckgo() != null && webConfig.duckduckgo().enabled()) {
            provider = new DuckDuckGoSearchProvider();
            maxResults = webConfig.duckduckgo().maxResults() > 0 ? webConfig.duckduckgo().maxResults() : 5;
        }

        if (provider != null) {
            registry.register(new WebSearchTool(provider, maxResults));
        }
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
