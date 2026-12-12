# Owly Mobile Client — Engineering Handoff (`HANDOFF.md`)

- **Repository:** `averyfreeman/owly-mobile`
- **Backend Contract:** `averyfreeman/owly-backend` v0.6.0 at commit `b3ecb39b01dc104cb002c3781084479edf2a83e6` (`GET /api/openapi.json`, pinned in `contracts/contract.lock.json`)
- **Platform:** Standalone native **Android (Kotlin + Jetpack Compose)**. iOS may consume this contract later; it is not an Android delivery gate.

---

## 1. Core Architectural Mandate: Android Standalone, Contract-First

The Android client is developed and released independently. Every Android request,
response, and transport state must be derived from the pinned backend contract;
cross-platform parity is optional follow-up work, not a prerequisite for an
Android change:

```text
owly-mobile-android/
├── HANDOFF.md                  # This specification & parity contract
├── contracts/
│   └── openapi.json            # Synced from owly-backend (/api/openapi.json)
├── docs/
│   ├── openapi.json            # Exact v0.6.0 backend snapshot
│   ├── OPENAPI.md              # Android roadmap and endpoint matrix
│   └── CONTRACTS.md            # Refresh/check commands, transports, fixtures
├── contracts/fixtures/v0.6.0/  # Versioned HTTP and WebSocket examples
└── scripts/contracts.py        # Deterministic refresh/check/live capture
```

### Android delivery rules
1. **Standalone execution:** Android work does not wait for an iOS tree or iOS test run.
2. **Contract-first DTOs:** Every request/response model MUST match `contracts/openapi.json` (generated or 1:1 validated against the pinned backend). Never invent ad-hoc JSON fields.
3. **Explicit transport profiles:** Local `/ws/chat` is complete-only in v0.6.0; shared chat is HTTP with saved threads. Backend true streaming is a separate capability gate.
4. **Diagnostics only:** Do not subscribe to `/api/events` SSE except behind an explicit developer diagnostics toggle; use `?observability=off` when no SSE is needed.

---

## 2. Backend Connection, Auth & Transport Requirements

### Gateway API Compatibility

The Android release advances independently of the gateway, web, desktop, and iOS releases. The pinned `contracts/openapi.json` defines the supported gateway API. On connect and reconnect, check unauthenticated `GET /api/openapi.json`; accept only patch-compatible versions in the `0.6` minor line. If the gateway reports a different major or minor, or its contract cannot be verified, show expected `0.6.x` and keep saved credentials intact. Refresh and check with `python3 scripts/contracts.py`, never by copying a mutable backend working-tree file.

### Transport Security (TLS Required)
- Android `networkSecurityConfig` blocks cleartext `http://` and `ws://` by default.
- Connect to `owly-backend` over **HTTPS / WSS** (e.g., **Tailscale Serve** `https://<machine>.tailnet.ts.net` or a TLS reverse proxy). Allow local `http://127.0.0.1:*` / LAN debug overrides only in debug builds.

### Authentication & 30-Day Session Handshake
1. **Initial Pairing / Login:**
   - Call `POST /api/auth/login` with:
     - Header: `X-Pairing-Code: <6-digit-code>` (or `Authorization: Bearer <existing-token>`)
     - Body: `{"client": "mobile-android", "ttl_secs": 2592000}` (30-day TTL).
   - Response (`200 OK`):
     ```json
     {
       "paired": true,
       "token": "owly_...",
       "expires_at": "2027-01-02T00:00:00Z",
       "ttl_secs": 2592000,
       "client": "mobile-android"
     }
     ```
2. **Secure Token Storage:**
   - **Android:** EncryptedSharedPreferences / Android Keystore (`base_url`, `token`, `expires_at`).
3. **Session Validation & Logout:**
   - On app foreground/launch: call `GET /api/auth/session` with `Authorization: Bearer <token>`. If `401`, route to the Pairing/Login screen.
   - On Sign Out: call `POST /api/auth/logout` and wipe local Keystore/Keychain entry.

### Transport profiles

Local and shared gateways are deliberately different in v0.6.0:

- **Local daemon:** connect to `wss://<host>/ws/chat?token=<token>` (or an
  `Authorization: Bearer` header), send
  `{"type":"message","content":"<user prompt>"}`, and wait for exactly one
  successful `{"type":"done","full_response":"..."}` event. The pinned local
  handler does not emit `chunk`, `tool_call`, or `tool_result`; those event types
  are rejected by the Android parser. `error` remains a recoverable terminal event.
- **Shared gateway:** send complete turns to `POST /api/chat`, then load saved
  threads through `GET /api/history` and `GET /api/session/{thread_id}`. Shared
  history is employee-scoped and durable across paired devices; it is not a
  WebSocket stream.
