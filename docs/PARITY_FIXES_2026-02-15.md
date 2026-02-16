# JClaw Parity Fixes - 2026-02-15 (Updated 2026-02-16)

## Summary

This document now includes both:
- The original 8 critical parity fixes completed on 2026-02-15.
- The provider parity closure completed on 2026-02-16 using a unified backend architecture.

## Completed Fixes

### 1. Fixed forUser handling in AgentLoop
- Removed persistence of forUser-only tool output into assistant history.
- Prevents context contamination and matches Go behavior.

### 2. Fixed WriteFileTool silent result behavior
- `write_file` now returns silent results instead of user-visible spam.

### 3. Strengthened ExecTool safety and parity behavior
- Added broader dangerous-command patterns.
- Added Windows-specific guard patterns.
- Added path traversal/path escape checks.
- Increased timeout to 60s and output truncation parity.

### 4. Documented summarization LLM parameter limitation
- Per-request model/max-tokens/temperature tuning remains constrained by current langchain4j integration.

### 5. Documented model/temperature/maxTokens per-call limitation
- Existing provider-level defaults remain the active mechanism.

### 6. Fixed WebSearch/WebFetch to return user-visible results
- Search and fetch outputs are now user-visible where expected.

### 7. Fixed ToolLoopRunner contextual tool injection
- Contextual tools now receive channel/chat context inside subagent/tool loop paths.

### 8. Added flexible allow_from parsing parity
- Config now accepts mixed numeric/string IDs for allow lists.

### 9. Added unified provider parity for Claude CLI, Codex, GitHub Copilot

#### New architecture
- `UnifiedBackendProvider` (shared orchestration)
- `UnifiedProviderRequest`, `UnifiedProviderResponse`, `UnifiedToolCall`
- `MessageToolMapper`, `StopReasonMapper`

#### Backends added
- `ClaudeCodeBackend`
- `CodexBackend`
- `GitHubCopilotBackend`

#### Shared transport/infra added
- `ProcessRunner`, `DefaultProcessRunner`
- `HttpJsonClient`
- `CopilotSessionClient`, `GrpcCopilotSessionClient`

#### Wiring added
- Provider routing aliases:
  - `claude-cli|claude-code|claudecode`
  - `openai` + `auth_method: oauth|token` -> Codex backend
  - `github_copilot|copilot`
- Config support for `providers.github_copilot` and `connect_mode` env overlay.
- Auth metadata support in Java auth store:
  - `access_token`, `auth_method`, `account_id`, `refresh_token`, `expires_at`

## Remaining Known Gaps (Lower Priority)

### Missing/Deferred
- Telegram typing indicators and "Thinking..." placeholder behavior.
- Slack slash command + app mention handling parity.
- Voice/transcription flow differences in some runtime paths.
- Excluded-by-scope channel families remain intentionally out of Java scope.
- Excluded-by-scope hardware tools remain intentionally out of Java scope.

### Minor Differences
- Some error string formatting differs (`Error:` prefix conventions).
- Some bootstrap/template naming differs.
- Some platform-specific rendering differences remain in channel formatting.

## Current Parity Estimate

- Critical issues from 2026-02-15: addressed or documented.
- Provider parity target (Claude CLI + Codex + GitHub Copilot): implemented.
- Estimated behavior parity: ~93%.
