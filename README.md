# spring-llm-gateway: one safe front door to every LLM

[![CI](https://github.com/Softdev179/spring-llm-gateway/actions/workflows/ci.yml/badge.svg)](https://github.com/Softdev179/spring-llm-gateway/actions/workflows/ci.yml)

When every team in a bank calls OpenAI, Anthropic or an internal model directly, nobody can
answer basic questions: who is spending what, what happens when a provider goes down, and
did a customer's PAN just leave the building? This gateway sits between the bank's
applications and the LLM providers and answers all three.

It speaks the **OpenAI API**, so any OpenAI SDK works by changing one URL:

```python
from openai import OpenAI
client = OpenAI(base_url="http://localhost:8080/v1", api_key="demo-key-change-me-0001")
client.chat.completions.create(model="default", messages=[{"role": "user", "content": "Hi"}])
```

```mermaid
flowchart LR
  A[App with OpenAI SDK] -->|Bearer team key| G
  subgraph G[spring-llm-gateway]
    direction LR
    AU[Auth: key -> team] --> RL[Rate limit<br/>token bucket]
    RL --> BU[Daily budget]
    BU --> PII[PII masking]
    PII --> C{Cache<br/>temp 0}
    C -- miss --> RT[Route: try targets in order]
    RT --> CB[Circuit breaker<br/>per provider]
  end
  CB --> O[OpenAI-compatible<br/>OpenAI / Ollama / vLLM]
  CB --> AN[Anthropic<br/>format translated]
  CB --> M[Mock]
  G -. metrics .-> P[(Prometheus)]
```

## What it does

| Feature | How |
|---|---|
| **One API for all providers** | Clients use OpenAI's `/v1/chat/completions`; adapters translate to each provider (Anthropic's Messages API: system prompt, required `max_tokens`, `x-api-key`, content blocks, stop reasons) |
| **Routing with fallback** | A route alias (`default`) maps to ordered targets (`openai:gpt-4o-mini` → `anthropic:…` → `ollama:llama3.1:8b`). Timeouts, 429, 5xx and 401/403 fall through to the next; client errors (400) don't |
| **Circuit breaker** | After 3 consecutive failures a provider is skipped for 30 s, then one trial request decides whether to close it |
| **Rate limiting** | Token bucket per team (bursts allowed, steady rate enforced), `429` with `Retry-After` |
| **Budgets and cost tracking** | Per-model prices; per-team daily spend; requests refused *before* sending when they could exceed the budget; `GET /v1/usage` |
| **PII masking** | PAN, Aadhaar, card (Luhn-checked), IFSC, phone, email and account numbers masked before anything leaves the gateway |
| **Caching** | Exact-match LRU cache with TTL, only for `temperature: 0` requests |
| **Access control** | API keys stored as SHA-256 hashes; teams can be limited to certain routes |
| **Observability** | Micrometer metrics (requests, tokens, cost, upstream latency p50/p95/p99, PII counts), one structured log line per request with a request id, never the prompt text |

Gateway details are returned in headers so the body stays exactly OpenAI-shaped:
`X-Gateway-Provider`, `X-Gateway-Upstream-Model`, `X-Gateway-Cache`, `X-Gateway-Cost-Usd`,
`X-Gateway-Attempts`, `X-Gateway-Pii-Masked`, `X-Request-Id`.

## Run it

Requires JDK 21 and Maven (or Docker).

```bash
mvn verify                 # unit tests + HTTP tests against fake OpenAI/Anthropic servers
mvn spring-boot:run        # starts on :8080 with the "demo" route (mock provider, no keys needed)

curl localhost:8080/v1/chat/completions \
  -H 'Authorization: Bearer demo-key-change-me-0001' -H 'Content-Type: application/json' \
  -d '{"model":"demo","messages":[{"role":"user","content":"My PAN is ABCDE1234F"}]}' -i
```

The mock echoes what it received, so you can see `My PAN is <PAN>` in the reply and
`X-Gateway-Pii-Masked: {PAN=1}` in the headers. For real models, export `OPENAI_API_KEY`
and/or `ANTHROPIC_API_KEY`, or run Ollama locally, and use `"model": "default"`.

```bash
docker compose up --build   # gateway + Ollama
```

| Endpoint | Purpose |
|---|---|
| `POST /v1/chat/completions` | Chat, OpenAI format |
| `GET /v1/models` | Route aliases this key may use |
| `GET /v1/usage` | Today's requests, tokens and cost for this key's team |
| `GET /v1/status` | Routes and circuit-breaker states |
| `GET /actuator/prometheus` | Metrics |

## Configuration

Everything is in [`application.yml`](src/main/resources/application.yml): providers, routes,
prices, teams (keys come from environment variables), breaker and cache settings.

## Design

`core/` is plain Java with no Spring or HTTP code: `Gateway` (the pipeline), `CircuitBreaker`,
`TokenBucket`, `PiiMasker`, `ResponseCache`, `UsageLedger`, `Pricing`. Clocks are injected,
so rate limits, cool-downs and cache expiry are tested with a fake clock. Spring lives at the
edges: provider adapters (`RestClient` with connect and read timeouts), the controller,
authentication, error mapping and metrics.

## Limitations

- No streaming (`stream: true` is rejected with a clear message); SSE pass-through is the next feature.
- State (rate limits, usage, cache, breakers) is per instance and in memory; production needs Redis.
- Budget checks use an estimate before the call; concurrent requests can overshoot slightly.
- Regex PII masking misses names and addresses; add an NER model such as Presidio.
- Tool calling and images aren't translated between providers yet.

## License

MIT
