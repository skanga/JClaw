# JClaw Security & Safety Features

## Context Trust & Provenance Filtering
- Every context part carries provenance and trust score; `ContextFilter` drops parts by excluded provenance prefixes or below `minimum_trust` (unless category is required).
- Default trust: CLI 0.95, Discord/Slack/Telegram 0.75, WhatsApp 0.70, web_fetch 0.50, web_search 0.55, exec 0.60, file tools 0.90, bootstrap files 0.85, memory 0.70.
- Decay models: summaries lose 0.1 trust per round (floor 0.5); history messages decay 0.01/hour (floor 0.5).
- Provenance blocklist beats required-category allowlists; exclusions are logged at INFO for auditability.
- Tool trust scores are logged each execution; mid-loop tool results are never filtered to preserve tool-call/result contracts.

## Gateway Perimeter Security
- Auth tokens (constant-time compare) required on public hosts by default; header defaults to `X-API-Key`, `Authorization: Bearer` also honored when configured.
- TLS validation: keystore path/password required when enabled; TLSv1.3/PKCS12 defaults; public binds without TLS+auth are rejected unless explicitly overridden.
- CORS/Ori­gin hard block: any HTTP/WS request with `Origin` is rejected (403/close); browser clients unsupported by design.
- Rate limiting per client (default 60 req / 60 s on public hosts even if unset), with 429 responses and bounded queues.
- Request hardening: 2 MB HTTP body cap, 2 MB WS message cap, header name/value normalization rejects newlines/oversize; security headers set (X-Frame-Options DENY, CSP `default-src 'none'`, etc.).
- WebSocket controls: auth + rate limit + origin checks on connect/message, max connection cap (default 1000) with oldest-connection eviction, session IDs normalized.
- Admin/status endpoints always require auth; only `/health` is unauthenticated.

## Audit, Logging, and Data Hygiene
- Optional audit logger records tool executions (session_key, tool, call_id, duration, success/error) with sensitive args redacted and argument truncation; log rotation at configurable max bytes (default 5 MB).
- ToolRegistry redacts common secret keys in logs; message bus uses bounded queues with drop counters and close sentinels to avoid unbounded growth.
- Console output sanitizer strips control characters, normalizes mojibake quotes, truncates overly long lines before displaying to users.

## Credential & Provider Hardening
- Auth store (`~/.jclaw/auth.json`) is checksummed (SHA-256), atomically written, lowercased provider keys, with hardened POSIX/ACL permissions; invalid checksum files are ignored.
- Providers default `allow_dangerous_permissions=false`; Claude CLI passes `--dangerously-skip-permissions` only when explicitly enabled.
- Config loader fails on unknown keys and validates trust ranges, TLS fields, queue sizes, and workspace path validity.

## Workspace & File Safety
- File tools resolve paths inside the workspace (`restrict_to_workspace=true` by default), rejecting absolute/`..`/symlink escapes and missing workspaces.
- Transcription and media download paths are validated against the same workspace guard and 50 MB media cap; partial/old temp files are cleaned up.
- Every session filename includes a SHA-256 digest of the complete UTF-8 key. Legacy objects require exact stored-key ownership; ambiguous keyless arrays require explicit recovery.

## Command Execution Guardrails
- `exec` tool is allow-list only (echo/ls/cat/pwd/date/head/tail/wc/printf/find/sleep on *nix; cmd/dir/type/findstr/ping on Windows; limited `cmd /c` subcommands).
- Blocks control chars, path traversal, absolute paths outside workspace, dangerous `find` flags, oversized commands (8 KB), arg count/length limits, 60 s timeout, 12 k-char output cap; kills process trees on timeout.
- Cron command admission and execution enforce action policy. Firings use the normal tool registry for capabilities, fresh request budgets, and auditing; subagent/spawn recursion is prevented.

## Network & Web Tool Protections
- `web_fetch` allows only http/https, blocks private/loopback/LAN by default, max 5 redirects, 2 MB body cap, per-call timeouts, script/style stripping, truncation to caller-specified/max chars.
- `web_search` caps results (<=10) and only runs when providers are enabled; provider keys required where applicable.
- HTTP clients across tools enforce response-size limits; cooperative cancellation propagates through network executors.
- Media downloads enforce 50 MB limit and safe extensions; oversized or partial files are deleted.

## Channel Intake Controls
- Channels share allowlist enforcement (`allow_from`); non-allowed senders are dropped with debug logs.
- Telegram/other adapters enforce HTTP size limits, media caps, and proxy validation; inbound queue rejections return safe “busy” notices instead of raw errors.
- Voice/media ingestion uses size-checked downloads; transcription only registered when Groq API key is present.

## Runtime Loop Safety
- Agent tool loop capped by `max_tool_iterations` (default 20); returns a limit notice if reached.
- Summarization triggers when history/token estimates exceed ~75% of context window, keeping prompts bounded; only recent messages are kept post-summarization.
- ExecutionContext enables cooperative cancellation and deadline propagation for provider calls and tools; async spawn callbacks require channel/chat to notify users.
- Session saves are best-effort with error logging; shutdown is idempotent and closes gateway/channels/cron/heartbeat cleanly.

## Build/Config Defaults
- CI profile runs OWASP Dependency-Check during `mvn verify` when `CI=true` or `-Pci`.
- Gateway defaults: loopback bind, auth optional on loopback but logged, auto-enables rate limit on public binds if unset, sensible defaults for ports/queue caps/WebSocket caps.
- Safe defaults for workspace (`~/.jclaw/workspace`), audit path (`.jclaw/tool-audit.jsonl`), and max_tokens/max_tool_iterations to prevent runaway behavior.

## External Action Policy
- Global policy path: `~/.jclaw/policy.json`; optional workspace override: `<workspace>/.jclaw/policy.json`.
- `onboard` writes a default deny-first policy scaffold with filesystem, shell, budget, dry-run, and skills sections.
- Policy is loaded outside prompt/model context so later tool enforcement can rely on config state rather than prompt text.
- Tool audit logs carry a hash chain (`entry_id`, `previous_hash`, `hash`); each newly rotated segment verifies independently. Verification is internal consistency, not signed authenticity or proof of retained history completeness.
- Missing policy fields inherit; explicit overrides do not reset unrelated protections. Filesystem denies apply to canonical paths before tool I/O.
- Root-request budgets are shared with child tasks, never keyed to a process-lifetime chat ID. Delegated tasks cannot enlarge inherited capability ceilings.
- See [hardening upgrade and recovery guidance](HARDENING_UPGRADE.md) for policy semantics, session/memory compatibility, audit limitations, and rollback precautions.
