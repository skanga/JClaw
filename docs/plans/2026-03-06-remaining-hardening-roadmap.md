# Remaining Hardening Roadmap Implementation Plan

> **For Claude:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Finish the next layer of safety and operator hardening by binding skill capabilities at runtime, strengthening shell command classification, replacing the narrow manifest parser with real schema validation, wiring structured memory into broader agent flows, and adding security-oriented audit reporting.

**Architecture:** Keep the current safety model and tighten enforcement boundaries. Skill manifests should become runtime inputs, not just install-time metadata. Shell policy should classify wrapped commands more reliably before execution. Memory capture should become part of agent behavior rather than an isolated service, and audit output should expose security-significant events in a way operators can consume quickly.

**Tech Stack:** Java 21, Maven, JUnit 5, Jackson, existing JClaw CLI/runtime/tooling classes

---

### Task 1: Enforce skill capabilities at runtime

**Files:**
- Modify: `src/main/java/com/jclaw/skills/SkillManifest.java`
- Modify: `src/main/java/com/jclaw/skills/SkillManifestLoader.java`
- Modify: `src/main/java/com/jclaw/skills/SkillsLoader.java`
- Modify: `src/main/java/com/jclaw/tools/ToolRegistry.java`
- Modify: `src/main/java/com/jclaw/agent/ContextBuilder.java`
- Create: `src/main/java/com/jclaw/skills/LoadedSkill.java`
- Create: `src/test/java/com/jclaw/skills/SkillsLoaderCapabilityTest.java`
- Modify: `src/test/java/com/jclaw/tools/ToolRegistryTest.java`

**Step 1: Write the failing test**

Add tests that prove:
- a skill with capabilities `["read_file"]` cannot cause `exec` or `write_file` tool use when loaded into runtime
- runtime can resolve a skill’s declared capabilities from its manifest
- context building exposes capability metadata in a stable way if needed for downstream checks

Example test sketch:

```java
@Test
void runtimeBlocksToolUseOutsideSkillCapabilities() {
    LoadedSkill skill = new LoadedSkill("weather", List.of("read_file"));
    ToolRegistry registry = registryBoundToSkill(skill);

    ToolResult result = registry.executeSkillScoped(
        skill,
        "exec",
        Map.of("command", "java -version"),
        ExecutionContext.none()
    );

    assertTrue(result.isError());
    assertTrue(result.forLLM().contains("capability"));
}
```

**Step 2: Run test to verify it fails**

Run:

```bash
mvn -q "-Dtest=SkillsLoaderCapabilityTest,ToolRegistryTest" test
```

Expected: FAIL because manifests are not yet used to constrain runtime tool execution.

**Step 3: Write minimal implementation**

Implement:
- a `LoadedSkill` runtime model that carries manifest data
- `SkillsLoader` returning skill metadata with capabilities
- `ToolRegistry` helper to validate `toolName` against allowed capabilities before execution

Minimal implementation target:

```java
if (!loadedSkill.allows(toolName)) {
    return ToolResult.error("Tool blocked by skill capability policy");
}
```

**Step 4: Run test to verify it passes**

Run:

```bash
mvn -q "-Dtest=SkillsLoaderCapabilityTest,ToolRegistryTest" test
```

Expected: PASS

**Step 5: Commit**

```bash
git add src/main/java/com/jclaw/skills/SkillManifest.java src/main/java/com/jclaw/skills/SkillManifestLoader.java src/main/java/com/jclaw/skills/SkillsLoader.java src/main/java/com/jclaw/tools/ToolRegistry.java src/main/java/com/jclaw/agent/ContextBuilder.java src/main/java/com/jclaw/skills/LoadedSkill.java src/test/java/com/jclaw/skills/SkillsLoaderCapabilityTest.java src/test/java/com/jclaw/tools/ToolRegistryTest.java
git commit -m "feat: enforce skill capabilities at runtime"
```

### Task 2: Strengthen shell command classification in policy

**Files:**
- Modify: `src/main/java/com/jclaw/security/ActionPolicyEngine.java`
- Modify: `src/main/java/com/jclaw/tools/ExecTool.java`
- Modify: `src/test/java/com/jclaw/security/ActionPolicyEngineTest.java`
- Modify: `src/test/java/com/jclaw/tools/ExecToolTest.java`
- Modify: `src/test/java/com/jclaw/tools/ToolRegistryTest.java`

**Step 1: Write the failing test**

Add tests that prove:
- `cmd /c dir` resolves to `dir`
- `powershell -Command "Get-ChildItem"` resolves to the first executable-like token
- quoted wrappers and nested whitespace do not break policy classification
- unsupported ambiguous forms are denied conservatively

Example test sketch:

```java
@Test
void policyExtractsUnderlyingCmdExecutable() {
    Evaluation evaluation = engine.evaluate(
        "exec",
        Map.of("command", "cmd /c dir"),
        "session-a"
    );

    assertEquals(ActionDecision.ALLOW, evaluation.decision());
}
```

