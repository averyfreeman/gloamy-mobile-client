# Gloamy Mobile Client — Engineering Handoff (`HANDOFF.md`)

**Repository:** `averyfreeman/gloamy-mobile-client`  
**Backend Contract:** `averyfreeman/gloamy-backend` (`GET /api/openapi.json`, pinned in `contracts/openapi.json`)  
**Platforms:** Native **Android (Kotlin + Jetpack Compose)** and Native **iOS (Swift + SwiftUI)** in a single monorepo.

---

## 1. Core Architectural Mandate: Parallel Parity, Zero Drift

Both mobile apps MUST be developed **side-by-side in lockstep** inside this repository:

```text
gloamy-mobile-client/
├── HANDOFF.md                  # This specification & parity contract
├── contracts/
│   └── openapi.json            # Synced from gloamy-backend (/api/openapi.json)
├── docs/
│   ├── openapi.json            # Mobile-perspective OpenAPI 3.1.0 parity roadmap (x-gloamy-milestone)
│   └── OPENAPI.md              # Conventional OpenAPI roadmap & Mermaid parity diagram
├── android/                    # Kotlin + Jetpack Compose + Ktor/OkHttp + Gradle
└── ios/                        # Swift + SwiftUI + URLSession + Xcode/SwiftPM
```

### Strict Parallel-Development Rules
1. **No Single-Platform Features:** Every PR or milestone MUST implement the same user flow, state machine, and error handling on **both** `android/` and `ios/` before merging.
2. **Contract-First DTOs:** Every request/response model MUST match `contracts/openapi.json` (generated or 1:1 validated against `gloamy-backend`). Never invent ad-hoc JSON fields on one platform.
3. **Unified Streaming Protocol:** Use **WebSocket (`/ws/chat`)** as the single primary real-time chat/tool stream on both platforms. Do **not** subscribe to `/api/events` SSE unless an explicit developer diagnostics toggle is enabled (use `?observability=off` or omit SSE to save mobile battery & bandwidth).

---

## 2. Backend Connection, Auth & Transport Requirements

### Gateway API Compatibility

The mobile release version advances independently of the gateway, web, and desktop releases. The pinned `contracts/openapi.json` defines the supported gateway API. When native clients are implemented, check the unauthenticated `GET /api/openapi.json` on connect and reconnect. Allow patch versions in the same major and minor. If the gateway reports a different major or minor, or its contract cannot be verified, show the expected API version and keep saved credentials intact.

### Transport Security (TLS Required)
- iOS App Transport Security (ATS) and Android `networkSecurityConfig` block cleartext `http://` and `ws://` by default.
- Connect to `gloamy-backend` over **HTTPS / WSS** (e.g., **Tailscale Serve** `https://<machine>.tailnet.ts.net` or a TLS reverse proxy). Allow local `http://127.0.0.1:*` / LAN debug overrides only in debug builds.

### Authentication & 30-Day Session Handshake
1. **Initial Pairing / Login:**
   - Call `POST /api/auth/login` with:
     - Header: `X-Pairing-Code: <6-digit-code>` (or `Authorization: Bearer <existing-token>`)
     - Body: `{"client": "mobile-android", "ttl_secs": 2592000}` (or `"mobile-ios"`, 30-day TTL).
   - Response (`200 OK`):
     ```json
     {
       "paired": true,
       "token": "zc_...",
       "expires_at": "2027-01-02T00:00:00Z",
       "ttl_secs": 2592000,
       "client": "mobile-android"
     }
     ```
2. **Secure Token Storage:**
   - **Android:** EncryptedSharedPreferences / Android Keystore (`base_url`, `token`, `expires_at`).
   - **iOS:** Keychain Services (`kSecClassGenericPassword`, `kSecAttrAccessibleAfterFirstUnlock`).
3. **Session Validation & Logout:**
   - On app foreground/launch: call `GET /api/auth/session` with `Authorization: Bearer <token>`. If `401`, route to the Pairing/Login screen.
   - On Sign Out: call `POST /api/auth/logout` and wipe local Keystore/Keychain entry.

### Real-Time Chat Stream (`/ws/chat`)
- Connect to `wss://<host>/ws/chat?token=<token>` (or `Authorization: Bearer <token>` header).
- **Client → Server:** `{"type":"message","content":"<user prompt>"}`
- **Server → Client events:**
  - `{"type":"chunk","content":"..."}` — append streaming token to active assistant message
  - `{"type":"tool_call","name":"...","args":{...}}` — show collapsible tool-in-progress pill
  - `{"type":"tool_result","name":"...","output":"..."}` — update tool pill with result
  - `{"type":"done","full_response":"..."}` — finalize message & re-enable input
  - `{"type":"error","message":"..."}` — surface recoverable banner

