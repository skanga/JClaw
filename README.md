# JClaw - Personal AI Assistant

JClaw is an ultra-lightweight Java AI assistant with tool calling, scheduled tasks, stateful sessions, and optional multi-channel delivery.

## Overview

The project supports three execution modes:

- CLI agent mode for one-shot or interactive terminal use.
- Gateway mode for HTTP/WebSocket clients plus channel adapters.
- Background mode operations (cron, heartbeat, state tracking) integrated into agent/gateway runs.

Key capabilities include:

- LLM provider abstraction with a unified backend path.
- Rich tool support: file, shell, web search/fetch, cron, spawn/subagent, transcription.
- Cron and heartbeat scheduling.
- Multi-channel adapters for Telegram, Discord, Slack, and WhatsApp.
- Dynamic skill management (`install`, `list`, `search`, `remove`, `show`).
- OAuth/token credential workflows.
- Session persistence and resumable state for routing replies.
- Explicit runtime safeguards around file boundaries, cleanup, shutdown behavior, and thread lifecycle so long-running runs remain stable.

---

## 1) Installation and build

### Prerequisites
- Java 21+
- Maven 3.9+

### Build

```bash
mvn clean package
```

Result: `target/JClaw-0.0.1.jar`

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

## 2) First-time setup

```bash
java -jar target/JClaw-0.0.1.jar onboard
```

This creates:

- `~/.jclaw/config.json`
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
java -jar target/JClaw-0.0.1.jar skills show <skill-name>
java -jar target/JClaw-0.0.1.jar skills install-builtin
java -jar target/JClaw-0.0.1.jar skills list-builtin
```

### `gateway` API reference

With gateway running:

- `GET /health`
- `GET /agent/status`
- `GET /version`
- `POST /agent/message`
- `WS /ws`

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

Auth for gateway routes is optional. If `gateway.auth.token` is set:

- default header is `X-API-Key`
- configurable via `gateway.auth.required_token_header`
- if header is `Authorization`, `Bearer` values are accepted and stripped

Rate limiting is configurable at `gateway.rate_limit`.

### `version`

```bash
java -jar target/JClaw-0.0.1.jar version
java -jar target/JClaw-0.0.1.jar --version
java -jar target/JClaw-0.0.1.jar -v
```

---

## 4) Configuration reference

Config file default: `~/.jclaw/config.json`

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
      "auth_method": "oauth"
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
  "heartbeat": {
    "enabled": true,
    "interval": 30
  },
  "gateway": {
    "host": "0.0.0.0",
    "port": 8080,
    "auth": {
      "token": "",
      "required_token_header": "X-API-Key"
    },
    "rate_limit": {
      "enabled": false,
      "max_requests": 100,
      "window_seconds": 1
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

### Gateway

- `gateway.host`, `gateway.port`
- `gateway.auth.token`
- `gateway.auth.required_token_header`
- `gateway.rate_limit.enabled`, `gateway.rate_limit.max_requests`, `gateway.rate_limit.window_seconds`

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
export JCLAW_PROVIDERS_ANTHROPIC_ALLOW_DANGEROUS_PERMISSIONS=true
export JCLAW_PROVIDERS_OPENAI_AUTH_METHOD=oauth
export JCLAW_PROVIDERS_GITHUB_COPILOT_CONNECT_MODE=grpc
export JCLAW_GATEWAY_RATE_LIMIT_ENABLED=true
export JCLAW_GATEWAY_RATE_LIMIT_MAX_REQUESTS=120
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
      "auth_method": "oauth"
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
- `exec` is synchronous and intentionally constrained by provider/channel configuration.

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

### Workspace boundaries

- File tools read/write only under workspace when restrictions are enabled.
- `transcribe_audio` validates and normalizes `file_path` to keep traversal attempts from escaping workspace.
- Message tool and media helpers follow workspace-aware resolution.

### Dangerous permissions

`allow_dangerous_permissions` allows broader local command/file surface. Enable it only for trusted local workflows and isolate credentials accordingly.

### Operational hygiene

- Prefer least-privilege API keys and tokens.
- Keep `~/.jclaw/auth.json`, workspace, and token stores on protected disk locations.
- Keep runtime artifacts (`tmp` paths, logs, message queues) writable by the service account only.

## 12) Deployment and release notes

- Build: `mvn clean package`
- Run: `java -jar target/JClaw-0.0.1.jar ...`
- Standardize automation on jar `JClaw-0.0.1` naming.

## 13) Status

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