**Step 2: Run test to verify it fails**

Run:

```bash
mvn -q "-Dtest=ActionPolicyEngineTest,ExecToolTest,ToolRegistryTest" test
```

Expected: FAIL for wrapper or ambiguous command forms not classified correctly.

**Step 3: Write minimal implementation**

Implement:
- explicit wrapper parsing for `cmd`, `powershell`, `pwsh`
- conservative fallback for forms that cannot be safely classified
- keep `ExecTool` focused on structural safety and execution only

Minimal implementation target:

```java
String executable = commandClassifier.classify(command);
if (executable == null) {
    return new Evaluation(ActionDecision.DENY, "Command blocked by policy: unclassified command");
}
```

**Step 4: Run test to verify it passes**

Run:

```bash
mvn -q "-Dtest=ActionPolicyEngineTest,ExecToolTest,ToolRegistryTest" test
```

Expected: PASS

**Step 5: Commit**

```bash
git add src/main/java/com/jclaw/security/ActionPolicyEngine.java src/main/java/com/jclaw/tools/ExecTool.java src/test/java/com/jclaw/security/ActionPolicyEngineTest.java src/test/java/com/jclaw/tools/ExecToolTest.java src/test/java/com/jclaw/tools/ToolRegistryTest.java
git commit -m "feat: strengthen shell command classification"
```

### Task 3: Replace narrow manifest parsing with explicit schema validation

**Files:**
- Modify: `src/main/java/com/jclaw/skills/SkillManifestLoader.java`
- Modify: `src/main/java/com/jclaw/skills/SkillInstaller.java`
- Modify: `src/main/java/com/jclaw/skills/SkillSecurityScanner.java`
- Modify: `src/test/java/com/jclaw/skills/SkillManifestLoaderTest.java`
- Modify: `src/test/java/com/jclaw/skills/SkillInstallerTest.java`
- Modify: `docs/SKILLS_AND_INSTALLATION.md`
- Modify: `README.md`

**Step 1: Write the failing test**

Add tests that prove:
- malformed YAML/JSON returns specific schema errors
- unknown required-field omissions fail with stable messages
- duplicate capabilities and invalid `risk_level` values are rejected

Example test sketch:

```java
@Test
void invalidRiskLevelFailsValidation() {
    IOException error = assertThrows(IOException.class, () -> loader.load("manifest.json", """
        {"name":"weather","version":1,"entrypoint":"SKILL.md","capabilities":["read_file"],"risk_level":"wild"}
    """));

    assertTrue(error.getMessage().contains("risk_level"));
}
```

**Step 2: Run test to verify it fails**

Run:

```bash
mvn -q "-Dtest=SkillManifestLoaderTest,SkillInstallerTest" test
```

Expected: FAIL because current validation is structural and narrow, not schema-level.

**Step 3: Write minimal implementation**

Implement:
- explicit field validation for name/version/entrypoint/capabilities/risk_level
- stable error messages
- dedupe and normalize capability values

Minimal implementation target:

```java
if (!VALID_RISK_LEVELS.contains(manifest.riskLevel())) {
    throw new IOException("invalid manifest risk_level");
}
```

**Step 4: Run test to verify it passes**

Run:

```bash
mvn -q "-Dtest=SkillManifestLoaderTest,SkillInstallerTest" test
```

Expected: PASS

**Step 5: Commit**

```bash
git add src/main/java/com/jclaw/skills/SkillManifestLoader.java src/main/java/com/jclaw/skills/SkillInstaller.java src/main/java/com/jclaw/skills/SkillSecurityScanner.java src/test/java/com/jclaw/skills/SkillManifestLoaderTest.java src/test/java/com/jclaw/skills/SkillInstallerTest.java docs/SKILLS_AND_INSTALLATION.md README.md
git commit -m "feat: add explicit skill manifest schema validation"
```

### Task 4: Wire structured memory capture into broader agent flows

**Files:**
- Modify: `src/main/java/com/jclaw/agent/AgentLoop.java`
- Modify: `src/main/java/com/jclaw/agent/MemoryCaptureService.java`
- Modify: `src/main/java/com/jclaw/agent/MemoryStore.java`
- Modify: `src/test/java/com/jclaw/agent/MemoryCaptureServiceTest.java`
- Create: `src/test/java/com/jclaw/agent/AgentLoopMemoryCaptureTest.java`
- Modify: `src/test/java/com/jclaw/agent/ContextBuilderMemoryTest.java`

**Step 1: Write the failing test**

Add tests that prove:
- agent responses or tool outcomes can intentionally write structured memory through a narrow API
- duplicate captures are ignored
- high-salience captures become visible in subsequent context

Example test sketch:

```java
@Test
void agentLoopCanCaptureStructuredMemory() {
    AgentLoop loop = createLoopWithMemoryCapture(tempDir);

    loop.captureMemory("preferences", "User prefers terse answers", 9);

    String context = new MemoryStore(tempDir.toString()).getMemoryContext();
    assertTrue(context.contains("User prefers terse answers"));
}
```

