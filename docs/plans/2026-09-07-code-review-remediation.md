# Code review remediation plan

Date: 2026-09-07\
Status: Implemented; Windows verification complete; remote Linux/OWASP verification pending\
Baseline commit: `a71be0f`\
Scope: All 12 findings from the repository review, plus its failing date-dependent test.

## Implementation record

All reviewed defects have production fixes and permanent regression coverage. No bulk migration or live workspace modification was performed.

| Work | Implementation / permanent verification |
|---|---|
| T0 | Clock-aware memory command dispatch and capture service; fixed-date and exact-expiry tests |
| T1 | Shared `SkillPaths` identifier/canonical-root validation; unsafe lookup/removal and link regressions |
| T2 | Actual `transcribe_audio` capability mapping; built-in registry coverage test |
| T3 | Presence-aware raw JSON policy overlay merge; partial/invalid override tests |
| T4 | Tool filesystem-target contract, canonical policy evaluation, explicit skill read roots; real-I/O denial tests |
| T5 | Request-owned `ActionBudget` propagated through immutable execution contexts; concurrent/shared-child tests |
| T6 | Shared skill transitions and inherited ceilings in main/synchronous/asynchronous loops |
| T7 | Policy-aware cron admission and registry-based firing; persisted scope and firing-audit tests |
| T8 | Hashed session filenames and exact-owner legacy fallback; restart/migration/clear isolation tests |
| T9 | Snapshot/prefix-checked atomic summary commits; latch-controlled append/clear regressions |
| T10 | Framed full-content memory hashes, exact legacy matching, coordinated captures and atomic JSON writes |
| T11 | Independently rooted audit segments, UTF-8 rotation size, failure-safe chain continuation |
| T12 | Cross-boundary regression suites, Windows CI job, existing Linux verification job, upgrade/recovery docs |

Initial RED evidence: 11 expected failures in `target/remediation-red.log`; both summary races in `target/remediation-summary-red.log`; four cron execution/audit failures in `target/remediation-cron-red.log`. Additional filesystem/skill and memory identity edge failures were reproduced before their fixes.

Permanent suites: `ReviewBoundaryRegressionTest`, `ReviewAuthorizationEdgeTest`, `ReviewCompatibilityRegressionTest`, `ReviewDelegationRegressionTest`, `ReviewCronRegressionTest`, `ReviewSummaryRegressionTest`, and `ReviewMemoryRegressionTest`, plus updated existing tests.

Compatibility decisions implemented: ambiguous legacy session arrays require explicit offline recovery; full-key legacy objects remain readable; old memory IDs are retained for exact matches; audit verification is per retained segment. See `docs/HARDENING_UPGRADE.md`. Runtime policy reload remains restart-based. Explicitly configured skill roots are additional read roots for `use_skill` only, with denies still taking precedence.

Linux/remote CI, live providers/channels, and network-dependent OWASP scanning are not locally verified. These remain release checks, not claimed successes.

Final Windows verification (2026-09-07):
- `mvn -o "-Djacoco.append=false" test`: **966 tests, 964 passed, 0 failures/errors, 2 skipped**. The skips are the existing Unix command/deadline cases in `ExecToolTest`, disabled on Windows.
- `mvn -o -DskipTests package`: passed; artifact `target/JClaw-0.0.1.jar`.
- Packaged `version` smoke with an isolated `user.home`: exit 0, clean output `jclaw 0.0.1`.
- `git diff --check`: passed.
- Logs: `target/remediation-final-test.log`, `target/remediation-package.log`, `target/remediation-smoke.log`.

The packaged smoke additionally uncovered a pre-existing malformed production Logback redaction regex hidden by the test logging configuration. A failing `ProductionLoggingPatternTest` reproduced it; corrected option escaping/replacement syntax now compiles and redacts message/exception fixtures in both production encoders. The final suite and packaged smoke above include this fix.

## Goal and completion criteria

