# Runtime hardening and persistence upgrade

Applies to the September 2026 code-review remediation. Back up the workspace (especially `sessions/`, `memory/`, `cron/`, and `.jclaw/`) before upgrading. Stop writers before making recovery copies or changing persisted files.

## Action policy

The runtime loads `~/.jclaw/policy.json`, then `<workspace>/.jclaw/policy.json`, at agent startup. Restart the agent/gateway after policy edits; there is no live policy reload. CLI cron admission loads policy when the command runs.

Policy JSON uses the Java policy field names (camelCase), unlike the application's snake_case configuration fields. For example:

```json
{
  "filesystem": { "deny": ["private", ".git"] },
  "shell": { "deny": ["java"] },
  "budget": {
    "maxActionsPerSession": 20,
    "maxActionsPerType": { "shell_exec": 5, "write_file": 10 }
  },
  "dryRun": { "enabled": true }
}
```

- Missing fields inherit earlier values; explicit booleans change only the named field. Nulls, unknown fields, and invalid types are rejected.
- Allow/deny lists remain additive across overlays. Deny wins; an empty overlay list does not erase inherited rules.
- Relative filesystem rules resolve against the workspace. A rule covers its path and descendants, not similarly prefixed siblings.
- File read/list/write/edit/append and transcription tools expose their actual resolved paths to policy before execution. Disabling workspace containment does not disable explicit policy.
- `use_skill` checks both its document and manifest. Explicitly configured workspace/global/builtin skill roots are additional read roots for that tool only; filesystem denies still take precedence. Denying `skills/private` therefore prevents activating that workspace skill.
- Listing a denied directory is rejected. Listing an allowed parent may still reveal child names, including names of denied directories.

These checks are not an OS sandbox. Allowed executables may have their own file/network capabilities. Canonical path checks cannot eliminate races with an unrelated process changing the filesystem between validation and I/O. Protect workspace/config ownership and use OS/container isolation where required.

## Request budgets and delegated work

The retained configuration key `maxActionsPerSession` now means **per root request**, not the lifetime of a chat ID.

- A root assistant request owns a ledger; synchronous subagents and asynchronous spawn tasks share it.
- Another request using the same chat/session gets an independent ledger, even if older child work is still running.
- Each scheduled firing gets a fresh ledger. Cancelling a request still propagates to its children.
- Classified attempts reaching budget evaluation consume total/type counts, including attempts subsequently denied by shell policy. Capability/path denials and schedule admission do not consume a future execution budget.
- Built-in `transcribe_audio` requires the `media` capability.

Main and delegated loops use the same skill activation transitions. A local skill applies to the assistant tool-execution turn (including the first subsequent tool turn when activation was returned alone). Later turns must reactivate after the scope is consumed. A child inherits its parent's effective capability ceiling at delegation time; clearing/replacing a local skill cannot enlarge that ceiling. Outside an inherited ceiling, `clear_skill` still ends local skill restrictions as documented.

## Scheduled jobs

Command-bearing jobs require both `cron` and `shell` capabilities when scheduled from a scoped tool call. Admission checks the shell policy; execution checks it again through the agent's normal registry, along with the firing budget and audit logging. Structural command guards still apply inside `exec`.

New jobs persist the effective capability ceiling and skill attribution, but not mutable cancellation or budget state. Message-based agent jobs inherit that ceiling too. Old jobs without these fields are treated as unscoped jobs, not as trusted skills, and still receive current runtime policy checks. Restart the runtime to apply changed policy to existing schedules.

Denied and dry-run executions are audited and reported as such. A dry-run is not reported as an executed command. The legacy Java `executeCronJob(..., ExecTool, ...)` overload remains source-compatible but deliberately never invokes the supplied executor.

## Sessions and summaries

New session filenames are `s-<SHA-256-of-complete-UTF-8-session-key>.json`. Filenames no longer collide when keys differ only by punctuation, case, Unicode, or long suffixes.

Matching legacy JSON objects load only if their stored `key` exactly equals the requested key. New writes use the hashed filename while leaving the legacy copy intact. Clearing a session removes its matching legacy copy too, preventing resurrection; it never removes another key's legacy file.

Keyless legacy JSON arrays cannot establish session ownership and are not automatically attached to a guessed key. For explicit recovery:

1. Stop the runtime and back up the entire sessions directory.
2. Establish the intended session key from an authoritative source. Do not infer it from an underscore-sanitized filename alone.
3. On an offline copy, wrap the original messages array in an object containing that exact `key`, `messages`, and an optional `summary`. Keep the legacy filename that corresponds to that key, or compute the new filename from the key's UTF-8 SHA-256 digest.
4. Do not overwrite an existing new-format file. Resolve conflicting copies manually.
5. Start against the copy and verify the correct conversation, then promote the recovered copy using your normal backup/restore procedure.

Example recovered object (replace the example messages with the original complete array):

```json
{
  "key": "cli:work",
  "messages": [{"role": "user", "content": "original message"}],
  "summary": "",
  "summarization_rounds": 0
}
```

Summarization now commits only the exact prefix included in a successful summary. Newly appended messages and the original unsummarized tail remain intact. A summary computed before a clear/truncation/conflicting summary cannot resurrect or overwrite the changed session.

**Downgrade warning:** Older binaries do not automatically discover hashed filenames. Restore a pre-upgrade backup or explicitly export conversations before downgrading; do not run an old writer over mixed data and assume continuity. Previously overwritten sessions or discarded history cannot be reconstructed without backups.

## Structured and candidate memory

New memory IDs use `v2-<SHA-256>` over the complete framed category/content identity. Category is normalized case-insensitively; content is trimmed but retains Unicode, punctuation, and case. Distinct long facts sharing a readable prefix no longer collide.

Existing IDs remain usable by `memory explain` and `memory forget`. Exact-content legacy matches are reused rather than blindly rekeyed or duplicated. Candidate observations use the same identity rules, so different facts cannot accidentally promote one another. JSON writes use temporary files and atomic replacement where supported; capture operations for a workspace are coordinated within the process.

There is no destructive bulk migration. Facts silently discarded by the old ID scheme are not recoverable from their IDs alone. Expiry uses an explicit clock internally; production still uses current UTC time, and candidates expiring exactly at the cleanup instant are expired.

## Audit segments

Each newly rotated segment starts with an empty previous hash and verifies independently:

```text
jclaw audit verify <workspace>/.jclaw/tool-audit.jsonl
jclaw audit verify <workspace>/.jclaw/tool-audit.jsonl.1
```

The active log and the most recent backup are retained, as before. Rotation uses UTF-8 byte size, and failure to rotate does not reset the active chain. An oversized single record can exceed the configured segment size.

Verification checks the named segment's internal hashes/links; it does **not** prove completeness of discarded earlier segments or detect removal of every trailing record. Hashes are not signatures: someone able to rewrite an entire segment can recompute them. Use protected/off-host storage for stronger audit authenticity and retention guarantees.

Old logs whose initial link points into an earlier rotated segment are not silently accepted or rewritten. Preserve those files as evidence. To begin a new independent segment, stop writers, archive the active/backup files without modifying them, verify the copies, and restart with a new empty active path. Preserve and investigate old verification failures separately.

Audit persistence remains best-effort: an I/O failure is logged but does not turn the tool registry into a fail-closed audit service.

## Verification platforms

CI runs Java 21 tests on Windows and Linux; the existing Linux verification job also performs OWASP Dependency-Check. Tests use temporary fixtures and mocked providers. OS-specific tests may be skipped on the opposite platform, and link tests report unavailable privileges explicitly. A configured CI job is not evidence that a remote run has passed; consult its results before release.
