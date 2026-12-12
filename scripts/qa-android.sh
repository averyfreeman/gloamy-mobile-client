#!/usr/bin/env bash
# Build/install/debug-smoke the exact debug APK on a device or API 36 emulator,
# collecting UI-tree, screenshot, logcat, and checksum evidence.

set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "${SCRIPT_DIR}/android-env.sh"
owly_require_java17
owly_require_wrapper
owly_select_android_sdk || true

ARTIFACT_DIR="${OWLY_QA_ARTIFACT_DIR:-${OWLY_REPO_ROOT}/artifacts/android-qa}"
SERIAL="${OWLY_DEVICE_SERIAL:-}"
BUILD=1
START_EMULATOR="${OWLY_START_EMULATOR:-0}"
while [ "$#" -gt 0 ]; do
    case "$1" in
        --serial) SERIAL="$2"; shift 2 ;;
        --artifact-dir) ARTIFACT_DIR="$2"; shift 2 ;;
        --no-build) BUILD=0; shift ;;
        --start-emulator) START_EMULATOR=1; shift ;;
        *) owly_die "unknown option: $1" ;;
    esac
done
mkdir -p "$ARTIFACT_DIR"

if [ "$BUILD" -eq 1 ]; then
    owly_gradle --no-daemon :app:assembleDebug
fi
APK="${OWLY_ANDROID_ROOT}/app/build/outputs/apk/debug/app-debug.apk"
[ -f "$APK" ] || owly_die "debug APK not found: $APK"
cp "$APK" "${ARTIFACT_DIR}/app-debug.apk"
owly_sha256 "$APK" > "${ARTIFACT_DIR}/app-debug.apk.sha256"

find_device() {
    adb devices | awk 'NR > 1 && $2 == "device" { print $1; exit }'
}

if ! command -v adb >/dev/null 2>&1; then
    owly_die "adb is unavailable; install Android platform-tools"
fi
[ -n "$SERIAL" ] || SERIAL="$(find_device || true)"

emulator_pid=""
if [ -z "$SERIAL" ] && [ "$START_EMULATOR" = "1" ]; then
    command -v emulator >/dev/null 2>&1 || owly_die "emulator is unavailable"
    avd_name="${OWLY_AVD_NAME:-owly-api36}"
    if ! emulator -list-avds | rg -qx "$avd_name"; then
        [ "${OWLY_CREATE_AVD:-0}" = "1" ] || owly_die "AVD ${avd_name} missing (set OWLY_CREATE_AVD=1 to create it)"
        sdkmanager="$(owly_sdkmanager_or_empty)"
        avdmanager="$(owly_avdmanager_or_empty)"
        [ -n "$sdkmanager" ] && [ -n "$avdmanager" ] || owly_die "sdkmanager and avdmanager are required to create ${avd_name}"
        "$sdkmanager" "platform-tools" "platforms;android-36" "emulator" "system-images;android-36;google_apis;arm64-v8a"
        printf 'no\n' | "$avdmanager" create avd --force --name "$avd_name" \
            --package 'system-images;android-36;google_apis;arm64-v8a' --device 'pixel_2'
    fi
    emulator -avd "$avd_name" -no-window -no-audio -no-boot-anim -no-snapshot > "${ARTIFACT_DIR}/emulator.log" 2>&1 &
    emulator_pid=$!
    for _ in $(seq 1 120); do
        SERIAL="$(find_device || true)"
        [ -n "$SERIAL" ] && break
        sleep 1
    done
fi

[ -n "$SERIAL" ] || owly_die "no device; connect one or pass --start-emulator"
adb -s "$SERIAL" wait-for-device
for _ in $(seq 1 180); do
    booted="$(adb -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')"
    [ "$booted" = "1" ] && break
    sleep 1
done
[ "$(adb -s "$SERIAL" shell getprop sys.boot_completed | tr -d '\r')" = "1" ] || owly_die "device did not finish booting"

adb -s "$SERIAL" install -r "$APK" > "${ARTIFACT_DIR}/install.log"
adb -s "$SERIAL" logcat -c
activity="$(adb -s "$SERIAL" shell cmd package resolve-activity --brief com.owly.mobile.debug | tail -1 | tr -d '\r')"
[ -n "$activity" ] || activity="com.owly.mobile.debug/com.owly.mobile.MainActivity"
adb -s "$SERIAL" shell am force-stop com.owly.mobile.debug
adb -s "$SERIAL" shell am start -n "$activity" > "${ARTIFACT_DIR}/launch.log"
sleep 2

# The QA skill requires UI-tree-derived inspection coordinates; this artifact
# is the source for any subsequent tap steps.
adb -s "$SERIAL" exec-out uiautomator dump /dev/tty > "${ARTIFACT_DIR}/ui-tree.xml" 2>/dev/null || true
adb -s "$SERIAL" exec-out screencap -p > "${ARTIFACT_DIR}/screen.png"
pid="$(adb -s "$SERIAL" shell pidof -s com.owly.mobile.debug 2>/dev/null | tr -d '\r' || true)"
if [ -n "$pid" ]; then
    adb -s "$SERIAL" logcat --pid "$pid" -d > "${ARTIFACT_DIR}/logcat.raw"
else
    adb -s "$SERIAL" logcat -b crash -d > "${ARTIFACT_DIR}/logcat.raw"
fi
sed -E 's/(Authorization: Bearer[[:space:]]+|X-Pairing-Code:[[:space:]]*)[^[:space:]]+/\1REDACTED/g; s/(token|api[_-]?key|pairing[_-]?code)[=:][^,[:space:]}]+/\1=REDACTED/Ig' \
    "${ARTIFACT_DIR}/logcat.raw" > "${ARTIFACT_DIR}/logcat.txt"
rm -f "${ARTIFACT_DIR}/logcat.raw"

if [ "${OWLY_RUN_CONNECTED:-0}" = "1" ]; then
    owly_gradle --no-daemon :app:connectedDebugAndroidTest > "${ARTIFACT_DIR}/connected-test.log" 2>&1
fi

if [ -n "${OWLY_BACKEND_URL:-}" ]; then
    "${SCRIPT_DIR}/backend-tls-gate.sh" "${OWLY_BACKEND_URL}" > "${ARTIFACT_DIR}/tls-gate.log" 2>&1
fi

if [ -n "${OWLY_VERIFY_RELEASE_APK:-}" ]; then
    "${SCRIPT_DIR}/verify-release-apk.sh" --apk "${OWLY_VERIFY_RELEASE_APK}" --serial "$SERIAL" \
        --require-signed > "${ARTIFACT_DIR}/release-installed.log" 2>&1
fi

if [ -n "$emulator_pid" ] && [ "${OWLY_KEEP_EMULATOR:-0}" != "1" ]; then
    kill "$emulator_pid" 2>/dev/null || true
fi

printf '%s\n' "QA evidence: ${ARTIFACT_DIR}" "Device: ${SERIAL}" "Activity: ${activity}"