Make the reviewed authorization boundaries and persistence behavior reliable without rewriting the runtime or adding dependencies.

Done when:
- Every finding below has a permanent regression test that fails for the reported behavior before its fix and passes afterward.
- Direct, delegated, and scheduled tool execution use consistent policy, capability, budget, and audit handling.
- Session isolation and summarization retain all data not explicitly covered by a committed summary.
- Existing session and memory data have tested, non-destructive compatibility paths.
- Normal audit rotation verifies successfully, while actual corruption still fails.
- The full test suite is green, expiry tests are clock-independent, and Windows/Linux boundary tests run in CI.
- Updated documentation accurately describes the guarantees and limitations.

## Baseline and constraints

The review ran `mvn -o test`: 928 tests, 925 passing, 1 failing, 2 skipped. The failure was `MemoryCommandTest.runCandidatesListsStoredCandidates`, whose fixture expired on 2026-03-20.

Local reproduction sources are currently under `target/review/`:
- `ReviewProbe.java`: filesystem deny, partial policy merge, session collision, memory collision, skill traversal, transcription capability, audit rotation.
- `SubagentReviewProbe.java`: ignored skill scope and budgets persisting across requests.
- `SummaryReviewProbe.java`: concurrent appends lost during summarization.

These are disposable evidence, not permanent tests. Port the behaviors into JUnit tests under `src/test/java`; do not make the suite depend on `target/` artifacts. Cron bypass and unsafe uninstall need permanent reproductions first.

Constraints:
- Java 21, existing Maven/JUnit stack; no new dependencies by default.
- Use small, independently reviewable changes, each with RED -> GREEN -> focused checks -> full-suite verification.
- Do not overwrite existing untracked files, run live provider calls, or touch real credentials/workspaces during tests.
- Deletion tests operate only on owned temporary fixtures. Never reproduce traversal against an actual user directory.
- No bulk data migration, deletion, commits, or deployment as part of this planning task.
- Preserve public CLI syntax and existing documented assistant-turn skill activation semantics except where the reviewed behavior is unsafe.
- Do not claim that path/executable checks provide an OS-level sandbox for arbitrary child processes; that larger security problem is outside these fixes.

## Finding-to-work mapping

| Review finding | Work item | Priority |
|---|---|---|
| 1. Scheduled commands bypass policy/audit | T7 | P1 |
| 2. Filesystem policy ignored | T4 | P1 |
| 3. Partial overrides weaken protections | T3 | P1 |
| 4. Skill uninstall escapes root | T1 | P1 |
| 5. Subagents ignore skill capabilities | T6 | P1 |
| 6. Session filename collisions | T8 | P1 |
| 7. Summarization drops unsummarized messages | T9 | P1 |
| 8. Skill loading traverses roots | T1 | P2 |
| 9. Transcription capability missing | T2 | P2 |
| 10. Audit rotation fails verification | T11 | P2 |
| 11. Subagent budgets persist between requests | T5 | P2; prerequisite for execution fixes |
| 12. Memory ID collisions | T10 | P2 |
| Date-dependent test failure | T0 | Baseline repair |

## Intended design decisions

These are implementation defaults, not assertions that the current code already behaves this way. Reconcile them with existing tests before coding; surface material compatibility conflicts rather than silently changing behavior.

