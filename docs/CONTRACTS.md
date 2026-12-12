# Android gateway contract

Ticket 01 pins the Android client to the Owly backend **v0.6.0** contract at
`b3ecb39b01dc104cb002c3781084479edf2a83e6`. The pin is recorded in
[`contracts/contract.lock.json`](../contracts/contract.lock.json). Both
[`contracts/openapi.json`](../contracts/openapi.json) and
[`docs/openapi.json`](./openapi.json) are byte-for-byte exports of
`docs/openapi.json` from that Git object. The checked-in runtime profiles are
[`openapi-local.json`](../contracts/fixtures/v0.6.0/http/openapi-local.json)
(49 local paths) and
[`openapi-shared.json`](../contracts/fixtures/v0.6.0/http/openapi-shared.json)
(the 19-path shared projection).

## Deterministic refresh and check

The refresh reads a Git object from the sibling backend checkout; it never
reads or changes the backend checkout's working tree:

```sh
python3 scripts/contracts.py refresh --backend ../owly-backend
python3 scripts/contracts.py check --backend ../owly-backend
```

`check` verifies the exact commit, OpenAPI version, snapshot SHA-256, required
provider/chat/history paths, both local/shared OpenAPI profiles, and versioned
fixtures. A refresh is required when the pinned backend contract changes; do
not substitute the backend `main` tip.

To compare a running gateway, capture only sanitized response data. Do not
commit bearer tokens, invitation codes, owner codes, timestamps, employee IDs,
or provider credentials:

```sh
OWLY_TOKEN="$OWLY_TOKEN" python3 scripts/contracts.py capture-live \
  --mode local --base-url http://127.0.0.1:42617 \
  --output contracts/fixtures/v0.6.0/http/live-local.json

OWLY_TOKEN="$OWLY_EMPLOYEE_TOKEN" python3 scripts/contracts.py capture-live \
  --mode shared --base-url http://127.0.0.1:42617 \
  --output contracts/fixtures/v0.6.0/http/live-shared.json
```

The live local v0.6.0 binary was compared against the pinned snapshot during
Ticket 01: `/api/openapi.json` had version `0.6.0`, 49 paths, and matched the
Git snapshot after JSON normalization. The live shared gateway exposed the
filtered 19-path shared projection, also at version `0.6.0`, and matched the
checked-in shared profile after normalization. Both local and shared
`/api/providers` responses contain the five approved IDs shown in the versioned
fixture.

## Transport profiles

The Android client selects a transport profile after the gateway mode is known.

| Profile | Chat request | Saved threads | Stream semantics |
| --- | --- | --- | --- |
| Local daemon | `GET /ws/chat` upgrade, then `{"type":"message","content":"..."}` | Local REST history is optional for this ticket | v0.6.0 completes with one `done` event containing `full_response`; no `chunk`, `tool_call`, or `tool_result` events are accepted. |
| Shared gateway | `POST /api/chat` with optional `session_id` | `GET /api/history`, then `GET /api/session/{thread_id}`; data is employee-scoped and durable across paired devices | HTTP response is complete JSON; it is not a WebSocket stream. |

The local successful exchange is recorded in
[`local-complete-only.json`](../contracts/fixtures/v0.6.0/ws/local-complete-only.json).
The shared saved-thread sequence is recorded in
[`shared-saved-thread.json`](../contracts/fixtures/v0.6.0/http/shared-saved-thread.json).
The `/api/providers` shape is recorded in
[`providers.json`](../contracts/fixtures/v0.6.0/http/providers.json). The
actual provider routes are `/api/providers/*`; the retired `/api/integrations/*`
names are not part of this Android contract.

### Backend true streaming gate

Do not infer backend token streaming from the local WebSocket route. The pinned
v0.6.0 handler invokes `chat_with_history` and sends one `done` event. A future
backend provider-streaming implementation must pass a separate
`backend_true_streaming` capability gate, publish a new versioned fixture, and
update the Android parser deliberately. Its disabled/illustrative contract is
kept in [`backend-streaming-gated.json`](../contracts/fixtures/v0.6.0/ws/backend-streaming-gated.json);
the Android client must not consume that fixture as a live protocol.

`/api/events` SSE is diagnostics-only and is outside the Android chat transport
for this ticket. If enabled for diagnostics, use `?observability=off` when no
event stream is needed.

## Scope

This repository is the standalone Android contract and execution lane. iOS
parity may consume the same backend contract later, but it is not a merge gate
for Android Ticket 01.
