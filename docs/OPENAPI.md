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