1. **Filesystem:** Workspace containment and action policy are cumulative constraints. Deny overrides allow. Relative policy paths resolve against the active workspace; rules apply to a target and descendants using path components, not string prefixes. An empty allowlist adds no path permission constraint beyond existing containment. Canonical paths prevent symlink/junction aliases from bypassing rules.
2. **Policy overlays:** Missing fields inherit; explicit values override only those fields. Preserve existing additive allow/deny list semantics and deny precedence. Explicit false is not the same as absence. Reject malformed/null security configuration rather than silently relaxing an inherited value.
3. **Budgets:** One root request owns one atomic budget ledger. Main-agent work and its synchronous/asynchronous children share it; independent requests, even with the same session key, do not. Each scheduled firing gets a fresh ledger. Session IDs remain routing/audit identifiers, not budget ownership keys.
4. **Capabilities:** A delegated task inherits the parent's effective capability ceiling at delegation time. Local skill activation can narrow but cannot expand that ceiling; clearing a skill does not clear inherited restrictions. Preserve current assistant tool-execution-turn scope semantics in both loops.
5. **Scheduled commands:** Creating a command-bearing job requires shell authorization as well as cron authorization. Recheck current policy at execution. Persist any inherited capability ceiling needed for deferred work; never serialize mutable budget/cancellation state.
6. **Compatibility:** Prefer conservative lazy loading over bulk migration. Never guess ownership of ambiguous legacy session files. Keep existing memory IDs usable when their complete content matches; new distinct content receives collision-resistant IDs.
7. **Audit rotation:** Use independently rooted retained log segments, each verifiable by itself. Document that verification covers a named segment, not proof of completeness across pruned history. Never silently accept a nonempty initial previous hash or rewrite old evidence to make it pass.

## Phase A — Restore a reliable baseline and close isolated boundary gaps

### T0. Make expiry tests deterministic

**Files:** `cli/MemoryCommand.java`, `agent/MemoryCaptureService.java` where needed for shared clock use; `cli/MemoryCommandTest.java`, relevant candidate/capture tests.

- Add narrow clock-injection overloads/dependencies with production defaults of `Clock.systemUTC()`; do not introduce a mutable global test clock.
- Exercise the same command dispatch path in tests using a fixed clock.
- Test candidates expiring before, exactly at, and after the reference instant; equality remains expired.
- Keep a separate listing test with a deliberately unexpired candidate and a cleanup test with an expired candidate.
- Ensure candidate creation, refresh, and cleanup use the same injected clock where combined in a workflow.

**Acceptance:** Tests produce identical results regardless of wall-clock date; all 928 baseline cases pass or retain documented existing skips after this fix.

### T1. Constrain skill names and resolve safe skill targets

**Findings:** 4 and 8.\
**Files:** `skills/SkillInstaller.java`, `skills/SkillsLoader.java`, `tools/UseSkillTool.java`, `cli/SkillsCommand.java`; a small shared path/name helper if needed.\
**Tests:** `SkillInstallerTest`, `SkillsLoaderTest`, `UseSkillToolTest`, `SkillsCommandTest`.

RED tests:
- Reject `../memory`, `../../external`, absolute paths, both separator styles, empty names, `.` and `..`.
- Reject Windows drive-relative paths, UNC paths, and alternate data stream syntax on applicable platforms.
- Reject skill-directory or `SKILL.md` symlinks/junctions escaping an allowed root.
- Assert a denied uninstall leaves both target and outside sentinel files intact.
- Verify valid names, all supported skill roots, source precedence, and normal uninstall continue to work.

Implementation:
- Require one valid filename component; use one validator for lookup, uninstall, and install destination names.
- Resolve and validate canonical skill roots and targets. A deletion target must be a direct child, never the root itself.
- Do not follow symbolic links during recursive deletion. Validate parent components and fail closed on unresolved boundaries.
- Preserve intentional global/builtin roots without allowing traversal from one root into another.
- Return clear validation/security errors through existing CLI/tool contracts.

**Acceptance:** Invalid names and external links cannot read, activate, write, or delete content outside approved skill roots.

### T2. Fix transcription capability coverage

**Finding:** 9.\
**Files:** `tools/ToolRegistry.java`; `ToolRegistryTest`, `TranscriptionToolTest`.

- Add a RED test invoking a local `transcribe_audio` stub under a read-only scope; assert the stub is not invoked.
- Map the actual registered name to `media`; retain aliases only if they represent supported names.
- Add a completeness test for the actual built-in privileged tools. Explicitly document intentional capability-free controls such as `clear_skill` instead of silently treating missing mappings as safe.
- Test positive execution with `media` and verify denied calls produce audit records without uploads.