- **Backend true streaming:** provider token streaming is a separate,
  disabled-by-default `backend_true_streaming` capability gate. Do not enable
  chunk/tool parsing based on a local v0.6.0 response.

See `docs/CONTRACTS.md` and `contracts/fixtures/v0.6.0/` for deterministic
request/response fixtures.

---

## 3. Feature Parity Matrix (Build Order)

| Milestone | Android Capability | Android | iOS (optional follow-up) |
| :--- | :--- | :--- | :--- |
| **M1: Auth & Health** | Server URL input, 6-digit pairing code, `POST /api/auth/login`, `GET /api/auth/session`, `POST /api/auth/logout` | Compose `LoginScreen` + `KeystoreSessionStore` + `OkHttp`/`Ktor` | SwiftUI `LoginView` + `KeychainSessionStore` + `URLSession` |
| **M2: Chat** | Local complete-only `/ws/chat`; shared complete HTTP `POST /api/chat` | `ChatViewModel` (`StateFlow`) + `OkHttp WebSocket`/HTTP + `LazyColumn` | Optional later client |
| **M3: History & Threads** | Shared `GET /api/history`, `GET /api/session/{thread_id}` | `HistoryScreen` + thread detail | Optional later client |
| **M4: Status, Cost & Memory** | `GET /api/status`, `GET /api/cost`, `GET /api/memory`, `POST /api/memory`, `DELETE /api/memory/{key}` | `StatusScreen` + `MemoryScreen` | `StatusView` + `MemoryView` |
| **M5: Cron & Config** | `GET /api/cron`, `POST /api/cron`, `DELETE /api/cron/{id}`, `GET /api/config` | `CronScreen` + `SettingsScreen` | `CronView` + `SettingsView` |
| **M6: Host-owned OpenAI settings** | Owner-code exchange, API-key status/verify/set/clear, ChatGPT OAuth start/poll/cancel, model list/select | `OpenAiSettingsScreen` with volatile owner session, secure key entry, explicit verification, and browser handoff | Matching `OpenAISettingsView` and owner-session lifecycle |

### M6: Host-owned OpenAI settings contract

Mobile is a remote interface to a server running `owlyd`; it does not need a local daemon socket. The host owner runs `owlyd owner-code` on the daemon host and supplies the single-use code to the mobile app over an authenticated, encrypted connection. The app exchanges it with `POST /api/auth/owner/exchange` and keeps the returned owner token in process memory only. It must never place this token beside the employee session in Keystore or Keychain.

Android and iOS must implement the same flow and state transitions:

1. In Settings → Models → OpenAI, show credential state without exposing key material. Keep configured source and whether API-key auth is selected separate from whether OpenAI has verified the key. The daemon stores the OpenAI key in encrypted `openai_api_key`, separate from the generic selected-provider `api_key`.
2. For shared gateways, require a host-owner code before any provider credential change or verification. `GET /api/providers/openai-api/credential` returns `configured`, `source`, `selected`, and `stored`. `POST /api/providers/openai-api/credential/verify` checks `GET /v1/models` without sending an inference request; render verified, rejected credential, insufficient permissions, not configured, and service/network unavailable distinctly. `PUT` accepts a key and never returns it; `DELETE` removes only the value stored in Owly config. A key provided through the daemon environment cannot be removed from this screen.
3. ChatGPT sign-in uses `POST /api/providers/openai-codex/oauth`; open its HTTPS verification URI in the system browser, display the user code, and poll `GET /api/providers/openai-codex/oauth/{id}`. Send `DELETE` to that same route when the user cancels. Do not translate this login into an API-key prompt.
4. After sign-in, use `GET /api/providers/openai-codex/models` and `POST /api/providers/openai-codex/model`. Keep the owner token only while the settings flow is open; revoke it with `POST /api/auth/owner/logout` when leaving Settings. Clear it on 401, app process restart, or its 15-minute expiry.
5. Show API key auth and ChatGPT sign-in as distinct choices. Codex App Server orchestration remains out of scope.

The Android repository may contain only contract/planning documents while the
native app is being bootstrapped. M6 remains an Android target; iOS parity is
optional and does not block Android delivery.

---

## 4. Verification & CI Gates

Before any milestone is marked complete:
1. **Contract Sync:** Run `python3 scripts/contracts.py check --backend ../owly-backend`. To refresh, use `python3 scripts/contracts.py refresh --backend ../owly-backend`; it reads only pinned commit `b3ecb39b01dc104cb002c3781084479edf2a83e6` and updates both snapshots plus the lock file.
2. **Android:** `./gradlew testDebugUnitTest lintDebug assembleDebug`
3. **Runtime verification:** Compare sanitized local/shared captures with the versioned fixtures; never commit credentials or dynamic session identifiers.
4. **iOS:** Optional follow-up; no iOS build or parity sign-off is required for Android Ticket 01.
