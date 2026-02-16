# 🦞 JClaw - Personal AI Assistant

JClaw is a Java port of [picoclaw](https://github.com/sipeed/picoclaw), an ultra-lightweight personal AI agent with tool use, multi-channel support, and scheduled tasks.

## Features

### Core Capabilities
- 🤖 **LLM Integration** - Claude via langchain4j (Anthropic, OpenAI, etc.)
- 🛠️ **Tool System** - Filesystem, shell, web search, web fetch
- 💬 **Session Management** - Persistent conversation history
- 📅 **Cron Scheduling** - One-time and recurring tasks
- 💓 **Heartbeat Service** - Proactive periodic checks
- 🔍 **Web Tools** - Brave Search API + DuckDuckGo fallback
- 🌐 **Web Fetch** - HTML to text extraction

### Tools Available
- **Filesystem**: `read_file`, `write_file`, `list_dir`
- **Shell**: `exec` (with safety guards)
- **Web**: `web_search`, `web_fetch`
- **Future**: Skills system for extensibility

### Architecture
- **Modern Java 21** with records, pattern matching, virtual threads
- **Maven** build system
- **langchain4j** for LLM integration
- **Jackson** for JSON
- **OkHttp** for HTTP
- **SLF4J + Logback** for logging

## Installation

### Prerequisites
- Java 21 or later
- Maven 3.9+

### Build
```bash
mvn clean package
```

This creates a fat JAR at `target/jclaw-1.0.0-SNAPSHOT.jar`

## Quick Start

### 1. Initialize
```bash
java -jar target/jclaw-1.0.0-SNAPSHOT.jar onboard
```

This creates:
- `~/.jclaw/config.json` - Configuration
- `~/.jclaw/workspace/` - Workspace with templates

### 2. Configure API Key
Edit `~/.jclaw/config.json` and add your API key:

```json
{
  "providers": {
    "anthropic": {
      "api_key": "your-api-key-here"
    }
  }
}
```

Get API keys at:
- [Anthropic](https://console.anthropic.com/)
- [OpenRouter](https://openrouter.ai/keys) (for multiple providers)

### 3. Chat
```bash
# One-shot message
java -jar target/jclaw-1.0.0-SNAPSHOT.jar agent -m "What's the weather in Tokyo?"

# Interactive mode
java -jar target/jclaw-1.0.0-SNAPSHOT.jar agent

# With session
java -jar target/jclaw-1.0.0-SNAPSHOT.jar agent -s mysession
```

## Configuration

The config file at `~/.jclaw/config.json` controls all settings:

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
      "api_key": "your-key"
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
  }
}
```

Environment variable overrides are applied after file load, matching PicoClaw-style overlay behavior.
Supported prefixes:
- `JCLAW_` (preferred)
- `PICOCLAW_` (compatibility alias)

Example:
```bash
export JCLAW_AGENTS_DEFAULTS_MODEL=gpt-4o-mini
export JCLAW_PROVIDERS_OPENAI_API_KEY=your-openai-key
java -jar target/jclaw-1.0.0-SNAPSHOT.jar agent -m "hello"
```

### Unified Provider Backends
JClaw now uses a shared provider orchestration path for:
- `claude-cli` / `claude-code` / `claudecode`
- `openai` with `auth_method: oauth|token` (routes to Codex backend)
- `github_copilot` / `copilot`

`UnifiedBackendProvider` normalizes messages/tools/options once, calls a backend adapter (`ClaudeCodeBackend`, `CodexBackend`, `GitHubCopilotBackend`), then maps responses back to the core `LLMProvider` format.

#### Claude Code (CLI) example
```json
{
  "agents": {
    "defaults": {
      "provider": "claude-cli",
      "model": "claude-code"
    }
  }
}
```

#### Codex via OpenAI auth_method example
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

Store token metadata for Codex selection:
```bash
java -jar target/jclaw-1.0.0-SNAPSHOT.jar auth login --provider openai --token <token> --method oauth --account-id <chatgpt-account-id>
```

#### GitHub Copilot example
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

## Workspace Structure

```
~/.jclaw/workspace/
├── AGENT.md          # Agent identity
├── IDENTITY.md       # Personality definition
├── SOUL.md          # Core values
├── USER.md          # User preferences
├── HEARTBEAT.md     # Periodic tasks
├── memory/          # Persistent memory
│   └── MEMORY.md
├── sessions/        # Conversation history
├── skills/          # Custom skills
│   ├── github/
│   ├── weather/
│   └── ...
└── heartbeat.log    # Heartbeat execution log
```

## Development

### Project Structure
```
src/main/java/com/jclaw/
├── agent/           # Agent loop
├── bus/            # Message bus
├── cli/            # CLI interface
├── config/         # Configuration
├── cron/           # Scheduling
├── heartbeat/      # Heartbeat service
├── providers/      # LLM providers
├── session/        # Session management
└── tools/          # Tool implementations
```

### Running Tests
```bash
mvn test

# Specific test
mvn test -Dtest=WebSearchToolTest
```

### Code Style
- Use Java 21 features (records, pattern matching, text blocks)
- Follow TDD: test first, then implement
- Keep it simple - avoid over-engineering

## Roadmap

### Completed ✅
- [x] Project foundation
- [x] Configuration system
- [x] Tool system (filesystem, shell, web)
- [x] Session management
- [x] LLM provider integration
- [x] Agent loop
- [x] CLI interface
- [x] Message bus
- [x] Cron scheduling
- [x] Heartbeat service

### Planned 🚧
- [ ] Skills system (dynamic loading)
- [ ] State management
- [ ] Multi-channel support (Telegram, Discord)
- [ ] Gateway service
- [ ] Advanced tool calling (spawn, subagent)
- [ ] Context summarization
- [ ] OAuth authentication

## Comparison with picoclaw

JClaw is a faithful port of picoclaw with Java-specific enhancements:

| Feature | picoclaw (Go) | JClaw (Java) |
|---------|---------------|--------------|
| Language | Go 1.23 | Java 21 |
| Data | Structs | Records |
| Concurrency | Goroutines | Virtual Threads |
| LLM | Direct API | langchain4j |
| JSON | encoding/json | Jackson |
| Build | Go modules | Maven |
| Packaging | Single binary | Fat JAR |

## Contributing

Contributions welcome! Please:
1. Fork the repository
2. Create a feature branch
3. Write tests
4. Submit a pull request

## License

MIT License - see LICENSE file for details

## Acknowledgments

- Based on [picoclaw](https://github.com/sipeed/picoclaw) by Sipeed
- Inspired by [nanobot](https://github.com/HKUDS/nanobot)
- Built with [langchain4j](https://github.com/langchain4j/langchain4j)

## Links

- [picoclaw](https://github.com/sipeed/picoclaw) - Original Go implementation
- [langchain4j](https://github.com/langchain4j/langchain4j) - LLM framework
- [Claude](https://www.anthropic.com/claude) - AI assistant