**Acceptance:** No built-in privileged tool bypasses scoped authorization due to a name mismatch.

## Phase B — Repair shared authorization foundations

### T3. Preserve absence when merging policy overlays

**Finding:** 3.\
**Files:** `security/ActionPolicy.java`, `ActionPolicyLoader.java`; both policy test suites.

- Write the shell-only overlay regression: inherited dry-run stays enabled and budget stays 1.
- Test missing nested fields, explicit false, partial budget maps, empty lists, unknown/invalid types, and malformed/null values.
- Merge presence-aware JSON nodes or a small optional-field overlay representation before creating a fully defaulted `ActionPolicy`.
- Keep programmatic construction defaults usable; remove reliance on null checks against already-defaulted records during overlay merge.
- Cover both `load(...)` and `loadForWorkspace(...)`, including defaults -> global -> workspace precedence.

**Acceptance:** An overlay changes only explicitly supplied fields; unrelated protections never reset incidentally.

### T4. Enforce filesystem policy at tool boundaries

**Finding:** 2. Depends on T3.\
**Files:** `security/ActionPolicyEngine.java`, `tools/ToolRegistry.java`, `util/TextUtils.java`, file tools and other local-file consumers; `FilesystemToolsTest`, `EditAppendFileToolTest`, policy/registry tests.

- Reproduce denied `private/data.txt` and `.git/config` reads through the real registry.
- Add read/list/write/append/edit tests for allow/deny overlap, subtree matching, sibling-prefix confusion, missing write targets, and symlink/junction aliases.
- Reuse a canonical path resolver for both authorization and execution so they do not interpret the same input differently.
- Apply explicit filesystem policy even when `restrict_to_workspace=false`; that flag relaxes containment, not policy.
- Audit denied accesses. Define directory listing behavior explicitly; at minimum, listing a denied directory must not expose its contents.
- Inventory indirect local-file consumers, including transcription and skill loading; authorize the actual selected path while retaining intentionally configured global/builtin skill roots.
- Check paths immediately before I/O; use no-follow/safe directory operations where practical. Document residual concurrent filesystem mutation limitations rather than claiming absolute TOCTOU protection.

**Acceptance:** Configured filesystem rules affect actual I/O consistently, not just standalone policy evaluations.

### T5. Introduce explicit request-owned budget state

**Finding:** 11. Depends on T3.\
**Files:** `security/ActionPolicyEngine.java`, `tools/ToolRegistry.java`, `agent/AgentLoop.java`, `tools/ToolLoopRunner.java`, `SpawnTool.java`, `SubagentTool.java`; request metadata/context wiring.

- Add RED tests for two sequential and two overlapping requests sharing a session key, plus parent and sibling subagents sharing one request.
- Replace process-lifetime maps/reset-by-session with an explicit request budget ledger passed through execution metadata.
- Keep cancellation/deadline behavior intact. Do not store mutable per-request state on the singleton `ExecutionContext.none()` or on the gateway lifecycle context.
- Define atomic reservation of total/per-type counts and preserve/document accounting for denied attempts.
- Async children retain their root ledger until completion; new root requests get new ledgers.
- Remove reset APIs once all runtime callers have migrated; test legacy convenience overloads without reintroducing persistent session counters.

**Acceptance:** Independent requests do not exhaust/reset one another; delegation cannot multiply a root request's allowance; completed requests leave no process-global counter entries.

## Phase C — Unify delegated and scheduled execution

### T6. Share skill-scope handling between agent loops

**Finding:** 5. Depends on T2 and T5.\
**Files:** `agent/ActiveSkillScope.java`, `AgentLoop.java`, `tools/ToolLoopRunner.java`, `ToolRegistry.java`, `SpawnTool.java`, `SubagentTool.java`; both loop and delegation test suites.

