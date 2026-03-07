package com.jclaw.agent;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActiveSkillScopeTest {

    @Test
    void storesSkillNameAndCapabilities() {
        ActiveSkillScope scope = new ActiveSkillScope("weather", Set.of("read", "network"));

        assertEquals("weather", scope.skillName());
        assertEquals(Set.of("read", "network"), scope.capabilities());
        assertFalse(scope.consumed());
    }

    @Test
    void canBeConsumedAfterUse() {
        ActiveSkillScope scope = new ActiveSkillScope("ops", Set.of("shell"));

        ActiveSkillScope consumed = scope.consume();

        assertFalse(scope.consumed());
        assertTrue(consumed.consumed());
        assertEquals("ops", consumed.skillName());
        assertEquals(Set.of("shell"), consumed.capabilities());
    }
}
