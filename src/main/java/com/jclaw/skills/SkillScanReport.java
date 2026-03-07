package com.jclaw.skills;

import java.nio.file.Path;
import java.util.List;

public record SkillScanReport(
    String skillName,
    Path skillPath,
    List<SkillScanFinding> findings
) {
    public SkillScanReport {
        findings = findings == null ? List.of() : List.copyOf(findings);
    }

    public boolean passed() {
        return findings.isEmpty();
    }

    public boolean hasBlockingFindings() {
        return findings.stream().anyMatch(SkillScanFinding::blocking);
    }
}
