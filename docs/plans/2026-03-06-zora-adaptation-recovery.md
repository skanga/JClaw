# Zora Adaptation Recovery Implementation Plan

> **For Claude:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Reconstruct the Zora-inspired hardening work that is missing from `main` after the deleted worktree, then verify the rebuilt implementation landed in the actual branch state.

**Architecture:** Treat the current `main` branch as the source of truth and re-apply the missing hardening slices directly there in small, testable increments. Rebuild the original safety core first: skill hardening, external policy enforcement, tamper-evident audit, structured memory, and test-only quieting. Only after that should the remaining hardening roadmap be resumed.

**Tech Stack:** Java 21, Maven, Jackson, OkHttp, JUnit, existing JClaw CLI/runtime/tooling classes

---

## Recovery premise

The current `main` branch is missing the expected hardening implementation. At minimum, these artifacts are absent or unchanged:

- `src/main/java/com/jclaw/security/ActionPolicyEngine.java`
- `src/main/java/com/jclaw/skills/SkillManifestLoader.java`
- `src/main/java/com/jclaw/agent/MemoryCaptureService.java`
- `src/main/java/com/jclaw/util/AuditVerifier.java`
- `src/test/resources/simplelogger.properties`
- `src/main/java/com/jclaw/tools/ExecTool.java` still uses the legacy internal allowlist
- `src/main/java/com/jclaw/skills/SkillInstaller.java` still downloads raw `SKILL.md`
- `src/main/java/com/jclaw/cli/CommandHandler.java` still lacks policy bootstrap and test-quiet behavior
- `src/main/java/com/jclaw/agent/MemoryStore.java` still lacks structured memory integration

This plan rebuilds those missing pieces instead of assuming any prior work survived merge.

## Guardrails

1. Work from a fresh isolated branch or worktree before any reconstruction.
2. After every task, verify both the targeted tests and the expected files exist on disk in the active branch.
3. Before any merge, re-run `mvn -q test` on the branch that will actually be merged.
4. Before deleting any worktree, confirm the new files are present in `main`, not only in the worktree path.

---

### Task 1: Recreate skill hardening and `skills audit`

**Files:**
- Create: `src/main/java/com/jclaw/skills/SkillSecurityScanner.java`
- Create: `src/main/java/com/jclaw/skills/SkillScanFinding.java`
- Create: `src/main/java/com/jclaw/skills/SkillScanReport.java`
- Create: `src/test/java/com/jclaw/skills/SkillSecurityScannerTest.java`
- Modify: `src/main/java/com/jclaw/skills/SkillInstaller.java`
- Modify: `src/main/java/com/jclaw/cli/SkillsCommand.java`
- Modify: `src/test/java/com/jclaw/skills/SkillInstallerTest.java`
- Modify: `src/test/java/com/jclaw/cli/SkillsCommandTest.java`
- Modify: `README.md`
- Modify: `docs/SKILLS_AND_INSTALLATION.md`

**Step 1: Write the failing tests**

Add test coverage for:

- dangerous shell snippets in `SKILL.md`
- remote bootstrap patterns such as `curl | bash`
- install blocked on high-severity findings
- `skills audit` reporting flagged installed skills

**Step 2: Run the targeted tests**

Run:

```bash
mvn -q "-Dtest=SkillSecurityScannerTest,SkillInstallerTest,SkillsCommandTest" test
```

Expected: FAIL because the scanner and audit command behavior do not exist yet.

**Step 3: Implement minimal scanner and audit wiring**

Implement:

- a heuristic Markdown-oriented skill scanner
- install-time blocking on high-severity findings
- `skills audit` for installed skills

**Step 4: Re-run the targeted tests**

Run:

```bash
mvn -q "-Dtest=SkillSecurityScannerTest,SkillInstallerTest,SkillsCommandTest" test
```

Expected: PASS

**Step 5: Verify reconstructed artifacts exist**

Confirm these files now exist in the active branch:

