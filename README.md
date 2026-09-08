# JClaw - Personal AI Assistant
[![Java](https://img.shields.io/badge/Java-21+-orange.svg)](https://openjdk.org/)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Build Status](https://img.shields.io/badge/Build-Passing-green.svg)](#)
[![Tests](https://img.shields.io/badge/Tests-577%20Passing-success.svg)](pom.xml)

![Logo](images/jclaw.png "JClaw") 
JClaw is an ultra-lightweight Java AI assistant with tool calling, scheduled tasks, stateful sessions, and optional multi-channel delivery.

## Overview

The project supports three execution modes:

- CLI agent mode for one-shot or interactive terminal use.
- Gateway mode for HTTP/WebSocket clients plus channel adapters.
- Background mode operations (cron, heartbeat, state tracking) integrated into agent/gateway runs.

Key capabilities include:

- LLM provider abstraction with a unified backend path.
- Rich tool support: file, shell, web search/fetch, cron, spawn/subagent, transcription, and explicit skill activation.
- Cron and heartbeat scheduling.
- Multi-channel adapters for Telegram, Discord, Slack, and WhatsApp.
- Dynamic skill management (`install`, `list`, `search`, `remove`, `show`, `audit`).
- Skill install scanning and installed-skill auditing.
- OAuth/token credential workflows.
- Session persistence and resumable state for routing replies.
- Security-first defaults: strict workspace sandboxing, audited tool execution, provenance-aware trust filtering, rate-limited/authenticated gateway, and safe network/file tooling. Full list in [docs/SECURITY_FEATURES.md](docs/SECURITY_FEATURES.md).
- Explicit runtime safeguards around file boundaries, cleanup, shutdown behavior, and thread lifecycle so long-running runs remain stable.

---
## 0) 60-second quickstart

```bash
# 1) Build
mvn clean package

# 2) Create default config + workspace
java -jar target/JClaw-0.0.1.jar onboard

# 3) Try a one-shot message
java -jar target/JClaw-0.0.1.jar agent -m "What can you do?"

# 4) Check runtime state
java -jar target/JClaw-0.0.1.jar status

# Optional: start gateway API + channels
java -jar target/JClaw-0.0.1.jar gateway
```

## Usage/runbook verification

Run this short pre-release sequence:

1. Build the release artifact:

```bash
mvn -q -DskipTests package
```

2. Launch an explicit-flag smoke run (tool-capable agent path):

```bash
java -jar target/JClaw-0.0.1.jar agent --debug --session cli:release-check --message "List files in workspace"
```

3. Inspect audit entries:

```bash
Get-Content "$env:USERPROFILE\\.jclaw\\workspace\\.jclaw\\tool-audit.jsonl"   # PowerShell
cat ~/.jclaw/workspace/.jclaw/tool-audit.jsonl                                  # macOS/Linux
```

Expected artifact shape:

```text
{"session_key":"telegram:chat-1","tool":"list_dir","call_id":"tool-call-...","duration_ms":123,"success":true,"error":null,"timestamp":"2026-02-20T...Z","arguments":{...}}
```

Malformed-character sanitization sample in user output:

```text
raw response: "test" "payload"
```

This is the normalized form for inputs containing smart quotes / mojibake (`\u201C`, `\u201D`, `\u00E2\u20AC\u0153`, `\u00E2\u20AC\u009D`).

### Security scan

CI sets `CI=true`, which auto-activates the `ci` profile and runs the OWASP Dependency-Check during `mvn verify`. Run the same scan locally with:

```bash
mvn -Pci verify
```

## Production gateway hardening

Use authentication and TLS whenever the gateway is reachable off-box. Example production-focused snippet:

```json
{
  "gateway": {
    "host": "0.0.0.0",
    "port": 8443,
    "auth": {
      "required": true,
      "required_token_header": "X-API-Key",
      "token": "change-me"
    },
    "rate_limit": {
      "enabled": true,
      "max_requests": 60,
      "window_seconds": 60
    },
    "tls": {
      "enabled": true,
      "key_store_path": "/etc/jclaw/gateway.p12",
      "key_store_password": "change-me",
      "key_manager_password": "change-me",
      "key_store_type": "PKCS12",
      "protocol": "TLSv1.3"
    }
  }
}
```

Run behind a reverse proxy if preferred, but keep `gateway.auth.required=true` and set a non-empty token even for loopback bindings.
Set `gateway.allow_insecure_http=true` only for trusted lab environments. If you front the service with a proxy/load balancer, enable `gateway.trust_proxy=true` so rate limiting and logging use `X-Forwarded-For`.

## 1) Installation and build

### Prerequisites
- Java 21+
- Maven 3.9+

### Build

```bash
mvn clean package
```

Result: `target/JClaw-0.0.1.jar`

## 2) First-time setup

```bash
java -jar target/JClaw-0.0.1.jar onboard
```

This creates:

- `~/.jclaw/config.json`
- `~/.jclaw/policy.json`
- `~/.jclaw/workspace/` from template files

If config already exists, onboard prompts before overwrite.

After first setup, verify:

- `status` prints the resolved workspace/config paths.
- `state/state.json` appears after first message or session write.
- `heartbeat.log` appears only after heartbeat runs.

### Optional workspace migration

```bash
java -jar target/JClaw-0.0.1.jar migrate
```

Useful for moving from older `~/.openclaw` layout.

Options:

- `--dry-run`
- `--force`
- `--config-only`
- `--workspace-only`
- `--source-home <path>` (default `~/.openclaw`)
- `--target-home <path>` (default `~/.jclaw`)
- `--source-home` can also be passed as `--openclaw-home`
- `--target-home` can also be passed as `--jclaw-home`

---

## 3) Common command guide

General syntax:

```bash
java -jar target/JClaw-0.0.1.jar <command> [subcommand|options]
```

If unknown command is passed, usage is printed.

| Command | Purpose |
|---|---|
| `onboard` | Generate default config and workspace templates |
| `status` | Print resolved runtime config summary |
| `agent` | Run direct assistant (one-shot or interactive) |
| `gateway` | Start gateway + channels + cron + heartbeat |
| `cron` | Manage scheduled jobs |
| `skills` | Install/list/remove/search skills |
| `audit` | Verify tool audit logs |
| `auth` | Manage provider auth metadata |
| `migrate` | Copy legacy config/workspace to new location |
| `version` | Show version (`--version`, `-v` aliases also available) |

### `agent`

```bash
# One-shot
java -jar target/JClaw-0.0.1.jar agent -m "Tell me today's summary"

# Interactive
java -jar target/JClaw-0.0.1.jar agent

# Named session (persists in workspace/sessions)
java -jar target/JClaw-0.0.1.jar agent -s cli:work --debug

# options
--message, -m       one message then exit
--session, -s       explicit session id (default `cli:default`)
--debug, -d         enable debug logging
```

### `gateway`

```bash
# Start full gateway runtime
java -jar target/JClaw-0.0.1.jar gateway --debug
```

Gateway options:

- `--debug`, `-d`

`gateway` starts:

- HTTP endpoints (see API section below)
- Message bus
- Cron and heartbeat
- Enabled channels (Telegram, Discord, Slack, WhatsApp) from config
- Optional Groq-backed transcription binding for inbound voice media

JClaw gateway can serve plain HTTP or optional in-process HTTPS with Javalin/TLS (when `gateway.tls.enabled` is true).
HTTPS is preferred in network-exposed environments; otherwise, keep it behind a TLS-terminating reverse proxy and restrict access.
Use `--allow-insecure-http` (or `gateway.allow_insecure_http=true`) only for trusted lab scenarios.
Tune `gateway.bus.inbound_capacity` / `outbound_capacity` to your traffic profile (defaults 100/100).

### `cron`

```bash
# List jobs
java -jar target/JClaw-0.0.1.jar cron list

# Add a message job
java -jar target/JClaw-0.0.1.jar cron add --name daily-check --message "What should I do today?" --every 86400

# Add a command job
java -jar target/JClaw-0.0.1.jar cron add -n backup -c "echo backup done" --at 7200

# Optional delivery
java -jar target/JClaw-0.0.1.jar cron add -n alert --message "ping" --every 3600 --deliver --channel telegram --to @user

# Remove or toggle jobs
java -jar target/JClaw-0.0.1.jar cron remove <id>
java -jar target/JClaw-0.0.1.jar cron enable <id>
java -jar target/JClaw-0.0.1.jar cron disable <id>
```

Cron flags:

- `--name`, `-n` (required)
- `--message`, `-m` or `--command`, `-c` (required)
- scheduling: `--at <seconds>`, `--every <seconds>` (or `-e`), `--cron <expr>` (one only)
- `--deliver` (send job output back by channel; default: disabled)
- `--channel <name>` (for deliver)
- `--to <id>` (for deliver)
- `--delete-after-run` (only with `--at`)

### `status`

```bash
java -jar target/JClaw-0.0.1.jar status
```

Shows effective config location, workspace paths, provider auth status, enabled channels, heartbeat file, and cron store path.

### `auth`

```bash
# list persisted credentials
java -jar target/JClaw-0.0.1.jar auth status

# login with explicit token
java -jar target/JClaw-0.0.1.jar auth login --provider openai --token <token> --method token

# OpenAI OAuth using browser
java -jar target/JClaw-0.0.1.jar auth login --provider openai

# OpenAI OAuth in headless mode
java -jar target/JClaw-0.0.1.jar auth login --provider openai --device-code

# clear one provider or all providers
java -jar target/JClaw-0.0.1.jar auth logout --provider openai
java -jar target/JClaw-0.0.1.jar auth logout
```

Supported providers: `anthropic`, `openai`, `openrouter`, `groq`, `zhipu`, `gemini`, `vllm`, `nvidia`.
`github_copilot` is configured in `config.json` and does not use `auth login` at this time.

`auth login` for OpenAI defaults to OAuth flow when no token is passed.

### `skills`

```bash
java -jar target/JClaw-0.0.1.jar skills list
java -jar target/JClaw-0.0.1.jar skills install skanga/jclaw-skills/weather
java -jar target/JClaw-0.0.1.jar skills remove weather
java -jar target/JClaw-0.0.1.jar skills search
java -jar target/JClaw-0.0.1.jar skills audit
java -jar target/JClaw-0.0.1.jar skills audit --json
java -jar target/JClaw-0.0.1.jar skills show <skill-name>
java -jar target/JClaw-0.0.1.jar skills install-builtin
java -jar target/JClaw-0.0.1.jar skills list-builtin
```

Runtime skill usage:

- Installed skills are not activated by reading `SKILL.md` alone.
- To use a skill during an agent run, the model must call `use_skill` with the skill name.
- Activation applies to the current assistant tool-execution turn.
- Use `clear_skill` to drop the active skill early.
- Later assistant turns must call `use_skill` again if they still need that skill's declared capabilities.
- Both remote installs and builtin installs are gated by manifest validation and the skill security scan.

### `audit`

```bash
java -jar target/JClaw-0.0.1.jar audit verify
java -jar target/JClaw-0.0.1.jar audit verify /path/to/tool-audit.jsonl
```

Remote `skills install` and `skills install-builtin` both validate `manifest.json` and scan skill content before writing it into the workspace. High-severity findings such as dangerous shell bootstrap patterns block installation.
`skills audit` prints findings by default, supports `--json` for machine-readable output, and fails when blocking findings are present.
`audit verify` fails when the audit chain is broken or tampered with.

CLI exit codes:

- `0`: success
- `2`: argument or validation error, including invoking `jclaw` with no command
- `3`: command failure
- `4`: security or audit blocking failure
- `5`: startup failure

Security-sensitive command handlers should raise `CliSecurityFailureException` for policy denials, audit tampering, and skill admission-control blocks. Wrapped causes are still classified as exit code `4`.

### `gateway` API reference

With gateway running:

- `GET /health`
- `GET /admin/status`
- `GET /agent/status`
- `GET /version`
- `POST /agent/message`
- `WS /ws`

#### `GET /health`

Unauthenticated liveness check. Returns:

```json
{ "status": "ok" }
```

#### `GET /admin/status`

Operational status for deployment checks. Requires gateway authentication/rate limiting.

Includes:

- `status` (`running`)
- inbound/outbound queue depth
- provider connectivity
- active websocket session count

#### `POST /agent/message`

- Async accept path.
- Request body:

```json
{
  "message": "hello",
  "session": "optional-session-id"
}
```

- Response: `202 Accepted` with a lightweight acknowledgment.

#### `/ws`

Send JSON message:

```json
{
  "type": "message",
  "message": "hello",
  "session": "ws:my-session"
}
```

Supports ping/pong messages.

Auth for gateway routes is required when binding to non-loopback addresses (for example `0.0.0.0`, `example.com`, or public IPv4/IPv6). For loopback-only binds (for example `127.0.0.1` / `localhost`), auth is optional only when `gateway.auth.required` is unset; the sample configuration enables auth by default.

- default header is `X-API-Key`
- configurable via `gateway.auth.required_token_header`
- default can be explicitly enabled/disabled with `gateway.auth.required` (defaults to required on non-loopback hosts, optional on loopback-only hosts)
- if header is `Authorization`, `Bearer` values are accepted and stripped
- `/health` remains public; all other HTTP endpoints require auth when auth is enabled.

Rate limiting is configurable at `gateway.rate_limit` and applies to HTTP routes.

#### CORS

All gateway endpoints reject requests that carry an `Origin` header (HTTP 403, WebSocket close). The gateway is designed for programmatic clients — CLI, channel adapters, native apps — not browser-originated requests. Browsers send `Origin` on cross-origin fetches and WebSocket upgrades; native/server clients typically do not, so this check does not affect them. Browser clients are not a supported use case; if that changes, an origin allowlist would need to be added to config.

### `version`

```bash
java -jar target/JClaw-0.0.1.jar version
java -jar target/JClaw-0.0.1.jar --version
java -jar target/JClaw-0.0.1.jar -v
```

---

## 4) Configuration reference

Config file default: `~/.jclaw/config.json`
Policy file default: `~/.jclaw/policy.json` (optional workspace override: `<workspace>/.jclaw/policy.json`)

### Config construction (Java code)

`Config` is a Java record with a canonical constructor. To avoid fragile positional calls when the config schema evolves, prefer the helper methods below in Java code:

```java
Config config = Config.createDefault();
Config updated = config
    .withAgents(new Config.AgentsConfig(new Config.AgentDefaults(...)))
    .withChannels(new Config.ChannelsConfig(...))
    .withProviders(
        new Config.ProvidersConfig(
            updatedAnthropic,
            updatedOpenai,
            updatedOpenrouter,
            updatedGroq,
            updatedZhipu,
            updatedGemini,
            updatedVllm,
            updatedNvidia,
            updatedGithubCopilot
        )
    )
    .withGateway(new Config.GatewayConfig("127.0.0.1", 8080))
    .withTools(config.tools())
    .withAudit(new Config.AuditConfig(true, ".jclaw/tool-audit.jsonl"))
    .withHeartbeat(new Config.HeartbeatConfig(true, 30))
    .withDevices(new Config.DevicesConfig(false, false));
```

Any `null` you omit in intermediate steps is still normalized by `Config` canonical defaults. Use copy helpers in tests as well to keep fixture setup resilient.

Minimal provider-only update example:

```java
Config config = Config.createDefault();
Config updated = config.withProviders(
    new Config.ProvidersConfig(
        updatedAnthropic,
        updatedOpenai,
        openrouter,
        groq,
        zhipu,
        gemini,
        vllm,
        updatedNvidia,
        updatedGithubCopilot
    )
);
```

For empty provider blocks use:

```java
Config.ProvidersConfig.empty();
```

`ConfigLoader#createDefault()` now delegates to `Config.createDefault()`, and `Main` uses `config.withProviders(...)` for login/logout credential updates so new top-level fields only need one place when updating config reconstruction logic.

### Base scaffold

```json
{
  "agents": {
    "defaults": {
      "workspace": "~/.jclaw/workspace",
      "restrict_to_workspace": true,
      "provider": "anthropic",
      "model": "claude-3-5-sonnet-20241022",
      "max_tokens": 8192,
      "temperature": 0.7,
      "max_tool_iterations": 20
    }
  },
  "providers": {
    "anthropic": {
      "api_key": "your-anthropic-api-key",
      "api_base": "",
      "proxy": "",
      "auth_method": "token",
      "allow_dangerous_permissions": false
    },
    "openai": {
      "auth_method": "oauth",
      "oauth_client_id": "app-..."
    },
    "openrouter": {
      "api_key": ""
    },
    "github_copilot": {
      "api_base": "localhost:4321",
      "connect_mode": "grpc"
    }
  },
  "channels": {
    "telegram": {
      "enabled": false,
      "token": "",
      "proxy": "",
      "allow_from": []
    },
    "discord": {
      "enabled": false,
      "token": "",
      "allow_from": []
    },
    "slack": {
      "enabled": false,
      "bot_token": "",
      "app_token": "",
      "allow_from": []
    },
    "whatsapp": {
      "enabled": false,
      "bridge_url": "",
      "allow_from": []
    }
  },
  "tools": {
    "web": {
      "brave": {
        "enabled": true,
        "api_key": "your-brave-key",
        "max_results": 5
      },
      "duckduckgo": {
        "enabled": true,
        "max_results": 5
      }
    }
  },
  "audit": {
    "enabled": true,
    "path": ".jclaw/tool-audit.jsonl"
  },
  "heartbeat": {
    "enabled": true,
    "interval": 30
  },
  "gateway": {
    "host": "127.0.0.1",
    "port": 8080,
    "auth": {
      "token": "",
      "required": true,
      "required_token_header": "X-API-Key"
    },
    "rate_limit": {
      "enabled": false,
      "max_requests": 100,
      "window_seconds": 1
    },
    "tls": {
      "enabled": false,
      "protocol": "TLSv1.3",
      "key_store_path": "",
      "key_store_password": "",
      "key_manager_password": "",
      "key_store_type": "PKCS12"
    }
  },
  "devices": {
    "enabled": false,
    "monitor_usb": false
  }
}
```

### Agents

- `agents.defaults.workspace`: workspace path (`~` accepted)
- `restrict_to_workspace`: restricts file tools
- `provider`: active provider key (`anthropic`, `openai`, `openrouter`, `groq`, `zhipu`, `gemini`, `vllm`, `nvidia`, `github_copilot`)
- `model`: backend model name
- `max_tokens`: model max tokens
- `temperature`: completion temperature
- `max_tool_iterations`: max tool-use loop iterations before returning

### Providers

Common provider fields:

- `api_key`
- `api_base`
- `proxy`
- `auth_method` (`token` or `oauth` for compatible providers)
- `connect_mode` (used for copilot)
- `allow_dangerous_permissions` (set to `true` only if you explicitly trust CLI prompts and local filesystem)

Providers supported by config schema:

- `anthropic`
- `openai`
- `openrouter`
- `groq`
- `zhipu`
- `gemini`
- `vllm`
- `nvidia`
- `github_copilot`

`openai.auth_method` and `AuthStore` metadata drive OAuth behavior and token persistence in `~/.jclaw/auth.json`.

### Channels

Channel config block is `channels`:

- `telegram`: `enabled`, `token`, `proxy`, `allow_from`
- `discord`: `enabled`, `token`, `allow_from`
- `slack`: `enabled`, `bot_token`, `app_token`, `allow_from`
- `whatsapp`: `enabled`, `bridge_url`, `allow_from`

### Tools

- `tools.web.brave.enabled`, `tools.web.brave.api_key`, `tools.web.brave.max_results`
- `tools.web.duckduckgo.enabled`, `tools.web.duckduckgo.max_results`

Priority in tool selection: Brave (if enabled + api key) then DuckDuckGo.

### Audit

- `audit.enabled`: enable or disable per-tool execution audit logging.
- `audit.path`: filesystem path for JSONL log output (`.jclaw/tool-audit.jsonl` by default). Relative values resolve inside the active workspace.

Audit records include:
`session_key`, `tool`, `call_id`, `duration_ms`, `success`, `error`, `timestamp`, and `arguments`.
Arguments have safe redaction for `api_key`, `token`, and `password` values.

### Trust

Controls the context trust and provenance filtering system. **Disabled by default** — existing deployments require no changes.

- `trust.enabled`: master switch. When `false` all context parts are accepted regardless of scores.
- `trust.minimum_trust`: global trust floor `[0.0, 1.0]`. Parts below this threshold are excluded unless their category is in `required_categories`.
- `trust.channel_trust`: map of per-channel trust overrides, e.g. `{"discord": 0.75, "cli": 0.95}`.
- `trust.tool_trust`: map of per-tool trust overrides, e.g. `{"web_fetch": 0.50, "exec": 0.60}`.
- `trust.bootstrap_file_trust`: trust assigned to workspace bootstrap files (`AGENTS.md`, `SOUL.md`, etc.). Default 0.85. Use boxed value — explicit `0.0` is intentional, absence means use default.
- `trust.memory_trust`: trust assigned to long-term memory context. Default 0.70.
- `trust.excluded_provenances`: list of provenance prefix strings that are unconditionally blocked, e.g. `["tool_result:web_fetch", "bootstrap_file:USER.md"]`.
- `trust.required_categories`: list of categories that bypass the trust threshold (but not provenance exclusion). Defaults to `["system"]`.

See [Security and trust model](#11-security-and-trust-model) for full details and examples.

### Gateway

- `gateway.host`, `gateway.port`
- `gateway.auth.token`
- `gateway.auth.required`
- `gateway.auth.required_token_header`
- `gateway.rate_limit.enabled`, `gateway.rate_limit.max_requests`, `gateway.rate_limit.window_seconds`
- `gateway.max_websocket_connections`
- `gateway.tls.enabled`, `gateway.tls.key_store_path`, `gateway.tls.key_store_password`, `gateway.tls.key_manager_password`
- `gateway.tls.key_store_type`, `gateway.tls.protocol`

Note: when `gateway.tls.enabled` is false, HTTPS is expected to be handled by your reverse proxy or infrastructure layer.

### Heartbeat and devices

- `heartbeat.enabled` / `heartbeat.interval`
- `devices.enabled`, `devices.monitor_usb` are available in config and surfaced in model

### Environment variable overlay

All values can be overlaid with `JCLAW_` prefixed env vars.
Examples:

```bash
export JCLAW_AGENTS_DEFAULTS_MODEL=gpt-4o-mini
export JCLAW_AGENTS_DEFAULTS_TEMPERATURE=0.6
export JCLAW_CHANNELS_TELEGRAM_ENABLED=true
export JCLAW_CHANNELS_TELEGRAM_TOKEN=123456:ABC
export JCLAW_AUDIT_ENABLED=true
export JCLAW_AUDIT_PATH=.jclaw/tool-audit.jsonl
export JCLAW_PROVIDERS_ANTHROPIC_ALLOW_DANGEROUS_PERMISSIONS=true
export JCLAW_PROVIDERS_OPENAI_OAUTH_CLIENT_ID=app-...
export JCLAW_PROVIDERS_OPENAI_AUTH_METHOD=oauth
export JCLAW_PROVIDERS_GITHUB_COPILOT_CONNECT_MODE=grpc
export JCLAW_GATEWAY_AUTH_REQUIRED=true
export JCLAW_GATEWAY_TLS_ENABLED=true
export JCLAW_GATEWAY_TLS_KEY_STORE_PATH=/etc/ssl/my-gateway.p12
export JCLAW_GATEWAY_TLS_KEY_STORE_PASSWORD=super-secret
export JCLAW_GATEWAY_MAX_WEBSOCKET_CONNECTIONS=1000
export JCLAW_GATEWAY_RATE_LIMIT_ENABLED=true
export JCLAW_GATEWAY_RATE_LIMIT_MAX_REQUESTS=120
export JCLAW_GATEWAY_RATE_LIMIT_WINDOW_SECONDS=60
```

See code for full list (`JCLAW_<SECTION>_<FIELD>` mapping).

---

## 5) Provider backend examples

JClaw normalizes all providers through a shared request/response adapter so model selection and tool messages stay consistent.

### Claude through CLI

```json
{
  "agents": {
    "defaults": {
      "provider": "claude-code",
      "model": "claude-code"
    }
  }
}
```

Accepted provider aliases include `claude-cli`, `claude-code`, and `claudecode`.
For Claude CLI providers, keep `allow_dangerous_permissions` disabled unless you explicitly want unrestricted local command/file access.

### OpenAI / Codex (with OAuth)

```json
{
  "agents": {
    "defaults": {
      "provider": "openai",
      "model": "gpt-4o"
    }
  },
  "providers": {
    "openai": {
      "auth_method": "oauth",
      "oauth_client_id": "app-..."
    }
  }
}
```

Use `jclaw auth login --provider openai` (or `--device-code`) to store token metadata in `~/.jclaw/auth.json`.

### GitHub Copilot

```json
{
  "agents": {
    "defaults": {
      "provider": "github_copilot",
      "model": "gpt-4.1"
    }
  },
  "providers": {
    "github_copilot": {
      "api_base": "localhost:4321",
      "connect_mode": "grpc"
    }
  }
}
```

`connect_mode` can also be switched to HTTP depending on your local backend.

---

## 6) Tools exposed to the model

The active toolset depends on runtime context, but generally includes:

- `read_file`
- `write_file`
- `append_file`
- `edit_file`
- `list_dir`
- `exec`
- `web_search`
- `web_fetch`
- `transcribe_audio`
- `message`
- `cron`
- `spawn`
### Tool safety notes

- `read_file`, `write_file`, `append_file`, `edit_file`, `transcribe_audio`:
  - enforce `restrict_to_workspace` and validate resolved paths are inside workspace
  - use safe argument conversion and null-safe defaults for prompt fields
- `transcribe_audio` validates workspace-relative paths to avoid path traversal.
- `spawn` starts asynchronous tasks.
- `subagent` runs a delegated task in isolated registry context.
- `cron` lets the model create/manage scheduled jobs from conversations when available.
- `message` lets the model route outbound messages to a channel/chat target.
- `exec` is synchronous and constrained by runtime policy and command safety checks.
- `use_skill` explicitly activates an installed skill for the current assistant tool-execution turn.
- `clear_skill` explicitly clears the active skill scope before later tool calls in the same turn.

---

## 7) Runtime architecture at a glance

- `ConfigLoader` loads defaults, file overrides, and env overlays.
- `AgentLoop` handles prompt history, session state, tool loop, and summarization.
- `MessageBus` routes inbound/outbound messages across gateway/channels.
- `ChannelManager` manages Telegram, Discord, Slack, WhatsApp adapters.
- `CronService` handles schedule store, timers, execution lifecycle.
- `HeartbeatService` executes periodic checks.
- `StateManager` tracks last channel/chat for resumable routing.
- `ProviderFactory` resolves provider -> unified backend -> normalizes responses.

### Runtime lifecycle guarantees

- Gateway startup is atomic: if any service fails to start, in-flight services are stopped before process exit.
- Gateway shutdown is idempotent: repeated stop triggers (shutdown hook + finally block) collapse into one shutdown sequence.
- Gateway shutdown now coordinates service stop using explicit running flags, bus-closed state, and loop completion latches.
- Executors are explicitly shut down (`CronService`, `HeartbeatService`, tool/network executors, provider workers) during service stop.

---

## 8) Workspaces and files

Default workspace: `~/.jclaw/workspace`

Typical layout:

```text
~/.jclaw/workspace/
|-- AGENT.md
|-- IDENTITY.md
|-- SOUL.md
|-- USER.md
|-- HEARTBEAT.md
|-- sessions/                  # session history JSON
|-- state/
|   `-- state.json
|-- cron/
|   `-- jobs.json
|-- memory/
|   `-- MEMORY.md
|-- skills/
|   |-- github/
|   |-- skill-creator/
|   |-- summarize/
|   |-- tmux/
|   |-- weather/
|   `-- ...
`-- heartbeat.log
```

Auth metadata is stored in `~/.jclaw/auth.json`.

---

## 9) Testing and development workflow

Build and run tests:

```bash
mvn test

# target single suite
mvn test -Dtest=AgentSummarizationParityTest
```

The project is heavily test-backed around parser, providers, tools, gateways, auth flows, and cron.

Use focused tests for area-specific changes.

---

## 10) Troubleshooting

- `Config missing` error: run `jclaw onboard` first.
- Gateway returns 401: check `gateway.auth.token` and token header.
- Tool returns permission errors: verify `restrict_to_workspace` and path permissions.
- Channel messages not sent: ensure channel `enabled: true` and required credentials are present.
- Subagent / spawn missing: ensure provider credentials and token/tool budget are valid.
- Migration prompts `--force`: needed for non-interactive scripts.
- Tool argument parsing issues: if a model includes nested braces in tool JSON arguments, parsing and brace handling is normalized and preserved.
- `web_fetch` output formatting quirks: extractor now keeps structural line breaks before cleanup.
- Unexpected tool or backend behavior in production:
  - verify `status` output and enabled channel/provider flags
  - inspect logs for startup/shutdown hook messages
  - confirm `/tmp`/`java.io.tmpdir` is writable for transient files

Useful checks:

```bash
java -jar target/JClaw-0.0.1.jar status
java -jar target/JClaw-0.0.1.jar auth status
```

---

## 11) Security and trust model

JClaw runs with safe defaults. Changes that increase privilege are explicit:

- `agents.defaults.restrict_to_workspace` (default true in standard templates)
- `allow_dangerous_permissions` on provider config (default false)

### Runtime policy and persistence hardening

See [upgrade and recovery guidance](docs/HARDENING_UPGRADE.md) for filesystem policy enforcement, request-scoped budgets shared with child tasks, cron authorization/auditing, collision-resistant session and memory IDs, safe summarization, and independently verified audit segments. Back up persisted state before upgrading; older binaries do not automatically discover the new session filenames.

### Workspace boundaries

- File tools read/write only under workspace when restrictions are enabled.
- `transcribe_audio` validates and normalizes `file_path` to keep traversal attempts from escaping workspace.
- Message tool and media helpers follow workspace-aware resolution.

### Dangerous permissions

`allow_dangerous_permissions` allows broader local command/file surface. Enable it only for trusted local workflows and isolate credentials accordingly.

### CORS

Browser-originated requests are explicitly rejected. The gateway blocks any HTTP or WebSocket request carrying an `Origin` header. This is intentional — the gateway targets programmatic clients only. Native and server-side clients do not send `Origin` and are unaffected.

### Context trust filtering

JClaw assembles LLM context from many sources — system identity, workspace bootstrap files, long-term memory, session history, user messages from external channels, and tool results. Without filtering, an untrusted message arriving over WhatsApp influences the LLM identically to a system-generated identity prompt.

The context trust system assigns every piece of context a **provenance** (where it came from) and a **trust score** `[0.0, 1.0]` (how reliable it is). A configurable filter evaluates both before context reaches the model.

**Disabled by default.** Set `trust.enabled: true` to activate.

#### Default trust scores

| Source | Default trust |
|--------|--------------|
| System identity, heartbeat triggers | 1.0 (fixed) |
| CLI user input | 0.95 |
| Session metadata | 0.95 |
| Skills | 0.90 |
| Bootstrap files (`AGENTS.md`, `SOUL.md`, …) | 0.85 |
| Rolling summary | 0.9 − 0.1 × summarization rounds (floor 0.5) |
| Session history messages | 0.85 − 0.01 × hours old (floor 0.5) |
| Discord / Slack / Telegram input | 0.75 |
| Long-term memory | 0.70 |
| WhatsApp input | 0.70 |
| `exec` / `transcription` tool results | 0.60 |
| `web_search` tool results | 0.55 |
| `web_fetch` tool results | 0.50 |
| Unknown channel input | 0.50 |

#### Example: high-security mode

Exclude all web content and require a trust floor of 0.80:

```json
"trust": {
  "enabled": true,
  "minimum_trust": 0.80,
  "excluded_provenances": ["tool_result:web_fetch", "tool_result:web_search"],
  "required_categories": ["system"]
}
```

Effect: web fetch/search results are blocked unconditionally; memory (0.70) and old history messages are excluded by the threshold; system identity always passes as a required category; bootstrap files (0.85) pass the threshold.

#### Example: block a specific bootstrap file

```json
"trust": {
  "enabled": true,
  "excluded_provenances": ["bootstrap_file:USER.md"]
}
```

Effect: `USER.md` is excluded; all other bootstrap files are included normally.

#### Example: lower trust for a high-risk channel

```json
"trust": {
  "enabled": true,
  "minimum_trust": 0.60,
  "channel_trust": {
    "whatsapp": 0.55
  }
}
```

#### Filter semantics

The filter runs two checks in order:

1. **Provenance exclusion** — if the part's provenance starts with any string in `excluded_provenances`, the part is dropped unconditionally.
2. **Trust threshold** — if `trust < minimum_trust` and the part's category is not in `required_categories`, the part is dropped.

Provenance exclusion is checked before the required-category bypass. A provenance blocklist cannot be circumvented by allowlisting a category.

Excluded parts are logged at `INFO` level with their category, provenance, trust score, and the active threshold — providing a full audit trail.

Tool results generated during the active request loop are never filtered mid-loop to preserve the LLM tool-call/result contract. Trust scores are logged at `DEBUG` level for each tool execution.

For full architecture details see [`docs/SECURITY_AWARE_CONTEXT_MANAGEMENT.md`](docs/SECURITY_AWARE_CONTEXT_MANAGEMENT.md).

### Operational hygiene

- Prefer least-privilege API keys and tokens.
- Keep `~/.jclaw/auth.json`, workspace, and token stores on protected disk locations.
- Keep runtime artifacts (`tmp` paths, logs, message queues) writable by the service account only.

## 12) Logging and observability

JClaw uses Logback with environment-driven runtime settings in `src/main/resources/logback.xml`.

Base behavior:

- Console logs: concise, human-readable format, filtered by `JCLAW_CONSOLE_LEVEL` (defaults to `ERROR`).
- File logs: rolling text appender is defined at `INFO` level by default.

Available environment variables:

- `JCLAW_LOG_DIR` (default: `${user.home}/.jclaw/logs`)
- `JCLAW_LOG_LEVEL` (default: `INFO`) for normal text logging.
- `JCLAW_CONSOLE_LEVEL` (default: `ERROR`) controls console verbosity.
  - Set to `OFF` to send runtime logs to file only.

Example:

```bash
# Enable file + console text logs (default behavior)
export JCLAW_LOG_DIR="/var/log/jclaw"
export JCLAW_LOG_LEVEL="INFO"
export JCLAW_CONSOLE_LEVEL="ERROR"
```

Notes:

- In test runs, `src/test/resources/logback-test.xml` sets noisy classes (`GatewayCommand`, `AuthStore`, `HeartbeatService`) to `ERROR` and keeps test logs minimal.

## 13) Deployment and release notes

- Build: `mvn clean package`
- Run: `java -jar target/JClaw-0.0.1.jar ...`
- Standardize automation on jar `JClaw-0.0.1` naming.

## 14) Status

This repository is now at feature-complete level for:

- Core agent loop
- Unified providers (including Codex/OpenAI auth flow)
- Multi-channel gateway architecture
- Skills lifecycle management
- Cron, heartbeat, state, and auth metadata systems
- Spawn/subagent and session summarization

---

## Roadmap

- Advanced webhook/device integrations beyond built-in adapters
- Expanded built-in skill discovery and release workflow
- Additional provider adapters and richer moderation hooks

## Contributing

1. Fork the repository
2. Create a feature branch
3. Add tests for behavior changes
4. Open a pull request

## License

MIT License - see `LICENSE`.

### Console output normalization

CLI text now runs through a terminal sanitizer before display so users see stable output behavior:

- Curly quotes and common typographic quotes are normalized to plain ASCII variants.
- UTF-8/Latin-1 mojibake sequences are normalized so question-mark style artifacts do not appear.
- Control characters are stripped except for newline, carriage return, and tab.
- Extremely long assistant summary lines are truncated in the display layer with an ellipsis.

This sanitizer is for display only and does not alter raw tool result payloads.




