package com.jclaw.agent;

import com.jclaw.config.Config;
import com.jclaw.providers.LLMProvider;
import com.jclaw.session.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ReviewSummaryRegressionTest {
    @TempDir Path root;

    @Test void appendsDoNotDiscardOriginalUnsummarizedTail() throws Exception { exercise(false); }
    @Test void staleSummaryDoesNotResurrectClearedSession() throws Exception { exercise(true); }

    private void exercise(boolean clear) throws Exception {
        String home = System.getProperty("user.home");
        System.setProperty("user.home", root.toString());
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AgentLoop agent = null;
        try {
            LLMProvider provider = (messages, tools) -> {
                entered.countDown();
                try { assertTrue(release.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new RuntimeException(e); }
                return new LLMProvider.LLMResponse("summary", List.of(), "stop");
            };
            agent = new AgentLoop(root.toString(), Config.createDefault(), provider);
            var field = AgentLoop.class.getDeclaredField("sessionManager"); field.setAccessible(true);
            SessionManager sessions = (SessionManager) field.get(agent);
            for (int i = 0; i < 10; i++) sessions.addMessage("cli:test", new Message("user", "original-" + i));
            var method = AgentLoop.class.getDeclaredMethod("summarizeSession", String.class); method.setAccessible(true);
            AgentLoop loop = agent;
            var future = CompletableFuture.runAsync(() -> {
                try { method.invoke(loop, "cli:test"); }
                catch (Exception e) { throw new RuntimeException(e); }
            });
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                if (clear) sessions.clearSession("cli:test");
                else for (int i = 0; i < 4; i++) sessions.addMessage("cli:test", new Message("user", "new-" + i));
            } finally { release.countDown(); }
            future.get(10, TimeUnit.SECONDS);
            if (clear) {
                assertEquals("", sessions.getSummary("cli:test"));
                assertEquals(0, sessions.getMessageCount("cli:test"));
            } else {
                assertEquals(List.of("original-6", "original-7", "original-8", "original-9", "new-0", "new-1", "new-2", "new-3"),
                    sessions.getMessages("cli:test").stream().map(Message::content).toList());
            }
        } finally {
            release.countDown();
            if (agent != null) agent.shutdown();
            System.setProperty("user.home", home);
        }
    }
}
