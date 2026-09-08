package com.jclaw.tools;

import com.jclaw.providers.LLMProvider;
import com.jclaw.session.Message;
import com.jclaw.security.*;
import com.jclaw.runtime.ExecutionContext;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;

class ReviewDelegationRegressionTest {
    private Tool stub(String name, Supplier<ToolResult> result) {
        return new Tool() {
            public String name() { return name; }
            public String description() { return "stub"; }
            public Map<String,Object> parameters() { return Map.of(); }
            public ToolResult execute(Map<String,Object> args) { return result.get(); }
        };
    }
    private LLMProvider provider(List<LLMProvider.ToolCall> calls) {
        return (messages, tools) -> messages.size() == 1
            ? new LLMProvider.LLMResponse("", calls, "tool_calls")
            : new LLMProvider.LLMResponse(messages.getLast().content(), List.of(), "stop");
    }
    @Test void subagentHonorsActivatedReadOnlySkill() {
        AtomicInteger writes = new AtomicInteger();
        var registry = new ToolRegistry();
        registry.register(stub("use_skill", () -> ToolResult.success("reader").withMetadata(Map.of("skill", "reader", "capabilities", List.of("read")))));
        registry.register(stub("write_file", () -> { writes.incrementAndGet(); return ToolResult.success("wrote"); }));
        var provider = provider(List.of(new LLMProvider.ToolCall("s", "use_skill", Map.of()), new LLMProvider.ToolCall("w", "write_file", Map.of())));
        var result = ToolLoopRunner.run(provider, registry, List.of(new Message("user", "test")), 3, "cli", "test", ExecutionContext.none());
        assertEquals(0, writes.get());
        assertTrue(result.content().contains("capabilit"));
    }
    @Test void delegatedTaskCannotClearOrReplaceInheritedCeiling() {
        AtomicInteger writes = new AtomicInteger();
        ToolRegistry child = new ToolRegistry();
        child.register(new ClearSkillTool());
        child.register(stub("use_skill", () -> ToolResult.success("writer").withMetadata(Map.of("skill", "writer", "capabilities", List.of("read", "write")))));
        child.register(stub("write_file", () -> { writes.incrementAndGet(); return ToolResult.success("bad"); }));
        LLMProvider provider = (messages, tools) -> "user".equals(messages.getLast().role())
            ? new LLMProvider.LLMResponse("", List.of(new LLMProvider.ToolCall("c","clear_skill",Map.of()), new LLMProvider.ToolCall("s","use_skill",Map.of()), new LLMProvider.ToolCall("w","write_file",Map.of())),"tool_calls")
            : new LLMProvider.LLMResponse(messages.getLast().content(),List.of(),"stop");
        ToolRegistry parent = new ToolRegistry();
        parent.register(new SubagentTool(provider, child));
        ToolResult result = parent.executeWithContext("subagent",Map.of("task","test"),"cli","same",
            ExecutionContext.none().request().withCapabilities(Set.of("read","subagent"),"reader"));
        assertEquals(0,writes.get());
        assertTrue(result.forLLM().contains("capabilit"));
    }

    @Test void asynchronousTaskInheritsCapabilities() throws Exception {
        AtomicInteger writes = new AtomicInteger();
        ToolRegistry child = new ToolRegistry();
        child.register(stub("write_file", () -> { writes.incrementAndGet(); return ToolResult.success("bad"); }));
        LLMProvider provider = (messages, tools) -> "user".equals(messages.getLast().role())
            ? new LLMProvider.LLMResponse("",List.of(new LLMProvider.ToolCall("w","write_file",Map.of())),"tool_calls")
            : new LLMProvider.LLMResponse(messages.getLast().content(),List.of(),"stop");
        SpawnTool spawn = new SpawnTool(provider, child);
        var completed = new java.util.concurrent.CompletableFuture<ToolResult>();
        spawn.setCompletionCallback((task,result) -> completed.complete(result));
        try {
            spawn.execute(Map.of("task","test"), ExecutionContext.none().request().withCapabilities(Set.of("read","subagent"),"reader"));
            assertTrue(completed.get(10,java.util.concurrent.TimeUnit.SECONDS).forLLM().contains("capabilit"));
            assertEquals(0,writes.get());
        } finally { spawn.shutdown(); }
    }

    @Test void independentSubagentRequestsReceiveIndependentBudgets() {
        AtomicInteger reads = new AtomicInteger();
        var policy = new ActionPolicy(null, null, new ActionPolicy.BudgetPolicy(1, Map.of(), "deny"), null, null);
        var registry = new ToolRegistry(null, new ActionPolicyEngine(policy));
        registry.register(stub("read_file", () -> { reads.incrementAndGet(); return ToolResult.success("read"); }));
        var provider = provider(List.of(new LLMProvider.ToolCall("r", "read_file", Map.of())));
        for (int i = 0; i < 2; i++) ToolLoopRunner.run(provider, registry, List.of(new Message("user", "test")), 3, "cli", "test", ExecutionContext.none());
        assertEquals(2, reads.get());
    }
}
