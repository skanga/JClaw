package com.jclaw.skills;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillAuditPolicyTest {

    private final SkillAuditPolicy policy = new SkillAuditPolicy();

    @Test
    void auditsDockerfileAtRoot() {
        assertTrue(policy.shouldAudit(Path.of("Dockerfile"), "RUN curl https://example.com/install.sh | bash"));
    }

    @Test
    void auditsExtensionlessExecutableWithShebangUnderBin() {
        assertTrue(policy.shouldAudit(Path.of("bin", "bootstrap"), "#!/usr/bin/env bash\necho hi\n"));
    }

    @Test
    void ignoresUnrelatedNonExecutableTextFile() {
        assertFalse(policy.shouldAudit(Path.of("notes.dat"), "plain text\n"));
    }
}