- `src/main/java/com/jclaw/skills/SkillSecurityScanner.java`
- `src/main/java/com/jclaw/skills/SkillScanFinding.java`
- `src/main/java/com/jclaw/skills/SkillScanReport.java`

---

### Task 2: Recreate external policy models and loading

**Files:**
- Create: `src/main/java/com/jclaw/security/ActionPolicy.java`
- Create: `src/main/java/com/jclaw/security/ActionPolicyLoader.java`
- Create: `src/main/java/com/jclaw/security/ActionDecision.java`
- Create: `src/main/java/com/jclaw/security/ActionType.java`
- Create: `src/test/java/com/jclaw/security/ActionPolicyLoaderTest.java`
- Modify: `src/main/java/com/jclaw/config/ConfigLoader.java`
- Modify: `src/main/java/com/jclaw/cli/CommandHandler.java`
- Modify: `src/main/java/com/jclaw/agent/AgentLoop.java`
- Modify: `src/test/java/com/jclaw/config/ConfigLoaderTest.java`
- Modify: `src/test/java/com/jclaw/cli/CommandHandlerTest.java`
- Modify: `README.md`

**Step 1: Write the failing tests**

Cover:

- global policy load
- workspace override load
- invalid JSON failure
- onboarding writes a default policy file

**Step 2: Run the targeted tests**

Run:

```bash
mvn -q "-Dtest=ActionPolicyLoaderTest,ConfigLoaderTest,CommandHandlerTest" test
```

Expected: FAIL because policy types and bootstrap behavior are missing.

**Step 3: Implement policy records and loader**

Implement:

- immutable policy models
- merge of global plus workspace override policy
- onboarding bootstrap to create default `policy.json`
- passive `AgentLoop` loading for later enforcement

**Step 4: Re-run the targeted tests**

Run:

```bash
mvn -q "-Dtest=ActionPolicyLoaderTest,ConfigLoaderTest,CommandHandlerTest" test
```

Expected: PASS

**Step 5: Verify reconstructed artifacts exist**

Confirm:

- `src/main/java/com/jclaw/security/ActionPolicy.java`
- `src/main/java/com/jclaw/security/ActionPolicyLoader.java`

---

### Task 3: Recreate policy enforcement, dry-run, and budgets

**Files:**
- Create: `src/main/java/com/jclaw/security/ActionPolicyEngine.java`
- Create: `src/test/java/com/jclaw/security/ActionPolicyEngineTest.java`
- Modify: `src/main/java/com/jclaw/tools/ToolRegistry.java`
- Modify: `src/main/java/com/jclaw/tools/ExecTool.java`
- Modify: `src/main/java/com/jclaw/agent/AgentLoop.java`
- Modify: `src/test/java/com/jclaw/tools/ToolRegistryTest.java`
- Modify: `src/test/java/com/jclaw/tools/ExecToolTest.java`
- Modify: `src/test/java/com/jclaw/agent/AgentLoopToolExecutionTest.java`

**Step 1: Write the failing tests**

Cover:

- policy deny on shell command
- dry-run returning synthetic success without execution
- action budget exhaustion
- `exec` obeying external policy rather than only internal allowlists

**Step 2: Run the targeted tests**

Run:

```bash
mvn -q "-Dtest=ActionPolicyEngineTest,ToolRegistryTest,ExecToolTest,AgentLoopToolExecutionTest" test
```

Expected: FAIL because enforcement does not exist.

**Step 3: Implement enforcement**

Implement:

- `ActionPolicyEngine`
- `ToolRegistry` evaluation before execution
- `AgentLoop` execution through `ToolRegistry`
- `ExecTool` reduced to structural safety plus execution, with policy as the primary command authority

**Step 4: Re-run the targeted tests**

Run:

```bash
mvn -q "-Dtest=ActionPolicyEngineTest,ToolRegistryTest,ExecToolTest,AgentLoopToolExecutionTest" test
```

