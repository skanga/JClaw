package com.jclaw.security;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionPolicyEngineTest {

    @Test
    void allowsShellCommandPresentInPolicyAllowList() {
        ActionPolicy policy = new ActionPolicy(
            null,
            new ActionPolicy.ShellPolicy(java.util.List.of("echo"), java.util.List.of()),
            null,
            null,
            null
        );

        ActionPolicyEngine.Evaluation evaluation = new ActionPolicyEngine(policy)
            .evaluate("exec", Map.of("command", "echo hello"), "session-a");

        assertEquals(ActionDecision.ALLOW, evaluation.decision());
    }

    @Test
    void deniesShellCommandPresentInPolicyDenyList() {
        ActionPolicy policy = new ActionPolicy(
            null,
            new ActionPolicy.ShellPolicy(java.util.List.of("echo", "git"), java.util.List.of("echo")),
            null,
            null,
            null
        );

        ActionPolicyEngine.Evaluation evaluation = new ActionPolicyEngine(policy)
            .evaluate("exec", Map.of("command", "echo hello"), "session-a");

        assertEquals(ActionDecision.DENY, evaluation.decision());
        assertTrue(evaluation.reason().contains("echo"));
    }

    @Test
    void returnsDryRunForWriteToolWhenEnabled() {
        ActionPolicy policy = new ActionPolicy(
            null,
            null,
            null,
            new ActionPolicy.DryRunPolicy(true, true, true),
            null
        );

        ActionPolicyEngine.Evaluation evaluation = new ActionPolicyEngine(policy)
            .evaluate("write_file", Map.of("path", "notes.txt", "content", "hi"), "session-a");

        assertEquals(ActionDecision.DRY_RUN, evaluation.decision());
    }

    @Test
    void deniesWhenSessionBudgetExceeded() {
        ActionPolicy policy = new ActionPolicy(
            null,
            new ActionPolicy.ShellPolicy(java.util.List.of("echo"), java.util.List.of()),
            new ActionPolicy.BudgetPolicy(1, Map.of("shell_exec", 1), "deny"),
            null,
            null
        );
        ActionPolicyEngine engine = new ActionPolicyEngine(policy);

        ActionBudget budget = new ActionBudget();
        assertEquals(ActionDecision.ALLOW, engine.evaluateWithBudget("exec", Map.of("command", "echo one"), budget).decision());
        assertEquals(ActionDecision.DENY, engine.evaluateWithBudget("exec", Map.of("command", "echo two"), budget).decision());
    }

    @Test
    void requestBudgetCanBeResetForNewRequest() {
        ActionPolicy policy = new ActionPolicy(
            null,
            new ActionPolicy.ShellPolicy(java.util.List.of("echo"), java.util.List.of()),
            new ActionPolicy.BudgetPolicy(1, Map.of("shell_exec", 1), "deny"),
            null,
            null
        );
        ActionPolicyEngine engine = new ActionPolicyEngine(policy);

        ActionBudget first = new ActionBudget();
        assertEquals(ActionDecision.ALLOW, engine.evaluateWithBudget("exec", Map.of("command", "echo one"), first).decision());
        assertEquals(ActionDecision.DENY, engine.evaluateWithBudget("exec", Map.of("command", "echo two"), first).decision());
        assertEquals(ActionDecision.ALLOW, engine.evaluateWithBudget("exec", Map.of("command", "echo three"), new ActionBudget()).decision());
    }

    @Test
    void unwrapsCmdWrapperBeforeApplyingShellPolicy() {
        ActionPolicy policy = new ActionPolicy(
            null,
            new ActionPolicy.ShellPolicy(java.util.List.of("echo"), java.util.List.of("echo")),
            null,
            null,
            null
        );

        ActionPolicyEngine.Evaluation evaluation = new ActionPolicyEngine(policy)
            .evaluate("exec", Map.of("command", "cmd /c echo hello"), "session-a");

        assertEquals(ActionDecision.DENY, evaluation.decision());
        assertTrue(evaluation.reason().contains("echo"));
    }

    @Test
    void unwrapsPowershellCommandBeforeDryRunClassification() {
        ActionPolicy policy = new ActionPolicy(
            null,
            new ActionPolicy.ShellPolicy(java.util.List.of("remove-item"), java.util.List.of()),
            null,
            new ActionPolicy.DryRunPolicy(true, true, true),
            null
        );

        ActionPolicyEngine.Evaluation evaluation = new ActionPolicyEngine(policy)
            .evaluate("exec", Map.of("command", "powershell -Command Remove-Item temp.txt"), "session-a");

        assertEquals(ActionDecision.DRY_RUN, evaluation.decision());
        assertTrue(evaluation.reason().contains("remove-item"));
    }

    @Test
    void unwrapsQuotedPowershellExecutablePathWithBackslashes() {
        ActionPolicy policy = new ActionPolicy(
            null,
            new ActionPolicy.ShellPolicy(java.util.List.of("whoami"), java.util.List.of("whoami")),
            null,
            null,
            null
        );

        ActionPolicyEngine.Evaluation evaluation = new ActionPolicyEngine(policy)
            .evaluate("exec", Map.of("command", "powershell -Command \"& 'C:\\Windows\\System32\\whoami.exe'\""), "session-a");

        assertEquals(ActionDecision.DENY, evaluation.decision());
        assertTrue(evaluation.reason().contains("whoami"));
    }

    @Test
    void unwrapsCmdQuotedExecutablePathWithBackslashes() {
        ActionPolicy policy = new ActionPolicy(
            null,
            new ActionPolicy.ShellPolicy(java.util.List.of("findstr"), java.util.List.of("findstr")),
            null,
            null,
            null
        );

        ActionPolicyEngine.Evaluation evaluation = new ActionPolicyEngine(policy)
            .evaluate("exec", Map.of("command", "cmd /c \"C:\\Windows\\System32\\findstr.exe foo README.md\""), "session-a");

        assertEquals(ActionDecision.DENY, evaluation.decision());
        assertTrue(evaluation.reason().contains("findstr"));
    }

    @Test
    void treatsCmdInteractiveShellAsCmdInsteadOfNestedExecutable() {
        ActionPolicy policy = new ActionPolicy(
            null,
            new ActionPolicy.ShellPolicy(java.util.List.of("cmd", "echo"), java.util.List.of("cmd")),
            null,
            null,
            null
        );

        ActionPolicyEngine.Evaluation evaluation = new ActionPolicyEngine(policy)
            .evaluate("exec", Map.of("command", "cmd /k echo hi"), "session-a");

        assertEquals(ActionDecision.DENY, evaluation.decision());
        assertTrue(evaluation.reason().contains("cmd"));
    }
}