---

## 3. Feature Parity Matrix (Build Order)

| Milestone | Shared Capability | Android (`android/`) | iOS (`ios/`) |
| :--- | :--- | :--- | :--- |
| **M1: Auth & Health** | Server URL input, 6-digit pairing code, `POST /api/auth/login`, `GET /api/auth/session`, `POST /api/auth/logout` | Compose `LoginScreen` + `KeystoreSessionStore` + `OkHttp`/`Ktor` | SwiftUI `LoginView` + `KeychainSessionStore` + `URLSession` |
| **M2: Streaming Chat** | `/ws/chat` bidirectional streaming, markdown rendering, tool call pills, `POST /api/chat` fallback | `ChatViewModel` (`StateFlow`) + `OkHttp WebSocket` + `LazyColumn` | `ChatViewModel` (`@Observable`) + `URLSessionWebSocketTask` + `ScrollView` |
| **M3: History & Threads** | `GET /api/history`, `GET /api/session/{thread_id}` | `HistoryScreen` + thread detail | `HistoryView` + thread detail |
| **M4: Status, Cost & Memory** | `GET /api/status`, `GET /api/cost`, `GET /api/memory`, `POST /api/memory`, `DELETE /api/memory/{key}` | `StatusScreen` + `MemoryScreen` | `StatusView` + `MemoryView` |
| **M5: Cron & Config** | `GET /api/cron`, `POST /api/cron`, `DELETE /api/cron/{id}`, `GET /api/config` | `CronScreen` + `SettingsScreen` | `CronView` + `SettingsView` |
| **M6: Host-owned OpenAI settings** | Owner-code exchange, API-key status/verify/set/clear, ChatGPT OAuth start/poll/cancel, model list/select | `OpenAiSettingsScreen` with volatile owner session, secure key entry, explicit verification, and browser handoff | Matching `OpenAISettingsView` and owner-session lifecycle |

### M6: Host-owned OpenAI settings contract

Mobile is a remote interface to a server running `gloamyd`; it does not need a local daemon socket. The host owner runs `gloamyd owner-code` on the daemon host and supplies the single-use code to the mobile app over an authenticated, encrypted connection. The app exchanges it with `POST /api/auth/owner/exchange` and keeps the returned owner token in process memory only. It must never place this token beside the employee session in Keystore or Keychain.

Android and iOS must implement the same flow and state transitions:

1. In Settings → Models → OpenAI, show credential state without exposing key material. Keep configured source and whether API-key auth is selected separate from whether OpenAI has verified the key. The daemon stores the OpenAI key in encrypted `openai_api_key`, separate from the generic selected-provider `api_key`.
2. For shared gateways, require a host-owner code before any provider credential change or verification. `GET /api/integrations/openai-api/credential` returns `configured`, `source`, `selected`, and `stored`. `POST /api/integrations/openai-api/credential/verify` checks `GET /v1/models` without sending an inference request; render verified, rejected credential, insufficient permissions, not configured, and service/network unavailable distinctly. `PUT` accepts a key and never returns it; `DELETE` removes only the value stored in Gloamy config. A key provided through the daemon environment cannot be removed from this screen.
3. ChatGPT sign-in uses `POST /api/integrations/openai-codex/oauth`; open its HTTPS verification URI in the system browser, display the user code, and poll `GET /oauth/{id}`. Send `DELETE /oauth/{id}` when the user cancels. Do not translate this login into an API-key prompt.
4. After sign-in, use `GET /api/integrations/openai-codex/models` and `POST /api/integrations/openai-codex/model`. Keep the owner token only while the settings flow is open; revoke it with `POST /api/auth/owner/logout` when leaving Settings. Clear it on 401, app process restart, or its 15-minute expiry.
5. Show API key auth and ChatGPT sign-in as distinct choices. Codex App Server orchestration remains out of scope.

The mobile repository currently contains only the contract and planning documents; `android/` and `ios/` application sources are not present. This M6 describes the required parity target and must remain open until both native clients implement and verify the flow.

---

## 4. Verification & CI Gates

Before any milestone is marked complete:
1. **Contract Sync:** Re-fetch `contracts/openapi.json` from `gloamy-backend` (`GET /api/openapi.json`), refresh `docs/openapi.json` and `docs/OPENAPI.md` via `sync_openapi_specs.py`, and verify no unmapped fields.
2. **Android:** `./gradlew testDebugUnitTest lintDebug assembleDebug`
3. **iOS:** `xcodebuild test -scheme GloamyMobile -destination 'platform=iOS Simulator,name=iPhone 16'` (or `swift test` for shared SwiftPM networking/models package).
4. **Parity Sign-Off:** Confirm every M1–M5 item above passes on both platforms with matching screenshots/behavior.
