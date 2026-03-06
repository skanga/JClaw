# Provider Configuration (OpenAI-Compatible & Anthropic)

## OpenAI-Compatible Provider
- Class: `com.jclaw.providers.OpenAICompatibleProvider`
- Required: `providers.openai.api_key`
- Optional:
  - `providers.openai.api_base` (defaults to `https://api.openai.com/v1`)
  - Proxy: `providers.openai.proxy` (string; http/https/socks), applied to shared OkHttp client
  - Model: `providers.openai.model` (defaults to `gpt-4o-mini`)
  - Max tokens: `providers.openai.max_tokens`
  - Temperature: `providers.openai.temperature`
- Behavior:
  - Uses OkHttp-backed LangChain client with shared pool/limits.
  - Retries 429/502/503 with backoff (250ms -> 2s).
  - Uses `max_completion_tokens` for models containing `glm` or `o1`; otherwise `max_tokens`.

## Anthropic Provider
- Class: `com.jclaw.providers.AnthropicProvider`
- Required: `providers.anthropic.api_key`
- Optional:
  - `providers.anthropic.api_base` (default Anthropic v1)
  - Proxy: `providers.anthropic.proxy` (http/https/socks)
  - Model: `providers.anthropic.model` (default `claude-3-5-sonnet-20241022`)
  - Max tokens, temperature
- Dynamic token mode: constructor accepts `TokenSource` for refreshed tokens; rebuilds model when token changes.
- Transport: OkHttp-backed LangChain client (shared pool, response limits).

## Proxy Format
- Examples:
  - `http://127.0.0.1:8080`
  - `socks5://user:pass@10.0.0.5:1080`
- Parsed by `ProviderProxy.parse(String)`; applied as Java `Proxy` to the OkHttp client.

## Timeouts & Limits
- Defaults from `OkHttpClients`: connect 30s, read 60s, call 120s; 2 MB response cap unless tightened by caller.

## Error Handling
- Retryable: HTTP 429/502/503 and LangChain `RetriableException`.
- Non-retryable: immediately returned as `LLMResponse` error with message redaction handled by caller.

## How to Add Another Provider (pattern)
1. Build LangChain model with `OkHttpLangChainClientBuilder` (apply proxy if configured).
2. Apply per-provider defaults (model name, tokens, temperature).
3. Add retry/backoff only for known transient statuses; keep shared response-size limits.
4. Expose config keys under `providers.<name>.*` with sensible defaults.
