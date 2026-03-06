# Security-Aware Context Management Architecture

## Overview

JClaw assembles LLM context from many heterogeneous sources: system-generated identity,
workspace bootstrap files, long-term memory, session history, user messages from external
channels, and tool execution results. Without provenance tracking, all of these sources are
treated equally — an untrusted message arriving over WhatsApp influences the LLM identically
to a system-generated identity prompt.

The security-aware context management system introduces two orthogonal properties on every
piece of context:

- **Provenance** — a structured string identifying exactly where a piece of data came from
  (e.g. `bootstrap_file:SOUL.md`, `tool_result:web_fetch`, `user_input:discord`)
- **Trust score** — a float in `[0.0, 1.0]` indicating confidence in the reliability of that data

A configurable filter evaluates both properties before context reaches the LLM, allowing
operators to exclude untrusted or unwanted content at assembly time.

---

## Core Abstraction: `ContextPart`

Every discrete unit of context is represented as a `ContextPart`. The interface is **sealed**,
providing compile-time exhaustiveness checking across all context types.

```
com.jclaw.agent.context.ContextPart (sealed interface)
│
├── String provenance()   — origin descriptor, e.g. "tool_result:web_fetch"
├── double trust()        — [0.0, 1.0] reliability score
├── String content()      — the actual text content
└── String category()     — coarse grouping for filter rules
```

### Concrete Implementations

| Record | Provenance | Trust | Category |
|--------|-----------|-------|----------|
| `SystemIdentityPart` | `system_generated:identity` | 1.0 (fixed) | `system` |
| `BootstrapFilePart` | `bootstrap_file:{filename}` | configurable (default 0.85) | `bootstrap` |
| `SkillsPart` | `skills_loader` | 0.9 (fixed) | `skills` |
| `MemoryPart` | `memory_store:{type}` | configurable (default 0.70) | `memory` |
| `SessionMetadataPart` | `channel:{channel}` | 0.95 (fixed) | `session_metadata` |
| `SummaryPart` | `session_summary` | 0.9 − 0.1×rounds, floor 0.5 | `summary` |
| `HistoryMessagePart` | `session_history:{role}` | 0.85 − 0.01×hoursOld, floor 0.5 | `history` |
| `UserInputPart` | `user_input:{channel}` | configurable per channel | `user_input` |
| `ToolResultPart` | `tool_result:{toolName}` | configurable per tool | `tool_result` |
| `HeartbeatTriggerPart` | `cron_trigger` | 1.0 (fixed) | `heartbeat` |

All records with a caller-supplied `trust` parameter validate that it is within `[0.0, 1.0]`
in their compact constructors. Records with computed trust (`SummaryPart`,
`HistoryMessagePart`) apply mathematical floors and clamps to guarantee the same range.

---

## Trust Score Design

### Fixed Trust

Content generated entirely by the JClaw runtime is unconditionally trusted:

- **System identity** (`SystemIdentityPart`): The agent's name, current time, runtime
  environment, workspace paths, and tool list. JClaw generates this itself. Trust = 1.0.
- **Heartbeat trigger** (`HeartbeatTriggerPart`): A cron-scheduled internal event. Trust = 1.0.

### Configurable Trust

Sources whose trustworthiness depends on deployment context are configurable with
sensible defaults:

| Source | Default | Rationale |
|--------|---------|-----------|
| Bootstrap files | 0.85 | Local workspace files; high-trust but operator-controlled |
| Memory store | 0.70 | Agent-written; can accumulate errors over time |
| CLI user input | 0.95 | Direct local access implies trusted operator |
| Discord/Slack/Telegram input | 0.75 | Channel authentication varies |
| WhatsApp input | 0.70 | Bridge-based; slightly less controlled |
| Unknown channel input | 0.50 | Unrecognized origin |
| `read_file`/`write_file`/`list_dir` results | 0.90 | Deterministic local filesystem |
| `exec` results | 0.60 | Arbitrary command output; potentially manipulated |
| `web_fetch` results | 0.50 | External, untrusted content |
| `web_search` results | 0.55 | External search results |
| `transcription` results | 0.60 | Audio-to-text; inherently noisy |
| Unknown tools | 0.75 | Mid-range default for unrecognised tools |