**Step 2: Run test to verify it fails**

Run:

```bash
mvn -q "-Dtest=MemoryCaptureServiceTest,AgentLoopMemoryCaptureTest,ContextBuilderMemoryTest" test
```

Expected: FAIL because capture is not yet wired through broader agent paths.

**Step 3: Write minimal implementation**

Implement:
- a narrow `AgentLoop` memory capture hook
- explicit call sites only, not broad autonomous extraction
- idempotent behavior through `MemoryCaptureService`

Minimal implementation target:

```java
public void captureMemory(String category, String summary, int salience) {
    memoryCaptureService.capture(category, summary, salience);
}
```

**Step 4: Run test to verify it passes**

Run:

```bash
mvn -q "-Dtest=MemoryCaptureServiceTest,AgentLoopMemoryCaptureTest,ContextBuilderMemoryTest" test
```

Expected: PASS

**Step 5: Commit**

```bash
git add src/main/java/com/jclaw/agent/AgentLoop.java src/main/java/com/jclaw/agent/MemoryCaptureService.java src/main/java/com/jclaw/agent/MemoryStore.java src/test/java/com/jclaw/agent/MemoryCaptureServiceTest.java src/test/java/com/jclaw/agent/AgentLoopMemoryCaptureTest.java src/test/java/com/jclaw/agent/ContextBuilderMemoryTest.java
git commit -m "feat: wire structured memory capture into agent flow"
```

### Task 5: Add operator-facing audit reporting

**Files:**
- Modify: `src/main/java/com/jclaw/cli/AuditCommand.java`
- Modify: `src/main/java/com/jclaw/util/AuditVerifier.java`
- Create: `src/test/java/com/jclaw/cli/AuditReportCommandTest.java`
- Modify: `src/test/java/com/jclaw/cli/AuditCommandTest.java`
- Modify: `src/test/java/com/jclaw/util/AuditVerifierTest.java`
- Modify: `README.md`

**Step 1: Write the failing test**

Add tests that prove:
- operator can request a summary grouped by `event_type`
- output includes counts for `policy_denied`, `dry_run`, `tool_error`, and `tool_missing`
- verify/report paths stay stable for empty logs and tampered logs

Example test sketch:

```java
@Test
void auditReportSummarizesEventTypes() {
    String output = AuditCommand.formatReport(sampleResult, sampleCounts);

    assertTrue(output.contains("policy_denied: 3"));
    assertTrue(output.contains("dry_run: 2"));
}
```

**Step 2: Run test to verify it fails**

Run:

```bash
mvn -q "-Dtest=AuditCommandTest,AuditReportCommandTest,AuditVerifierTest" test
```

Expected: FAIL because current audit CLI only exposes verification summary, not grouped event reporting.

**Step 3: Write minimal implementation**

Implement:
- `audit report` CLI subcommand
- grouped event counts in verifier or a small reporting helper
- stable formatting for machine-readable operator review

Minimal implementation target:

```java
Map<String, Long> counts = reporter.countByEventType(path);
System.out.println("policy_denied: " + counts.getOrDefault("policy_denied", 0L));
```

**Step 4: Run test to verify it passes**

Run:

```bash
mvn -q "-Dtest=AuditCommandTest,AuditReportCommandTest,AuditVerifierTest" test
```

Expected: PASS

**Step 5: Commit**

```bash
git add src/main/java/com/jclaw/cli/AuditCommand.java src/main/java/com/jclaw/util/AuditVerifier.java src/test/java/com/jclaw/cli/AuditCommandTest.java src/test/java/com/jclaw/cli/AuditReportCommandTest.java src/test/java/com/jclaw/util/AuditVerifierTest.java README.md
git commit -m "feat: add operator audit reporting"
```

### Task 6: Final verification and docs sync

**Files:**
- Modify: `README.md`
- Modify: `docs/SKILLS_AND_INSTALLATION.md`
- Modify: `docs/plans/2026-03-06-remaining-hardening-roadmap.md`

**Step 1: Run targeted verification**

Run:

```bash
mvn -q "-Dtest=SkillsLoaderCapabilityTest,ToolRegistryTest,ActionPolicyEngineTest,ExecToolTest,SkillManifestLoaderTest,SkillInstallerTest,MemoryCaptureServiceTest,AgentLoopMemoryCaptureTest,ContextBuilderMemoryTest,AuditCommandTest,AuditReportCommandTest,AuditVerifierTest" test
```

Expected: PASS

**Step 2: Run full suite**

Run:

```bash
mvn -q test
```

Expected: PASS

**Step 3: Update docs**

Document:
- runtime skill capability enforcement
- stronger policy command classification
- manifest schema guarantees
- memory capture hook usage
- `audit report` usage and output

**Step 4: Commit**

```bash
git add README.md docs/SKILLS_AND_INSTALLATION.md docs/plans/2026-03-06-remaining-hardening-roadmap.md
git commit -m "docs: finalize remaining hardening roadmap"
```
