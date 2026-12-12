# Owly Android client

## Goal

Deliver a standalone Kotlin and Jetpack Compose Android client for an Owly gateway. The first usable build pairs a device, restores a session, sends a prompt, receives a completed reply, and signs out. Later milestones add saved threads, operational views, schedules, and host-owner OpenAI settings.

Android may merge and release independently from iOS. Shared gateway contracts, fixtures, and behavior names remain platform-neutral so an iOS client can implement the same protocol later.

## Users and supported gateways

The user supplies an HTTPS gateway URL and a one-time pairing or invitation code. The client calls `POST /api/auth/login` with `X-Pairing-Code`, `client=mobile-android`, and a 30-day `ttl_secs` value. It stores `base_url`, `token`, and `expires_at` in app-private encrypted storage backed by Android Keystore. It validates the session at launch and foreground, and calls `POST /api/auth/logout` before clearing local state on sign out.

The contract refresh pins the gateway `v0.6.0` revision `b3ecb39b01dc104cb002c3781084479edf2a83e6` and records separate local and shared gateway snapshots. Local mode exposes the main router and a WebSocket that currently returns completed replies. Shared mode exposes the employee session, HTTP chat, history, and owner routes. The app derives capabilities from the advertised OpenAPI document and explains unavailable operations.

Before authenticated work, the app fetches `/api/openapi.json`, requires OpenAPI 3.1 and a compatible API major/minor, and accepts patch differences. An incompatible or unverifiable gateway leaves saved credentials intact and shows the expected and observed versions.

## User-visible milestones

1. **M1 Pair and restore**. URL entry, pairing code, session validation, sign out, health and contract diagnostics.
2. **M2 Working chat**. One chat surface with completed local WebSocket replies and shared HTTP replies. A later backend revision must provide incremental WebSocket text and tool frames before M2 is marked complete.
3. **M3 History and threads**. List and open `/api/history`, resume `/api/session/{thread_id}`, and distinguish local unsaved WebSocket replies when the gateway cannot persist them.
4. **M4 Status, cost, and memory**. Show supported status and cost data, including timeline where advertised, and list, add, and delete memory entries.
5. **M5 Cron and config**. List, create, and delete supported schedules. Show sanitized runtime configuration read-only unless a later ticket adds an explicit editor.
6. **M6 Host-owner OpenAI settings**. Keep the exchanged owner token in process memory only. Implement owner exchange/session/logout, API-key status/set/verify/clear, and browser-based ChatGPT OAuth start/poll/cancel/model selection using the released `/api/providers/...` routes.

## Transport and security

- Release builds allow HTTPS and WSS only. Debug builds may use loopback fixtures and explicit local cleartext overrides.
- HTTP sends `Authorization: Bearer <token>`. WebSocket authentication uses `?token=` where the platform upgrade cannot set headers.
- Do not use `/api/events` SSE except behind an explicit diagnostics flag.
- Never log access tokens, pairing codes, API keys, owner tokens, message bodies, or full URLs containing query credentials. Redact test output and release evidence.
- Do not persist the owner token or an OpenAI key on the device. Clear owner state on expiry, 401, process restart, and leaving Settings.
- Do not replay a turn after an ambiguous disconnect because the gateway may have accepted it. Preserve the interrupted UI state and require an explicit retry.

## Android architecture

Use one Gradle app module with namespace `com.owly.mobile`, `minSdk 26`, `compileSdk` and `targetSdk 36`, JDK 17, Kotlin 2.3, AGP 8.13.2, and Gradle 8.13. Use Compose Material 3, Navigation Compose, lifecycle-aware `StateFlow`, coroutines, Kotlin serialization, and OkHttp for HTTP and WebSocket. Keep DTOs generated or checked 1:1 against the pinned OpenAPI snapshots. Put transport selection behind a repository and expose one reducer to Compose screens.

The first app destinations are Connect, Chat, History, and Settings. Every destination has loading, empty, retry, offline, unauthorized, incompatible-contract, and unsupported-capability states. Use semantic labels and Compose UI tests for TalkBack-relevant controls. Preserve the visual language of the sibling web client with native Material surfaces, light/dark themes, readable typography, and touch-sized controls.

## Acceptance criteria

- A clean checkout builds debug and release variants with the pinned Gradle wrapper and no network credentials in source or artifacts.
- Unit tests cover URL normalization, OpenAPI compatibility, login/session DTOs, bearer handling, WebSocket frame decoding, HTTP thread requests, capability derivation, and owner-token expiry.
- Instrumentation tests cover pairing, sign out, process restart restoration, local completed chat, shared HTTP chat, retry and ambiguous disconnect behavior, and accessibility labels using deterministic fixtures.
- A pinned real gateway smoke test verifies TLS, live contract equality, one pairing flow, one chat turn, and session revocation. Shared and local gateway profiles run with temporary data.
- Each prerelease attaches the exact tested signed APK, SHA-256 checksum, gateway compatibility notes, test reports, and sanitized emulator evidence.
- M2 remains open until a supported gateway emits ordered incremental text, tool-call, tool-result, done, and error frames in both supported modes.

## Out of scope

Desktop sidecar lifecycle, local daemon sockets, office profiles, arbitrary config editing, Codex App Server orchestration, push notifications, background chat, and SSE diagnostics without an explicit developer flag are outside this feature.