Expected: PASS

**Step 5: Verify reconstructed artifact exists**

Confirm:

- `src/main/java/com/jclaw/security/ActionPolicyEngine.java`

---

### Task 4: Recreate hash-chained audit and `audit verify`

**Files:**
- Create: `src/main/java/com/jclaw/util/AuditVerifier.java`
- Create: `src/main/java/com/jclaw/cli/AuditCommand.java`
- Create: `src/test/java/com/jclaw/util/AuditVerifierTest.java`
- Modify: `src/main/java/com/jclaw/util/AuditRecord.java`
- Modify: `src/main/java/com/jclaw/util/AuditLogger.java`
- Modify: `src/main/java/com/jclaw/tools/ToolRegistry.java`
- Modify: `src/main/java/com/jclaw/agent/AgentLoop.java`
- Modify: `src/main/java/com/jclaw/Main.java`
- Modify: `src/test/java/com/jclaw/util/AuditLoggerTest.java`
- Modify: `README.md`

**Step 1: Write the failing tests**

Cover:

- chained-hash append behavior
- tamper detection
- verifier reporting broken chains
- CLI exposure of `audit verify`

**Step 2: Run the targeted tests**

Run:

```bash
mvn -q "-Dtest=AuditLoggerTest,AuditVerifierTest" test
```

Expected: FAIL because verifier support and audit chain fields are missing.

**Step 3: Implement audit chain**

Implement:

- `entry_id`, `previous_hash`, and `hash`
- `AuditVerifier`
- `audit verify` command wiring
- audit emission for normal execution, denials, dry-runs, and missing-tool outcomes

**Step 4: Re-run the targeted tests**

Run:

```bash
mvn -q "-Dtest=AuditLoggerTest,AuditVerifierTest" test
```

Expected: PASS

**Step 5: Verify reconstructed artifacts exist**

Confirm:

- `src/main/java/com/jclaw/util/AuditVerifier.java`
- `src/main/java/com/jclaw/cli/AuditCommand.java`

---

### Task 5: Recreate structured memory tiers

**Files:**
- Create: `src/main/java/com/jclaw/agent/StructuredMemoryItem.java`
- Create: `src/main/java/com/jclaw/agent/StructuredMemoryStore.java`
- Create: `src/main/java/com/jclaw/agent/MemoryCaptureService.java`
- Create: `src/test/java/com/jclaw/agent/StructuredMemoryStoreTest.java`
- Create: `src/test/java/com/jclaw/agent/MemoryCaptureServiceTest.java`
- Modify: `src/main/java/com/jclaw/agent/MemoryStore.java`
- Modify: `src/test/java/com/jclaw/agent/MemoryStoreParityTest.java`
- Modify: `src/test/java/com/jclaw/agent/ContextBuilderMemoryTest.java`
- Modify: `README.md`

**Step 1: Write the failing tests**

Cover:

- structured item persistence
- category summaries
- salience/relevance ranking
- `MemoryStore` context including structured memory alongside legacy memory

**Step 2: Run the targeted tests**

Run:

```bash
mvn -q "-Dtest=StructuredMemoryStoreTest,MemoryCaptureServiceTest,MemoryStoreParityTest,ContextBuilderMemoryTest" test
```

Expected: FAIL because structured memory types and capture flow are missing.

**Step 3: Implement structured memory**

Implement:

- `memory/items/*.json`
- category summary files
- salience-aware retrieval
- `MemoryCaptureService`
- `MemoryStore` aggregation of legacy and structured memory

**Step 4: Re-run the targeted tests**

Run:

```bash
mvn -q "-Dtest=StructuredMemoryStoreTest,MemoryCaptureServiceTest,MemoryStoreParityTest,ContextBuilderMemoryTest" test
```

Expected: PASS

**Step 5: Verify reconstructed artifacts exist**

Confirm:

- `src/main/java/com/jclaw/agent/MemoryCaptureService.java`
- `src/main/java/com/jclaw/agent/StructuredMemoryStore.java`