### Computed Trust (Degradation Models)

Two part types compute trust dynamically based on data quality degradation:

**`SummaryPart` — summarization round decay**

Each time a session's history is condensed by the summarizer, information is lost through
lossy compression. The trust of a rolling summary degrades with each round:

```
trust = max(0.5, 0.9 − (summarizationRounds × 0.1))
```

| Rounds | Trust |
|--------|-------|
| 0 | 0.90 |
| 1 | 0.80 |
| 2 | 0.70 |
| 4+ | 0.50 (floor) |

The `summarizationRounds` counter is tracked in `SessionManager` and persisted in the
session JSON as `summarization_rounds`. It is incremented atomically each time
`setSummary()` is called.

**`HistoryMessagePart` — time-based decay**

Historical messages become less reliable as they age. Recent context is more trustworthy
than context from hours ago:

```
hoursOld = max(0, now − message.timestamp())  // clamped to avoid future-timestamp inflation
trust    = max(0.5, 0.85 − (hoursOld × 0.01))
```

| Age | Trust |
|-----|-------|
| 0 hours | 0.85 |
| 10 hours | 0.75 |
| 35 hours | 0.50 (floor) |

The clamp `max(0, hoursOld)` prevents clock-skew or test-fixture timestamps from
artificially inflating trust above the 0.85 baseline.

---

## The Filter Pipeline

Context assembly follows a strict three-stage pipeline inside `ContextBuilder`:

```
buildContextParts()  →  ContextFilter.filter()  →  assembleMessages()
        ↓                        ↓                         ↓
  List<ContextPart>       List<ContextPart>          List<Message>
  (all sources)            (accepted only)         (for LLM provider)
```

### Stage 1: `buildContextParts()`

Instantiates one `ContextPart` per discrete context source in assembly order:

```
1. SystemIdentityPart       — identity, time, runtime, workspace, tools
2. BootstrapFilePart×N     — one per bootstrap file present (AGENTS.md, SOUL.md, …)
3. SkillsPart               — available skills summary
4. MemoryPart               — long-term memory context
5. SessionMetadataPart      — channel and chat ID
6. SummaryPart              — rolling summary (if present)
7. HistoryMessagePart×N    — one per historical message
8. UserInputPart            — current user message
   (or HeartbeatTriggerPart — for cron-triggered requests)
```

Note: bootstrap files are individually wrapped (one `BootstrapFilePart` per file) rather
than merged into a single block. This allows provenance rules to target individual files —
e.g. excluding `SOUL.md` without affecting `AGENTS.md`.

### Stage 2: `ContextFilter.filter()`

For each part, two checks are applied in order:

```
1. Provenance exclusion (unconditional block)
   └─ If part.provenance() starts with any excluded prefix → DROP

2. Trust threshold (conditional block)
   └─ If part.trust() < policy.minimumTrust()
      AND part.category() not in requiredCategories → DROP

3. Otherwise → ACCEPT
```

**Key ordering property**: Provenance exclusion is checked before the required-category
bypass. A part whose category is in `requiredCategories` but whose provenance is in
`excludedProvenances` is still dropped. A provenance blocklist cannot be circumvented by
category allowlisting. This is the correct security semantics for a deny-first policy.

Excluded parts are logged at `INFO` level with their category, provenance, trust score, and
the active threshold — providing a complete audit trail of what was filtered and why.

### Stage 3: `assembleMessages()`

Converts accepted `ContextPart` instances back to the `List<Message>` format expected by
LLM providers:

- Parts in categories `{system, bootstrap, skills, memory, session_metadata, summary}` are
  **merged** into a single `Message("system", …)` with `\n\n---\n\n` separators, matching
  the historical system-prompt format.
- `HistoryMessagePart` instances yield their wrapped `Message` directly, preserving
  `toolCalls`, `toolCallId`, `role`, and `timestamp`.
- `UserInputPart` and `HeartbeatTriggerPart` become `Message("user", content)`.

---

## `TrustPolicy`

