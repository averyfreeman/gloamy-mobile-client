#!/usr/bin/env bash
# Verify APK checksum, signature, package identity, and optionally installed bytes.

set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "${SCRIPT_DIR}/android-env.sh"
owly_select_android_sdk || true

APK=""
EXPECTED_SHA="${OWLY_EXPECTED_APK_SHA256:-}"
SERIAL="${OWLY_DEVICE_SERIAL:-}"
PACKAGE="${OWLY_PACKAGE_NAME:-com.owly.mobile}"
REQUIRE_SIGNED="${OWLY_REQUIRE_SIGNED:-0}"
while [ "$#" -gt 0 ]; do
    case "$1" in
        --apk) APK="$2"; shift 2 ;;
        --sha256) EXPECTED_SHA="$2"; shift 2 ;;
        --serial) SERIAL="$2"; shift 2 ;;
        --package) PACKAGE="$2"; shift 2 ;;
        --require-signed) REQUIRE_SIGNED=1; shift ;;
        *) owly_die "unknown option: $1" ;;
    esac
done
[ -n "$APK" ] || owly_die "usage: verify-release-apk.sh --apk path [--sha256 hex] [--serial serial]"
[ -f "$APK" ] || owly_die "APK not found: $APK"

actual_sha="$(owly_sha256 "$APK")"
[ -z "$EXPECTED_SHA" ] || [ "$actual_sha" = "$EXPECTED_SHA" ] || owly_die "APK SHA-256 mismatch"

# ZIP validation catches truncated artifacts before installation. Binary XML is
# intentionally not emitted to logs.
unzip -tq "$APK" >/dev/null

apksigner="$(find "${ANDROID_SDK_ROOT:-}" -path '*/build-tools/*/apksigner' -type f -perm -111 2>/dev/null | sort -V | tail -1 || true)"
if [ -n "$apksigner" ]; then
    if "$apksigner" verify "$APK" >/dev/null 2>&1; then
        "$apksigner" verify --print-certs "$APK" > "${APK}.certs.txt"
    elif [ "$REQUIRE_SIGNED" = "1" ]; then
        owly_die "APK is not signed"
    fi
elif [ "$REQUIRE_SIGNED" = "1" ]; then
    owly_die "apksigner unavailable while signed APK is required"
fi

if command -v aapt2 >/dev/null 2>&1; then
    package_name="$(aapt2 dump packagename "$APK" | tr -d '\r')"
    [ "$package_name" = "$PACKAGE" ] || owly_die "package mismatch: ${package_name:-unknown}"
elif command -v aapt >/dev/null 2>&1; then
    aapt_output="$(aapt dump badging "$APK")"
    printf '%s\n' "$aapt_output" | rg -q "package: name='${PACKAGE}'" || owly_die "package mismatch"
fi

if [ -n "$SERIAL" ]; then
    command -v adb >/dev/null 2>&1 || owly_die "adb is required for installed-artifact verification"
    remote="$(adb -s "$SERIAL" shell pm path "$PACKAGE" | sed -n 's/^package://p' | head -1 | tr -d '\r')"
    [ -n "$remote" ] || owly_die "${PACKAGE} is not installed on ${SERIAL}"
    installed="$(mktemp -t owly-installed-apk.XXXXXX)"
    trap 'rm -f "$installed"' EXIT
    adb -s "$SERIAL" pull "$remote" "$installed" >/dev/null
    installed_sha="$(owly_sha256 "$installed")"
    [ "$installed_sha" = "$actual_sha" ] || owly_die "installed APK differs from release artifact"
fi

printf '%s\n' "Verified APK: ${APK}" "SHA-256: ${actual_sha}" "Package: ${PACKAGE}"