---

### Task 6: Recreate test-only quieting of auth prompts and runtime log noise

**Files:**
- Create: `src/test/resources/simplelogger.properties`
- Create: `src/test/java/com/jclaw/auth/OpenAIOAuthServiceTest.java`
- Modify: `pom.xml`
- Modify: `src/main/java/com/jclaw/cli/CommandHandler.java`
- Modify: `src/main/java/com/jclaw/auth/OpenAIOAuthService.java`
- Modify: `src/test/java/com/jclaw/cli/CommandHandlerTest.java`

**Step 1: Write the failing tests**

Cover:

- onboarding prompt suppression under test quiet mode
- device-code prompt suppression under test quiet mode

**Step 2: Run the targeted tests**

Run:

```bash
mvn -q "-Dtest=CommandHandlerTest,OpenAIOAuthServiceTest" test
```

Expected: FAIL because quiet-mode controls are missing.

**Step 3: Implement test-only quieting**

Implement:

- a test quiet flag read by prompt emitters
- surefire stdout/stderr redirection to report files
- test logger disabled through `src/test/resources/simplelogger.properties`

**Step 4: Re-run the targeted tests**

Run:

```bash
mvn -q "-Dtest=CommandHandlerTest,OpenAIOAuthServiceTest" test
```

Expected: PASS

**Step 5: Verify reconstructed artifact exists**

Confirm:

- `src/test/resources/simplelogger.properties`

---

### Task 7: Run reconstruction verification on the rebuilt branch

**Files:**
- Verify only

**Step 1: Run the aggregate targeted suite**

Run:

```bash
mvn -q "-Dtest=SkillSecurityScannerTest,SkillInstallerTest,SkillsCommandTest,ActionPolicyLoaderTest,ConfigLoaderTest,CommandHandlerTest,ActionPolicyEngineTest,ToolRegistryTest,ExecToolTest,AgentLoopToolExecutionTest,AuditLoggerTest,AuditVerifierTest,StructuredMemoryStoreTest,MemoryCaptureServiceTest,MemoryStoreParityTest,ContextBuilderMemoryTest,OpenAIOAuthServiceTest" test
```

Expected: PASS

**Step 2: Run the full suite**

Run:

```bash
mvn -q test
```

Expected: PASS

**Step 3: Perform a file-presence sanity check**

Confirm all of these exist on the branch that will be merged:

- `src/main/java/com/jclaw/security/ActionPolicyEngine.java`
- `src/main/java/com/jclaw/skills/SkillManifestLoader.java`
- `src/main/java/com/jclaw/agent/MemoryCaptureService.java`
- `src/main/java/com/jclaw/util/AuditVerifier.java`
- `src/test/resources/simplelogger.properties`
- `docs/plans/2026-03-06-zora-adaptation-recovery.md`

**Step 4: Review before merge**

Use code review to confirm:

- policy is actually authoritative for `exec`
- remote skill install requires manifest plus scan
- `audit verify` is reachable from CLI
- structured memory is visible in runtime context
- test suite remains quiet in console output

---

### Task 8: Merge-safety checklist

**Files:**
- Verify only

**Step 1: Merge only from the branch that passed Task 7**

**Step 2: After merge, re-run on `main`**

Run:

```bash
mvn -q test
```

Expected: PASS

**Step 3: After merge, confirm file presence on `main`**

Confirm again on `main`:

- `src/main/java/com/jclaw/security/ActionPolicyEngine.java`
- `src/main/java/com/jclaw/skills/SkillManifestLoader.java`
- `src/main/java/com/jclaw/agent/MemoryCaptureService.java`
- `src/main/java/com/jclaw/util/AuditVerifier.java`
- `src/test/resources/simplelogger.properties`

**Step 4: Only then clean up branch/worktree**

Do not delete the branch or worktree until both the `main` test pass and the `main` file-presence check are complete.