`TrustPolicy` is an immutable record holding all filtering parameters. It is constructed
once at startup from config and passed to `ContextBuilder`.

```java
record TrustPolicy(
    double              minimumTrust,         // global threshold [0.0, 1.0]
    Map<String,Double>  channelTrust,         // per-channel overrides
    Map<String,Double>  toolTrust,            // per-tool overrides
    double              bootstrapFileTrust,   // default for bootstrap files
    double              memoryTrust,          // default for memory parts
    Set<String>         excludedProvenances,  // provenance prefixes to always block
    Set<String>         requiredCategories    // categories that bypass the threshold
)
```

Two factory methods:

- `TrustPolicy.permissive()` — threshold 0.0, empty maps/sets. Accepts everything. This
  is the default when trust filtering is disabled.
- `TrustPolicy.fromConfig(TrustConfig)` — builds from the `trust` section of `config.json`.
  Returns permissive if `enabled: false`.

The internal maps and sets are defensively copied via `Map.copyOf()` / `Set.copyOf()` to
prevent mutation after construction.

---

## Configuration

Trust filtering is controlled by the `trust` section in `config.json`. It is **disabled by
default**, preserving identical behaviour for existing deployments.

```json
"trust": {
  "enabled": false,
  "minimum_trust": 0.0,
  "channel_trust": {
    "cli":      0.95,
    "discord":  0.75,
    "slack":    0.75,
    "telegram": 0.75,
    "whatsapp": 0.70
  },
  "tool_trust": {
    "web_fetch":   0.50,
    "web_search":  0.55,
    "exec":        0.60,
    "transcription": 0.60,
    "read_file":   0.90,
    "write_file":  0.90,
    "list_dir":    0.90
  },
  "bootstrap_file_trust": 0.85,
  "memory_trust": 0.70,
  "excluded_provenances": [],
  "required_categories": ["system"]
}
```

### Key Configuration Fields

| Field | Effect |
|-------|--------|
| `enabled` | Master switch. When `false`, all context is accepted regardless of other settings. |
| `minimum_trust` | Global trust floor. Parts below this are excluded unless their category is in `required_categories`. |
| `channel_trust` | Per-channel trust overrides. Keys are channel names (`cli`, `discord`, etc.). |
| `tool_trust` | Per-tool trust overrides. Keys are tool names (`web_fetch`, `exec`, etc.). |
| `bootstrap_file_trust` | Trust assigned to all bootstrap files (`null` = use default 0.85). |
| `memory_trust` | Trust assigned to memory context (`null` = use default 0.70). |
| `excluded_provenances` | List of provenance prefixes that are unconditionally blocked. |
| `required_categories` | Categories that bypass the trust threshold (but not provenance exclusion). |

