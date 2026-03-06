# HTTP & LLM Transport Stack

## Overview
- Single HTTP stack across the project: **OkHttp** with a shared dispatcher/connection pool provided by `com.jclaw.util.OkHttpClients`.
- Response size protection everywhere via `HttpClientSupport.applyResponseLimits` (default cap: **2 MB**).
- Per-call overrides: use `OkHttpClients.withTimeouts(...)` or `withCallTimeout(...)` when stricter/looser timeouts are needed; otherwise reuse `OkHttpClients.pooledBuilder()` to stay on the shared pool.
- LangChain4j now runs on an OkHttp-backed adapter (`OkHttpLangChainClient/OkHttpLangChainClientBuilder`), not JDK HttpClient.

## Defaults
- Connect timeout: 30s; Read timeout: 60s; Call timeout: 120s (unless a class overrides).
- Redirects: disabled in `WebFetchTool`, otherwise OkHttp defaults apply.
- Response cap: 2,097,152 bytes (or tighter limits for media).

## Shared Helpers
- `OkHttpClients`  
  - `shared()` – pooled client with defaults and response cap.  
  - `pooledBuilder()` – reuse dispatcher/pool; customize timeouts/headers without duplicating pools.  
  - `withTimeouts(connect, read, call)` and `withCallTimeout(call)` – derive from pooled builder with caps reapplied.
- `HttpClientSupport`  
  - Adds response-size limiting interceptor.  
  - Supplies JDK body handler only for legacy callers (now unused in production).
- `HttpResponseReader`  
  - Safe body readers enforcing max-bytes for OkHttp `ResponseBody` or `InputStream`.

## Key Callers & Timeouts
- `HttpJsonClient` (provider backends): 30s connect, 60s read, 120s call; retries on 429/502/503 with backoff (250ms → max 2s).
- `WebFetchTool`: 60/60/60s, redirects off, max redirects = 5.
- `TranscriptionTool` & `voice/GroqTranscriber`: 30/60/120s multipart to Groq Whisper.
- Search providers (Brave, DDG): 10/10/10s.
- Channels:
  - WhatsApp (bridge WebSocket): readTimeout=0 (infinite), 30s connect cap.
  - Telegram: 30/60/120s, proxy configurable.
  - MediaDownloader: 30/60s, body capped to `MediaContract.MAX_MEDIA_FILE_BYTES`.

## Proxies
- Uniform parsing via `ProviderProxy.parse(String)` (e.g., `http://user:pass@host:port`, socks supported).  
- Applied to providers (OpenAI-compatible, Anthropic) through the OkHttp LangChain builder.  
- Channels/tools with explicit proxy support: Telegram (`proxy` string), HttpJsonClient (provider proxy).

## LangChain4j Wiring (OkHttp)
- Adapter: `OkHttpLangChainClientBuilder` implements LangChain `HttpClientBuilder`.
- Features:
  - Sync calls: map LangChain `HttpRequest` → OkHttp; non-2xx → `HttpException`.
  - SSE: uses LangChain parser; streams body via OkHttp call; fires `onOpen/onClose/onError`.
  - Multipart/form handled when LangChain request includes fields/files.
- Benefits: single pool, shared limits, proxy reuse, consistent logging/metrics hooks via OkHttp interceptors if added later.

## Error Handling & Retries
- Provider wrappers retry only on specific status codes (429/502/503) and LangChain `RetriableException`.
- WebFetchTool handles redirects up to 5 hops; returns structured error text on HTTP failure.
- MediaDownloader aborts when size exceeds media limit or download grows past cap.

## How to Extend
- New HTTP caller: start from `OkHttpClients.pooledBuilder()`, apply timeouts, then `HttpClientSupport.applyResponseLimits(...)`.
- New LangChain provider: use `OkHttpLangChainClientBuilder`, supply proxy if needed; avoid introducing new client pools.
