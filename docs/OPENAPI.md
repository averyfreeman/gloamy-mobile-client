# Gloamy Mobile Client — OpenAPI Roadmap & Parity Spec (`docs/openapi.json`)

- **Spec File:** [`docs/openapi.json`](./openapi.json)
- **Pinned Contract Baseline:** [`contracts/openapi.json`](../contracts/openapi.json)
- **Current Parity:** **0 / 22** implemented (greenfield roadmap across Android + iOS in lockstep)

## Mobile-Perspective Relationship Diagram

Dashed arrows (`-.->`) indicate endpoints that remain to be implemented across `android/` and `ios/` in milestones **M1–M5**.

```mermaid
flowchart LR
    M1["M1: Auth & Health\nLoginScreen / LoginView"]
    M2["M2: Streaming Chat\nChatViewModel (/ws/chat)"]
    M3["M3: History & Threads\nHistoryScreen / HistoryView"]
    M4["M4: Status, Cost & Memory\nStatus & Memory Screens"]
    M5["M5: Cron & Config\nCron & Settings Screens"]

    EP_M1["POST /api/auth/login, logout\nGET /api/auth/session, /health, POST /pair"]
    EP_M2["GET /ws/chat, POST /api/chat"]
    EP_M3["GET /api/history, GET /api/session/&#123;thread_id&#125;"]
    EP_M4["/api/status, /api/cost*, /api/memory*"]
    EP_M5["/api/cron*, /api/config"]

    D["gloamy-backend Daemon\n(HTTPS / WSS via Tailscale or TLS proxy)"]

    M1 -.->|"planned"| EP_M1
    M2 -.->|"planned"| EP_M2
    M3 -.->|"planned"| EP_M3
    M4 -.->|"planned"| EP_M4
    M5 -.->|"planned"| EP_M5

    EP_M1 --> D
    EP_M2 --> D
    EP_M3 --> D
    EP_M4 --> D
    EP_M5 --> D
```

## Milestone Implementation Roadmap

| Endpoint | Milestone | Android (`android/`) | iOS (`ios/`) |
| :--- | :--- | :--- | :--- |
| `POST /api/auth/login` | `M1` | missing | missing |
| `POST /api/auth/logout` | `M1` | missing | missing |
| `GET /api/auth/session` | `M1` | missing | missing |
| `POST /api/chat` | `M2` | missing | missing |
| `GET /api/config` | `M5` | missing | missing |
| `PUT /api/config` | `M5` | missing | missing |
| `GET /api/cost` | `M4` | missing | missing |
| `GET /api/cost/timeline` | `M4` | missing | missing |
| `GET /api/cron` | `M5` | missing | missing |
| `POST /api/cron` | `M5` | missing | missing |
| `DELETE /api/cron/{id}` | `M5` | missing | missing |
| `GET /api/events` | `M2-diag` | missing | missing |
| `GET /api/history` | `M3` | missing | missing |
| `GET /api/memory` | `M4` | missing | missing |
| `POST /api/memory` | `M4` | missing | missing |
| `DELETE /api/memory/{key}` | `M4` | missing | missing |
| `GET /api/openapi.json` | `tooling` | missing | missing |
| `GET /api/session/{thread_id}` | `M3` | missing | missing |
| `GET /api/status` | `M4` | missing | missing |
| `GET /health` | `M1` | missing | missing |
| `POST /pair` | `M1` | missing | missing |
| `GET /ws/chat` | `M2` | missing | missing |

## M6: Host-owned OpenAI settings

The mobile repository currently has no Android or iOS application source, so these owner-scoped routes are a contract and implementation target. Backend and shared web support them; native clients must implement matching behavior on both platforms before M6 is complete.

Mobile is a remote `gloamyd` interface and does not access the daemon's local Unix socket. The host owner runs `gloamyd owner-code` on the daemon host and provides the one-time code through the mobile settings screen. The app exchanges it over HTTPS and keeps the resulting owner token in process memory only; do not store it in Keystore or Keychain beside the employee session.

| Endpoint | Mobile status | Required mobile behavior |
| :--- | :--- | :--- |
| `POST /api/auth/owner/exchange` | planned | Exchange a host-issued code and keep the owner token in memory only. |
| `GET /api/auth/owner/session` | planned | Validate the volatile owner token when opening provider settings. |
| `POST /api/auth/owner/logout` | planned | Revoke the token when leaving provider settings. |
| `GET /api/integrations/openai-api/credential` | planned | Show configured source, whether API-key auth is selected, and whether a stored key can be removed, without displaying key material. |
| `PUT /api/integrations/openai-api/credential` | planned | Send a key from a secure native field; never persist it on the mobile device. |
| `DELETE /api/integrations/openai-api/credential` | planned | Remove the config-stored key; explain that environment keys are managed on the host. |
| `POST /api/integrations/openai-api/credential/verify` | planned | Explicitly verify using OpenAI's models endpoint without sending an inference request; show invalid credential, insufficient permissions, and network/service failure separately. |
| `POST /api/integrations/openai-codex/oauth` | planned | Start browser-based ChatGPT verification and display the user code. |
| `GET`, `DELETE /api/integrations/openai-codex/oauth/{id}` | planned | Poll or cancel the authorization flow. |
| `GET /api/integrations/openai-codex/models` | planned | Show available models and selected-model state. |
| `POST /api/integrations/openai-codex/model` | planned | Apply a model after successful sign-in. |

API-key setup and ChatGPT sign-in are distinct auth methods. Keep credential source, verification state, and provider/model selection separate. Both clients must use TLS and match loading, success, expiry, denial, cancellation, and retry behavior. Codex App Server orchestration remains deferred.

## Memory settings

The Memory settings operations apply to the local gateway. They are outside the current shared mobile session contract.

## Office skill profiles

The macOS office profile pilot is a local gateway feature. Shared employee profile assignment and native mobile UI remain future work.
