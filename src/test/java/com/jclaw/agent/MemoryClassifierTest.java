package com.jclaw.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MemoryClassifierTest {

    @Test
    void classifiesExplicitRememberAsDurable() {
        MemoryCaptureDecision decision = new MemoryClassifier().classify(
            "Remember that I prefer concise responses.",
            "Noted."
        );

        assertEquals("durable", decision.tier());
        assertEquals("preferences", decision.category());
        assertEquals("explicit", decision.captureMode());
    }

    @Test
    void classifiesIdentityAsDurable() {
        MemoryCaptureDecision decision = new MemoryClassifier().classify(
            "My name is Sam.",
            "Understood."
        );

        assertEquals("durable", decision.tier());
        assertEquals("identity", decision.category());
        assertEquals("explicit", decision.captureMode());
    }

    @Test
    void classifiesProjectHabitAsCandidate() {
        MemoryCaptureDecision decision = new MemoryClassifier().classify(
            "We usually put gateway docs under docs/gateway.",
            "I will keep that in mind."
        );

        assertEquals("candidate", decision.tier());
        assertEquals("project", decision.category());
        assertEquals("inferred", decision.captureMode());
    }

    @Test
    void ignoresTransientInstruction() {
        MemoryCaptureDecision decision = new MemoryClassifier().classify(
            "Use git status before making changes.",
            "I will."
        );

        assertEquals("ignore", decision.tier());
        assertEquals("transient_instruction", decision.reason());
    }
}