- Promote the reproduced `use_skill(read)` -> `write_file` subagent case to a RED JUnit test.
- Extract only scope transitions/authorization metadata needed by both loops; avoid a whole-agent-loop rewrite.
- Handle activation, failed activation, replacement, clearing, empty capability sets, and turn boundaries identically.
- Pass a snapshot of the effective parent capability ceiling into delegated work. Intersect with a child's local skill capabilities.
- Test that switching/clearing a skill cannot escape the inherited ceiling and sibling tasks do not share mutable skill state.
- Preserve active-skill attribution in audit events and retain shared root budget accounting from T5.

**Acceptance:** The same tool-call sequence has the same skill authorization outcome in either loop; delegation cannot expand inherited privileges.

### T7. Route cron commands through authorized, audited execution

**Finding:** 1. Depends on T3–T6; audit rotation refinement T11 may land independently.\
**Files:** `cli/CronCommand.java`, `GatewayCommand.java`, `AgentCommand.java`, `tools/CronTool.java`, `cron/CronJob.java`/`CronService.java` only as needed for persisted scope; registry/execution wiring.

- First add end-to-end RED tests proving a denied executable, dry-run command, and exhausted budget cannot invoke the underlying executable stub at firing time.
- Remove the runtime's direct `execTool.execute(...)` bypass; reuse an execution service/registry that owns the effective policy and audit logger. Do not add a second divergent policy implementation.
- At creation, evaluate command admission without pretending to execute it or charging a future execution budget. Require shell capability for command-bearing jobs.
- At firing, create a fresh request context/ledger, apply the effective policy, persisted capability ceiling, deadline/cancellation, and audit metadata (`cron:<job-id>` plus unique firing/call identity).
- Recheck policy changes between scheduling and execution according to the runtime's documented policy reload lifecycle.
- Define backward-compatible loading of existing job records. Legacy jobs still receive current policy checks; do not invent trusted skill provenance for them.
- Preserve delivery behavior and record denials/dry-runs as such, not successful command execution.

**Acceptance:** No scheduled command side effect occurs without policy authorization; allowed, denied, failed, and dry-run attempts are auditable through the normal path.

## Phase D — Prevent persistence collisions and data loss

T8 and T9 are P1 work and can begin in parallel with the authorization track. Review them separately because both touch `SessionManager`.

### T8. Make session filenames collision-resistant with safe legacy loading

**Finding:** 6.\
**Files:** `session/SessionManager.java`, `SessionManagerTest`; migration/operator documentation.

- Add RED restart tests for `cli:a/b` vs `cli:a_b`, punctuation-only differences, case differences on Windows, Unicode, and long names.
- Derive every new filename from SHA-256 of the complete raw session key using explicit UTF-8; a fixed prefix plus lowercase digest avoids reserved filenames and platform case issues.
- Use the same resolver for reads, counts, writes, eviction flushes, and clear/delete operations.
- Prefer new-format files. Fall back to a legacy object only when its stored `key` exactly matches the requested key.
- Keep legacy files intact during lazy migration; write new files atomically. Never delete a legacy file belonging to another key.
- Treat keyless legacy arrays as ambiguous: do not automatically attach them to an arbitrary colliding key. Provide a documented explicit recovery/import mapping procedure using backups.
- Test mixed layouts, interrupted migration, duplicate files, and ownership mismatch diagnostics.

**Acceptance:** Distinct keys never load/overwrite/delete each other's persisted state; matching legacy snapshots remain recoverable without destructive migration.

### T9. Commit summaries against an exact history prefix

**Finding:** 7.\
**Files:** `agent/AgentLoop.java`, `session/SessionManager.java`; `SummarizationTest`, `SessionManagerTest`, relevant integration tests.

