package com.jclaw.runtime;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionContextTest {

    @Test
    void testParentCancellationPropagatesToChild() {
        ExecutionContext parent = ExecutionContext.cancellable();
        ExecutionContext child = parent.child();

        parent.cancel("test shutdown");

        CancellationException error = assertThrows(CancellationException.class, child::throwIfCancelled);
        assertTrue(error.getMessage().contains("test shutdown"));
    }

    @Test
    void testDeadlineCancellation() throws Exception {
        ExecutionContext context = ExecutionContext.withTimeout(Duration.ofMillis(10));
        Thread.sleep(25);

        CancellationException error = assertThrows(CancellationException.class, context::throwIfCancelled);
        assertTrue(error.getMessage().toLowerCase().contains("deadline"));
    }
}