`bootstrap_file_trust` and `memory_trust` use a **boxed `Double`** type. This allows an
operator to explicitly set a value of `0.0` (meaning "block all bootstrap files via the
threshold") without the config parser silently overriding it with the default.

### Example: High-Security Mode

Exclude all web content and require a trust floor of 0.80:

```json
"trust": {
  "enabled": true,
  "minimum_trust": 0.80,
  "excluded_provenances": ["tool_result:web_fetch", "tool_result:web_search"],
  "required_categories": ["system"]
}
```

Effect:
- Web fetch/search results are blocked unconditionally (provenance rule)
- Memory (trust 0.70) is excluded (below 0.80 threshold)
- Old history messages (trust < 0.80) are excluded (time decay)
- System identity (trust 1.0) always passes (required category)
- Bootstrap files (trust 0.85) pass the threshold

### Example: Block a Specific Bootstrap File

```json
"trust": {
  "enabled": true,
  "excluded_provenances": ["bootstrap_file:USER.md"]
}
```

Effect: `USER.md` is excluded; all other bootstrap files are included.

---

## Integration Points

### `AgentLoop` → `ContextBuilder`

`AgentLoop` constructs a `TrustPolicy` from config at startup and passes it to
`ContextBuilder`:

```
Config.trust()
    → TrustPolicy.fromConfig()
    → ContextBuilder(workspace, toolRegistry, trustPolicy)
```

For each request, `AgentLoop` fetches the real `summarizationRounds` from `SessionManager`
and passes it to `buildMessages()` so `SummaryPart` reflects the actual trust degradation.

For heartbeat/cron requests, `AgentLoop` calls `buildHeartbeatMessages()` instead of
`buildMessages()`, which substitutes a `HeartbeatTriggerPart` (trust 1.0) for the
`UserInputPart`.

For tool results during the LLM iteration loop, `AgentLoop` logs the trust score of each
tool at `DEBUG` level using `trustPolicy.toolTrustFor(toolName)`. Tool results in the
current request are **never filtered mid-loop** — doing so would break the tool call/result
contract that LLM providers require (every tool call ID must have a corresponding result).
Trust scores apply to tool results loaded from persisted session history in future requests.

### `SessionManager` → Summarization Round Tracking

`SessionManager` tracks `summarizationRounds` as a persistent counter per session:

- Stored in `SessionState` (in-memory) and `SessionSnapshot` (persisted JSON as
  `summarization_rounds`)
- Incremented automatically inside `setSummary()` each time the session is condensed
- Loaded from disk with zero-default for legacy sessions that pre-date this field
- Exposed via `getSummarizationRounds(sessionKey)`

### Backward Compatibility

When `trust.enabled` is `false` (the default), `TrustPolicy.fromConfig()` returns
`TrustPolicy.permissive()` — a policy with threshold 0.0 and empty exclusion sets.
`ContextFilter.filter()` with a permissive policy accepts every part unchanged.
`assembleMessages()` then produces a `List<Message>` byte-identical to the pre-feature
output. Existing deployments require no configuration changes.

---

## Data Flow Diagram

```
Incoming request (user message or cron trigger)
│
▼
AgentLoop.processDirect() / processHeartbeat()
├── sessionManager.getMessages(sessionKey)         → List<Message> history
├── sessionManager.getSummary(sessionKey)           → String summary
└── sessionManager.getSummarizationRounds(key)      → int rounds
│
▼
ContextBuilder.buildMessages(history, summary, rounds, userMessage, sessionKey)
│                      [or buildHeartbeatMessages()]
│
├── buildContextParts()
│   ├── SystemIdentityPart          trust=1.0
│   ├── BootstrapFilePart×N        trust=config.bootstrapFileTrust (default 0.85)
│   ├── SkillsPart                  trust=0.9
│   ├── MemoryPart                  trust=config.memoryTrust (default 0.70)
│   ├── SessionMetadataPart         trust=0.95
│   ├── SummaryPart                 trust=max(0.5, 0.9 - rounds×0.1)
│   ├── HistoryMessagePart×N       trust=max(0.5, 0.85 - hoursOld×0.01)
│   └── UserInputPart               trust=policy.channelTrustFor(channel)
│       [or HeartbeatTriggerPart    trust=1.0]
│
├── ContextFilter.filter(parts)
│   ├── DROP if provenance matches excludedProvenances prefix  ← logged
│   ├── DROP if trust < minimumTrust AND category not required ← logged
│   └── ACCEPT otherwise
│
└── assembleMessages(filteredParts)
    ├── system-category parts → joined into Message("system", …)
    ├── HistoryMessagePart    → original Message (role/toolCalls preserved)
    └── UserInputPart         → Message("user", content)
│
▼
List<Message>  →  LLMProvider.generate()
```

---

## Package Structure

```
com.jclaw.agent.context/
├── ContextPart.java             — sealed interface
├── SystemIdentityPart.java      — fixed trust 1.0
├── BootstrapFilePart.java       — configurable trust, per-file
├── SkillsPart.java              — fixed trust 0.9
├── MemoryPart.java              — configurable trust
├── SessionMetadataPart.java     — fixed trust 0.95
├── SummaryPart.java             — computed: decays per summarization round
├── HistoryMessagePart.java      — computed: decays with message age
├── UserInputPart.java           — configurable trust per channel
├── ToolResultPart.java          — configurable trust per tool
├── HeartbeatTriggerPart.java    — fixed trust 1.0
├── TrustPolicy.java             — immutable filter parameters + channel/tool defaults
└── ContextFilter.java           — applies provenance and trust rules
```