- Port the latch-controlled ten-original/four-new-message reproduction; use barriers, not sleeps.
- Capture a summary snapshot containing the exact prefix to summarize, prior summary state, and enough revision information to detect destructive changes.
- Generate outside the session lock; commit through one locked `SessionManager` operation that updates the summary and removes only the covered prefix.
- Allow append-only changes while preserving the original unsummarized tail and all newly appended messages.
- Reject stale commits after clear, replacement, conflicting truncation, or another summary. Do not recreate a cleared session.
- Test provider failure/cancellation: neither summary nor history should be partially committed.
- Preserve existing summary context in batched summarization and avoid pruning content when a required batch fails; cover these as adjacent transaction correctness cases.
- Keep provider tool-call/result history well-formed when retaining a suffix.

**Acceptance:** Every removed message is covered by a successfully committed summary; concurrent appends remain in history; stale summaries cannot overwrite newer state.

### T10. Use collision-resistant memory identity without breaking existing IDs

**Finding:** 12.\
**Files:** `agent/MemoryCaptureService.java`, `StructuredMemoryStore.java`, `CandidateMemoryStore.java`; capture/store/promotion tests and memory CLI tests.

- Add RED cases for shared 80-character prefixes, distinct non-ASCII facts, punctuation differences, and candidate collisions falsely incrementing promotion counts.
- Define canonical identity explicitly: category normalization, trimmed Unicode-preserving content, and explicit UTF-8. Use unambiguous field framing before SHA-256; never truncate content before hashing.
- Generate versioned hash-based IDs for new facts. Only deduplicate after full canonical identity equality; never infer equality from a legacy slug.
- For existing legacy entries, search the complete relevant stored set on hash miss, not a top-salience window. Reuse an existing ID only when its full content matches so `memory explain/forget <old-id>` still work.
- Distinct content colliding with an old slug receives a new hash ID and must not overwrite the old fact.
- Apply identical identity rules to candidate upsert, promotion, and durable deduplication; preserve contradiction policy behavior.
- Test retries and concurrent identical capture. Use atomic writes/appropriate locking for identity-sensitive transitions rather than introducing a new persistence framework.

**Acceptance:** Distinct complete facts survive independently; repeat observations update the correct candidate; legacy IDs remain usable. Previously discarded facts cannot be reconstructed automatically and must be documented as unrecoverable without backups.

## Phase E — Repair audit rotation and complete verification

### T11. Make audit segments verifiable after normal rotation

**Finding:** 10.\
**Files:** `util/AuditLogger.java`, `AuditVerifier.java`, `cli/AuditCommand.java` only as needed for precise output; audit logger/verifier/CLI tests.

- Add the RED two-record/small-threshold reproduction and a repeated-rotation case.
- Determine whether rotation is required before finalizing the entry's previous hash. After successful rotation, the new segment starts with an empty previous hash.
- Base size decisions on encoded UTF-8 byte counts; recompute the record after choosing its segment if necessary.
- Keep log append and rotation synchronized. If rotation fails and appending continues, retain the existing segment's final hash; never reset an unrotated chain.
- Verify active and retained backup segments independently, including restart/appending, Unicode, boundary sizes, and oversized single records.
- Preserve tampering tests: modified payload, reordered/missing interior records, malformed records, and incorrect initial hashes still fail.
- Existing logs created by the buggy rotation remain evidence: do not rewrite hashes or silently waive the initial-link check. Document backup and recovery limitations and how to start a new clean segment without destroying old logs.
- State verification scope clearly: a valid segment is not proof that earlier segments or a deleted suffix never existed. Full externally anchored tamper-proof storage is not part of this change.

**Acceptance:** All segments produced after the fix verify normally; injected corruption remains detectable; rotation failures do not manufacture broken chains.

### T12. Integration, platform checks, and documentation

**Files:** Existing integration suites, `.github/workflows/ci.yml`, `README.md`, `docs/SECURITY_FEATURES.md`, `docs/USER_GUIDE.md`, `docs/SKILLS_AND_INSTALLATION.md` as applicable.

