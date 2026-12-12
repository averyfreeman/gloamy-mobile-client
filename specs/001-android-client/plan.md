# Owly Android client implementation plan

> This plan is executed as dependency-ordered vertical slices. Each task ends with a runnable check and a reviewable commit.

**Goal:** Deliver an independently releasable Android client that pairs with Owly, supports working chat, and grows through M1–M6 without contract drift.
**Spec:** `specs/001-android-client/spec.md`

## Global constraints

- Android is independently mergeable and releasable from iOS.
- Pin gateway v0.6.0 revision `b3ecb39b01dc104cb002c3781084479edf2a83e6` and keep local/shared OpenAPI snapshots distinct.
- Use HTTPS/WSS in release builds, Android Keystore-backed session storage, and process-memory-only owner credentials.
- No automatic chat replay after an ambiguous network failure.
- Run `./gradlew testDebugUnitTest lintDebug assembleDebug` for every milestone. Add connected tests when an emulator is available.
- Keep the issue mirror dry by default. With explicit `--apply`, synchronize stable-marked issues through GitHub REST and create idempotent `blocked_by` links using issue database IDs. Link the backend streaming issue only when its repo and issue number are supplied.

## Review focus

- API 0.5.0 versus 0.6.0 drift and local/shared route differences.
- 401, expiry, revocation, throttling, contract mismatch, offline reconnect, malformed frames, and duplicate submission.
- Secrets in logs, snapshots, APK resources, test reports, and GitHub issue bodies.
- Capability-gated UI for routes absent from a shared gateway.
- M2 streaming evidence must show text arriving before the terminal frame.

---

### Task 1: Contract refresh and handoff

**Blocked by:** None

**Files:**
- Modify: `HANDOFF.md`, `contracts/openapi.json`, `docs/openapi.json`, `docs/OPENAPI.md`
- Create: `scripts/refresh-contracts.py`, `specs/001-android-client/spec.md`

**Interfaces:**
- Consumes: backend `GET /api/openapi.json` and pinned gateway revision.
- Produces: local/shared snapshots, a deterministic contract check, and Android-independent delivery policy.

- [ ] Refresh both gateway snapshots and report their path/method/operation differences.
- [ ] Use `/api/providers/...` for M6 and record the completed-only local WebSocket limitation.
- [ ] Verify no tokens or machine-local paths are written to snapshots.
- [ ] Run the contract checker against the committed snapshots.

### Task 2: Android build and emulator harness

**Blocked by:** None

**Files:**
- Create: `android/settings.gradle.kts`, `android/build.gradle.kts`, `android/gradle.properties`, `android/app/`, `android/gradlew`, `.github/workflows/android.yml`
- Create: `scripts/qa-android.sh`, `scripts/release-apk.sh`

**Interfaces:**
- Consumes: pinned SDK and Gradle versions.
- Produces: debug/release APKs, unit/instrumentation test entry points, and sanitized QA artifacts.

- [ ] Build on a clean checkout with JDK 17 and Gradle 8.13.
- [ ] Run unit tests, lint, assemble, and Compose instrumentation when an emulator is available.
- [ ] Keep signing inputs in CI secrets and verify the exact APK checksum.

### Task 3: M1 pair and restore

**Blocked by:** Tasks 1 and 2

**Files:**
- Create: `android/app/src/main/java/com/owly/mobile/auth/`, `android/app/src/main/java/com/owly/mobile/transport/`, `android/app/src/main/java/com/owly/mobile/ui/connect/`
- Test: auth repository, Keystore store, compatibility checker, and Compose connect tests

**Interfaces:**
- Consumes: `SessionStore`, `GatewayContract`, and `GatewayClient` interfaces from Task 2.
- Produces: `SessionRepository.pair`, `validate`, and `logout` plus `ConnectViewModel` state.

- [ ] Pair local and shared fixtures, restore after process death, and sign out.
- [ ] Preserve saved state on offline, incompatible, and unverifiable gateways.
- [ ] Verify invalid-code, 401, expiry, revocation, rate-limit, and secure-storage behavior.

### Task 4: Working chat transport and UI

**Blocked by:** Task 3

**Files:**
- Create: `android/app/src/main/java/com/owly/mobile/chat/`, `android/app/src/main/java/com/owly/mobile/ui/chat/`
- Test: WebSocket completed reply, shared HTTP thread turn, reducer, and Compose chat tests

