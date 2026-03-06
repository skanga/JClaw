package com.jclaw.agent.context;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ContextFilterTest {

    private static final ContextPart SYSTEM_PART  = new SystemIdentityPart("identity");
    private static final ContextPart SKILLS_PART  = new SkillsPart("skills");        // trust=0.9
    private static final ContextPart MEMORY_PART  = new MemoryPart("combined", "mem", 0.7);
    private static final ContextPart WEB_PART     = new ToolResultPart("web_fetch", "c1", "result", 0.5);
    private static final ContextPart EXEC_PART    = new ToolResultPart("exec", "c2", "output", 0.6);

    // --- Permissive policy ---

    @Test
    void permissivePolicy_acceptsAll() {
        var filter = new ContextFilter(TrustPolicy.permissive());
        var parts = List.of(SYSTEM_PART, SKILLS_PART, MEMORY_PART, WEB_PART, EXEC_PART);
        assertEquals(5, filter.filter(parts).size());
    }

    @Test
    void nullPolicy_fallsBackToPermissive() {
        var filter = new ContextFilter(null);
        var parts = List.of(SYSTEM_PART, WEB_PART);
        assertEquals(2, filter.filter(parts).size());
    }

    @Test
    void emptyList_returnsEmptyList() {
        var filter = new ContextFilter(TrustPolicy.permissive());
        assertEquals(0, filter.filter(List.of()).size());
    }

    @Test
    void nullList_returnsEmptyList() {
        var filter = new ContextFilter(TrustPolicy.permissive());
        assertEquals(0, filter.filter(null).size());
    }

    // --- Trust threshold ---

    @Test
    void threshold_excludesPartsBelow() {
        var policy = new TrustPolicy(0.8, Map.of(), Map.of(), 0.85, 0.7, Set.of(), Set.of());
        var filter = new ContextFilter(policy);

        // system=1.0 ✅, skills=0.9 ✅, memory=0.7 ❌ (below 0.8), web_fetch=0.5 ❌
        var accepted = filter.filter(List.of(SYSTEM_PART, SKILLS_PART, MEMORY_PART, WEB_PART));
        assertEquals(2, accepted.size());
        assertTrue(accepted.contains(SYSTEM_PART));
        assertTrue(accepted.contains(SKILLS_PART));
    }

    @Test
    void threshold_acceptsPartsAtOrAbove() {
        var policy = new TrustPolicy(0.5, Map.of(), Map.of(), 0.85, 0.7, Set.of(), Set.of());
        var filter = new ContextFilter(policy);

        // web_fetch=0.5 is exactly at threshold — accepted
        var accepted = filter.filter(List.of(WEB_PART));
        assertEquals(1, accepted.size());
    }

    // --- Required categories bypass threshold ---

    @Test
    void requiredCategory_bypassesTrustThreshold() {
        var policy = new TrustPolicy(
                0.95,
                Map.of(), Map.of(), 0.85, 0.7,
                Set.of(),
                Set.of("system", "tool_result")  // both bypass threshold
        );
        var filter = new ContextFilter(policy);

        // system trust=1.0 ✅ (required + above), skills trust=0.9 ❌ (not required, below 0.95)
        // web trust=0.5 ✅ (required category bypasses threshold)
        var accepted = filter.filter(List.of(SYSTEM_PART, SKILLS_PART, WEB_PART));
        assertEquals(2, accepted.size());
        assertTrue(accepted.contains(SYSTEM_PART));
        assertTrue(accepted.contains(WEB_PART));
        assertFalse(accepted.contains(SKILLS_PART));
    }

    // --- Provenance exclusion ---

    @Test
    void provenanceExclusion_blocksMatchingPrefix() {
        var policy = new TrustPolicy(
                0.0, Map.of(), Map.of(), 0.85, 0.7,
                Set.of("tool_result:web_fetch"),
                Set.of()
        );
        var filter = new ContextFilter(policy);

        // web_fetch excluded by provenance, exec passes through (different name)
        var accepted = filter.filter(List.of(WEB_PART, EXEC_PART, SYSTEM_PART));
        assertEquals(2, accepted.size());
        assertFalse(accepted.contains(WEB_PART));
        assertTrue(accepted.contains(EXEC_PART));
        assertTrue(accepted.contains(SYSTEM_PART));
    }

    @Test
    void provenanceExclusion_matchesPrefixNotExact() {
        // "tool_result:" prefix blocks all tool results
        var policy = new TrustPolicy(
                0.0, Map.of(), Map.of(), 0.85, 0.7,
                Set.of("tool_result:"),
                Set.of()
        );
        var filter = new ContextFilter(policy);

        var accepted = filter.filter(List.of(WEB_PART, EXEC_PART, SYSTEM_PART));
        assertEquals(1, accepted.size());
        assertTrue(accepted.contains(SYSTEM_PART));
    }

    @Test
    void provenanceExclusion_overridesRequiredCategory() {
        // tool_result is in requiredCategories AND excluded by provenance — exclusion wins
        var policy = new TrustPolicy(
                0.95,
                Map.of(), Map.of(), 0.85, 0.7,
                Set.of("tool_result:web_fetch"),
                Set.of("tool_result")
        );
        var filter = new ContextFilter(policy);

        var accepted = filter.filter(List.of(WEB_PART, SYSTEM_PART));
        // web_fetch blocked by provenance even though tool_result is required
        assertEquals(1, accepted.size());
        assertTrue(accepted.contains(SYSTEM_PART));
    }

    // --- Order preservation ---

    @Test
    void filter_preservesOrder() {
        var policy = new TrustPolicy(0.0, Map.of(), Map.of(), 0.85, 0.7, Set.of(), Set.of());
        var filter = new ContextFilter(policy);
        var parts = List.of(SYSTEM_PART, SKILLS_PART, MEMORY_PART, WEB_PART, EXEC_PART);
        var accepted = filter.filter(parts);
        assertEquals(List.of(SYSTEM_PART, SKILLS_PART, MEMORY_PART, WEB_PART, EXEC_PART), accepted);
    }
}