- Add cross-boundary integration tests: denied file read via subagent; read-only delegated skill attempting transcription; policy-denied cron command; concurrent same-session requests with isolated budgets; restart after session/memory compatibility loading.
- Run all tests on Java 21 under Windows and Linux. Ensure symlink/junction tests execute where supported and report platform/privilege skips explicitly.
- Keep OWASP scanning on the existing Linux CI job; a Windows unit-test job need not duplicate network-dependent scanning.
- Update examples and guarantees for filesystem policy, partial overlays, request/child accounting, deferred command authorization, session recovery, memory IDs, and audit segment scope.
- Perform a fresh review of each security/data migration change, checking bypasses and failure paths rather than only happy-path assertions.

## Execution order and dependencies

Suggested small change sets:
1. T0: deterministic test baseline.
2. T1 and T2: isolated path/capability fixes (separate changes).
3. T3, then T4: policy overlay and filesystem enforcement.
4. T5, then T6, then T7: request budgets, delegated scope, cron enforcement.
5. T8 and T9: session identity and transactional summarization; can run in parallel with steps 3–4 with coordinated edits.
6. T10 and T11: memory identity and audit rotation, independently reviewable.
7. T12: final integration/platform/documentation gate.

Do not delay the P1 session/data-loss fixes solely because the authorization track is larger. Avoid landing T7 with a temporary direct-execution fallback.

## Verification commands

Run focused checks after each RED/GREEN cycle (quote Maven test selectors in PowerShell):

```powershell
mvn -o "-Dtest=MemoryCommandTest,MemoryCaptureServiceTest,CandidateMemoryStoreTest" test
mvn -o "-Dtest=SkillInstallerTest,SkillsLoaderTest,UseSkillToolTest,SkillsCommandTest" test
mvn -o "-Dtest=ActionPolicyLoaderTest,ActionPolicyEngineTest,ToolRegistryTest,FilesystemToolsTest,EditAppendFileToolTest" test
mvn -o "-Dtest=ToolLoopRunnerTest,SpawnToolTest,SubagentToolTest,AgentLoopToolExecutionTest,ExecutionContextTest" test
mvn -o "-Dtest=CronCommandTest,CronToolTest,CronServiceTest,GatewayCommandTest" test
mvn -o "-Dtest=SessionManagerTest,SummarizationTest" test
mvn -o "-Dtest=MemoryCaptureServiceTest,StructuredMemoryStoreTest,CandidateMemoryStoreTest,MemoryCommandTest" test
mvn -o "-Dtest=AuditLoggerTest,AuditVerifierTest,AuditCommandTest" test
```

Final gates:

```powershell
mvn -o test
mvn -o -DskipTests package
git diff --check
```

Use online dependency resolution only if an offline dependency/plugin is missing and access is approved. Run the existing CI dependency scan with `mvn -Pci verify` in its configured network-enabled CI environment; do not confuse a vulnerability-feed outage with passing verification.

## Release and rollback checklist

- [x] Every finding has a linked regression test and recorded failing-before/passing-after result.
- [ ] Windows suite passes with explained skips; Linux/remote CI results remain a release gate.
- [x] No live credentials, external network services, or user data are needed by new tests.
- [x] Existing session ownership and memory-ID compatibility fixtures pass.
- [x] Security denials occur before side effects and carry useful audit attribution.
- [x] Normal rotation/restart verifies; corrupt logs still fail security checks.
- [x] Workspace/session/memory/cron/audit backups are recommended before rollout; no automatic destructive bulk migration is introduced.
- [x] Rollback documentation notes that old binaries cannot read new hashed session filenames automatically. Restore a backup or use an explicit export procedure; do not downgrade blindly after writing new-format data.
- [x] Previously overwritten sessions/discarded memory and unavailable historical audit segments are not claimed recoverable.
- [x] Implementation record and upgrade guide list changes, commands/results, assumptions, unverified deployment behavior, and residual risks.