**Interfaces:**
- Consumes: authenticated `GatewayClient` and `SessionRepository`.
- Produces: `ChatRepository.send`, `ChatEvent`, and `ChatViewModel` state reducer.

- [ ] Render completed local WebSocket replies and shared HTTP replies in one surface.
- [ ] Preserve thread IDs for HTTP history and clearly mark local unsaved turns.
- [ ] Cover malformed frames, unavailable transport, one-active-turn conflict, and ambiguous disconnect without replay.

### Task 5: First tested prerelease

**Blocked by:** Task 4

**Files:**
- Modify: `.github/workflows/android.yml`, `scripts/release-apk.sh`, `CHANGELOG.md`
- Test: release smoke and artifact verification

**Interfaces:**
- Consumes: APK from the release build and the pinned gateway smoke fixture.
- Produces: signed APK, checksum, test reports, and a GitHub prerelease package.

- [ ] Install and smoke-test the exact APK on an emulator over TLS.
- [ ] Publish only after build, test, lint, contract, and QA checks pass.

### Task 6: Gateway streaming contract

**Blocked by:** Task 1

**Files:**
- Create: `contracts/ws-chat-fixtures/`, `specs/001-android-client/streaming-backend-ticket.md`
- Modify: backend in its own linked change, then update mobile snapshots

**Interfaces:**
- Consumes: current completed-only WebSocket and shared HTTP behavior.
- Produces: backend frames `chunk`, `tool_call`, `tool_result`, `done`, and `error` with ordering and persistence guarantees.

- [ ] Demonstrate incremental text before `done` in local and shared modes.
- [ ] Demonstrate tool event ordering, terminal error behavior, reconnect semantics, and employee/thread isolation.
- [ ] Link the released backend revision before opening Task 7.

### Task 7: Complete M2 streaming chat

**Blocked by:** Tasks 4 and 6

**Files:**
- Modify: `android/app/src/main/java/com/owly/mobile/chat/`, `contracts/ws-chat-fixtures/`
- Test: ordered frame reducer and real-gateway streaming smoke

**Interfaces:**
- Consumes: Task 6 frame contract.
- Produces: streaming-aware `ChatEvent` reducer and tool-progress UI.

- [ ] Show incremental text, tool pills, terminal reconciliation, and recoverable errors.
- [ ] Reject malformed/out-of-order terminal frames safely.

### Task 8: M3 history and threads

**Blocked by:** Task 4

**Files:**
- Create: `android/app/src/main/java/com/owly/mobile/history/`, `android/app/src/main/java/com/owly/mobile/ui/history/`
- Test: history isolation, thread detail, resume, and unavailable-route behavior

- [ ] List and open history entries and resume supported HTTP threads.
- [ ] Verify shared employee isolation and deleted-thread handling.

### Task 9: M4 status, cost, and memory

**Blocked by:** Task 3

**Files:**
- Create: `android/app/src/main/java/com/owly/mobile/operations/`, `android/app/src/main/java/com/owly/mobile/ui/operations/`
- Test: DTOs, capability gating, and screen states

- [ ] Show status, cost, optional timeline, memory list/add/delete.
- [ ] Disable unsupported shared operations with actionable copy.

### Task 10: M5 cron and read-only config

**Blocked by:** Task 3

**Files:**
- Create: `android/app/src/main/java/com/owly/mobile/settings/`, `android/app/src/main/java/com/owly/mobile/ui/settings/`
- Test: schedule validation/deletion and sanitized config rendering

- [ ] List, create, and delete supported schedules.
- [ ] Render sanitized config read-only and handle unsupported shared routes.

### Task 11: M6 host-owner OpenAI settings

**Blocked by:** Task 3

**Files:**
- Create: `android/app/src/main/java/com/owly/mobile/owner/`, `android/app/src/main/java/com/owly/mobile/ui/owner/`
- Test: owner lifecycle, credential states, OAuth poll/cancel, model selection, and secret redaction

- [ ] Exchange and revoke owner sessions, keeping the token in memory only.
- [ ] Implement credential status/set/verify/clear with distinct source and verification states.
- [ ] Implement browser OAuth start/poll/cancel and model selection.
- [ ] Verify employee tokens cannot access owner routes and environment keys cannot be removed.
