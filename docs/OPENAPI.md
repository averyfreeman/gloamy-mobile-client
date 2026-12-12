# Owly Android — OpenAPI roadmap and transport contract

- **Backend baseline:** v0.6.0 at `b3ecb39b01dc104cb002c3781084479edf2a83e6`
- **Spec file:** [`openapi.json`](./openapi.json)
- **Pinned snapshot:** [`../contracts/openapi.json`](../contracts/openapi.json)
- **Lock metadata:** [`../contracts/contract.lock.json`](../contracts/contract.lock.json)
- **Deterministic tooling:** [`../scripts/contracts.py`](../scripts/contracts.py)
- **Scope:** standalone Android execution; iOS parity is optional follow-up

The checked-in runtime profiles are
[`openapi-local.json`](../contracts/fixtures/v0.6.0/http/openapi-local.json)
(49 paths) and
[`openapi-shared.json`](../contracts/fixtures/v0.6.0/http/openapi-shared.json)
(19 paths).

The snapshot is copied from the pinned backend Git object. Do not copy from a
backend working tree at an arbitrary branch. Run:

```sh
python3 scripts/contracts.py check --backend ../owly-backend
```

Use `refresh` only when intentionally adopting the pinned backend artifact:

```sh
python3 scripts/contracts.py refresh --backend ../owly-backend
```

## Endpoint roadmap

| Endpoint or route family | Android stage | Android behavior |
| :--- | :--- | :--- |
| `POST /api/auth/login` | M1 | Pair with `X-Pairing-Code`; request `mobile-android` and a 30-day TTL. |
| `POST /api/auth/logout` | M1 | Revoke the employee session and clear secure local state. |
| `GET /api/auth/session` | M1 | Validate the saved bearer token on launch and foreground. |
| `GET /health`, `GET /api/health`, `GET /api/status` | M1 | Detect local vs shared gateway and show connection/health state. |
| `POST /api/chat` | M2/shared | Complete HTTP turns; accept optional `session_id`. |
| `GET /ws/chat` | M2/local | Complete-only WebSocket: one `done` event for a successful turn. |
| `GET /api/history` | M3/shared | List employee-owned saved threads. |
| `GET /api/session/{thread_id}` | M3/shared | Load the selected employee-owned thread. |
| `GET /api/providers` | M4 | List actual provider IDs and setup capabilities. |
| `/api/providers/openai-api/*` | M4 | Owner-authorized key status, set, remove, and non-inference verification. |
| `/api/providers/openai-codex/*` | M4 | Owner-authorized device OAuth, model list, and model selection. |
| `GET /api/cost*`, `/api/memory*` | M5 | Read/update local gateway operational state. |
| `/api/cron*`, `/api/config` | M5 | Manage scheduled jobs and sanitized runtime configuration. |
| `GET /api/openapi.json` | tooling | Check compatibility before using a route. |
| `GET /api/events` | diagnostics | Opt-in SSE only; not the Android chat transport. |

The v0.6.0 snapshot also includes backend routes for skills catalog reindex,
triage, and work-product generation. They are intentionally not Android Ticket
01 features; their presence is preserved by contract refresh/check.

## Transport matrix

| Gateway mode | Chat path | Completion and persistence |
| :--- | :--- | :--- |
| Local daemon | WebSocket `/ws/chat` | Send `{"type":"message","content":"..."}`. The v0.6.0 handler calls `chat_with_history` and emits `{"type":"done","full_response":"..."}`. It does not emit provider token chunks or tool events. |
| Shared gateway | HTTP `/api/chat` | A successful JSON response includes `response`, `model`, and `thread_id`; reload it through `/api/history` and `/api/session/{thread_id}`. Threads are employee-scoped and durable across paired devices. |

The local WebSocket fixture is
[`local-complete-only.json`](../contracts/fixtures/v0.6.0/ws/local-complete-only.json).
The shared saved-thread sequence is
[`shared-saved-thread.json`](../contracts/fixtures/v0.6.0/http/shared-saved-thread.json).

### Separate backend true-streaming gate

`chunk`, `tool_call`, and `tool_result` are not valid local v0.6.0 success
events. A future backend that truly streams provider output must be enabled by
the explicit `backend_true_streaming` capability gate, receive a new contract
version, and add a new fixture. The disabled illustrative record is
[`backend-streaming-gated.json`](../contracts/fixtures/v0.6.0/ws/backend-streaming-gated.json);
it is not a live protocol fixture.

## Provider surface

The canonical provider namespace is `/api/providers`, not the retired
`/api/integrations` namespace. The v0.6.0 list contains these IDs:

- `openai-api` — API-key authentication
- `openai-codex` — ChatGPT OAuth device-code authentication
- `anthropic` — Anthropic API
- `gemini` — Google AI API
- `compatible` — custom OpenAI-compatible endpoint

`/api/providers` reports `id`, `name`, `description`, `status`, `connected`,
and, when applicable, `setup_capability`. It never returns API key material.
The sanitized live response is captured in
[`providers.json`](../contracts/fixtures/v0.6.0/http/providers.json).

## M6: host-owned OpenAI settings

Provider credential changes and Codex model selection require a short-lived
host-owner token obtained through `POST /api/auth/owner/exchange`. Keep this
token in Android process memory only. Revoke it with
`POST /api/auth/owner/logout` when leaving settings, and clear it on 401,
process restart, or expiry. API-key authentication and ChatGPT sign-in remain
distinct choices; Codex App Server orchestration is out of scope.
