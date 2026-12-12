#!/usr/bin/env bash
# Run deterministic Android CI checks and collect sanitized evidence.

set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "${SCRIPT_DIR}/android-env.sh"
owly_require_java17
owly_require_wrapper

ARTIFACT_DIR="${OWLY_ARTIFACT_DIR:-${OWLY_REPO_ROOT}/artifacts/android-ci}"
mkdir -p "${ARTIFACT_DIR}"

run_logged() {
    local name="$1"
    shift
    local log="${ARTIFACT_DIR}/${name}.log"
    printf '==> %s\n' "$name"
    if "$@" 2>&1 | tee "$log"; then
        printf 'PASS %s\n' "$name" >> "${ARTIFACT_DIR}/summary.txt"
    else
        printf 'FAIL %s\n' "$name" >> "${ARTIFACT_DIR}/summary.txt"
        return 1
    fi
}

: > "${ARTIFACT_DIR}/summary.txt"
run_logged toolchain owly_gradle --no-daemon printAndroidToolchain

if [ -f "${SCRIPT_DIR}/contracts.py" ]; then
    backend_checkout="${OWLY_BACKEND_CHECKOUT:-${OWLY_REPO_ROOT}/../owly-backend}"
    run_logged contract python3 "${SCRIPT_DIR}/contracts.py" check --backend "$backend_checkout"
else
    printf '%s\n' "FAIL contract checker missing" | tee "${ARTIFACT_DIR}/contract.log"
    printf 'FAIL contract (checker missing)\n' >> "${ARTIFACT_DIR}/summary.txt"
    exit 1
fi

run_logged unit-test owly_gradle --no-daemon :app:testDebugUnitTest
run_logged lint owly_gradle --no-daemon :app:lintDebug
run_logged debug-apk owly_gradle --no-daemon :app:assembleDebug
run_logged release-apk owly_gradle --no-daemon :app:assembleRelease

if [ "${OWLY_RUN_CONNECTED:-0}" = "1" ]; then
    run_logged connected-test owly_gradle --no-daemon :app:connectedDebugAndroidTest
else
    printf '%s\n' "SKIP connected-test (set OWLY_RUN_CONNECTED=1 with an API 36 device)" | tee "${ARTIFACT_DIR}/connected-test.log"
    printf 'SKIP connected-test\n' >> "${ARTIFACT_DIR}/summary.txt"
fi

"${SCRIPT_DIR}/release-apk.sh" --verify-only --artifact-dir "${ARTIFACT_DIR}/release" \
    > "${ARTIFACT_DIR}/release-verification.log" 2>&1
printf '%s\n' "Android CI evidence: ${ARTIFACT_DIR}"
