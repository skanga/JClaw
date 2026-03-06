# JClaw Operator User Guide Implementation Plan

> **For Claude:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Write a reference-first operator-facing `docs/USER_GUIDE.md` that consolidates setup, configuration, channels, providers, gateway, tools, cron/heartbeat, security/trust, operations, and troubleshooting with clear defaults and examples.

**Architecture:** Single Markdown document optimized for quick lookup; mirrors config sections (agents → providers → channels → gateway → tools → scheduling → security/trust → operations). Reuse authoritative details from existing docs to stay consistent.

**Tech Stack:** Markdown; source material from `docs/*.md`, `README.md`.

---

### Task 1: Collect source material

**Files:**
- Read: `README.md`
- Read: `docs/PROVIDER_CONFIG.md`, `docs/CHANNELS_AND_GATEWAY.md`, `docs/HTTP_AND_LLM_TRANSPORT.md`, `docs/CRON_AND_JOBS.md`, `docs/OPERATIONS_AND_DEPLOYMENT.md`, `docs/SECURITY_FEATURES.md`, `docs/SECURITY_AWARE_CONTEXT_MANAGEMENT.md`, `docs/TOOL_EXECUTION_LOOP.md`

**Step 1: Skim the listed files to capture defaults, required/optional keys, timeouts, limits, and behaviors.**

**Step 2: Note any gaps that need clarification before drafting.**

### Task 2: Outline the guide

**Files:**
- Create/Modify: `docs/USER_GUIDE.md`

**Step 1: Draft a section outline (Reference-first) covering: audience/prereqs, config loading & env overrides, agents defaults, providers (per provider table), channels (per channel table), gateway (auth/rate/TLS/caps/CORS), tools (web/exec/file/message/spawn/transcribe), cron & heartbeat, security/trust model, operations (run modes, health, logs, shutdown), examples, troubleshooting.**

**Step 2: Validate the outline against source material to ensure every config surface is represented.**

### Task 3: Write provider & agent configuration sections

**Files:**
- Modify: `docs/USER_GUIDE.md`

**Step 1: Fill in agents defaults (workspace, restrict flag, provider/model, tool loop caps).**
**Step 2: For each provider, add required/optional keys, defaults, proxy support, retries, token/auth method, model/token fields, special behaviors (e.g., OpenAI-compatible max_completion_tokens, Anthropic token refresh, Copilot connect_mode). Use tables plus minimal JSON snippets.**

### Task 4: Write channels & gateway sections

**Files:**
- Modify: `docs/USER_GUIDE.md`

**Step 1: Document each channel (Telegram, Discord, Slack, WhatsApp) with required keys, allowlists, proxy/media limits, timeouts.**
**Step 2: Document gateway HTTP/WS config: auth header, rate limits, TLS keystore options, size caps, CORS/origin rules, port/host guidance. Include sample hardened config.**

### Task 5: Tools, scheduling, security, operations

**Files:**
- Modify: `docs/USER_GUIDE.md`

**Step 1: Tools: describe available tools, safety constraints, priority (Brave vs DDG), workspace restrictions, media limits.**
**Step 2: Cron/heartbeat: summarize scheduling flags, store path requirements, enable/disable notes.**
**Step 3: Security & trust: workspace boundaries, allow_dangerous_permissions, trust filter knobs with examples.**
**Step 4: Operations: run modes (agent/gateway/cron), health endpoints, logging env vars, shutdown expectations.**

### Task 6: Examples & troubleshooting

**Files:**
- Modify: `docs/USER_GUIDE.md`

**Step 1: Add minimal config examples: local CLI, gateway+Telegram, high-security trust filter.**
**Step 2: Add troubleshooting table (common errors → fixes).**

### Task 7: Review and polish

**Files:**
- Modify: `docs/USER_GUIDE.md`

**Step 1: Proofread for accuracy against source docs; ensure defaults explicitly stated.**
**Step 2: Ensure tables render in Markdown; keep tone concise for operators.**
**Step 3: (If time) run `mvn -q -DskipTests package` is unnecessary for docs; just ensure file saved.**

