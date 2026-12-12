#!/usr/bin/env bash
# Shared, side-effect-free environment helpers for Owly Android scripts.
# Intended to be sourced; it exports paths and helper functions only.

set -euo pipefail

OWLY_REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OWLY_ANDROID_ROOT="${OWLY_REPO_ROOT}/android"
export OWLY_REPO_ROOT OWLY_ANDROID_ROOT

owly_die() {
    printf 'owly-android: %s\n' "$*" >&2
    return 1
}

owly_java_home_candidates() {
    local user_home="${HOME:-}"
    printf '%s\n' \
        "${JAVA_HOME:-}" \
        "/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home" \
        "/usr/local/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home" \
        "${user_home}/.sdkman/candidates/java/17.0.*/"
}

owly_select_java17() {
    local candidate major expanded
    while IFS= read -r candidate; do
        [ -n "$candidate" ] || continue
        for expanded in $candidate; do
            [ -x "${expanded}/bin/java" ] || continue
            major="$(${expanded}/bin/java -version 2>&1 | awk -F '[".]' '/version/ { print $2; exit }')"
            if [ "$major" = "17" ]; then
                export JAVA_HOME="$expanded"
                export PATH="${JAVA_HOME}/bin:${PATH}"
                return 0
            fi
        done
    done < <(owly_java_home_candidates)
    return 1
}

owly_require_java17() {
    owly_select_java17 || owly_die "JDK 17 is required; run scripts/bootstrap-android.sh"
    local major
    major="$(java -version 2>&1 | awk -F '[".]' '/version/ { print $2; exit }')"
    [ "$major" = "17" ] || owly_die "expected JDK 17, found Java ${major:-unknown}"
}

owly_require_wrapper() {
    [ -x "${OWLY_ANDROID_ROOT}/gradlew" ] || owly_die "missing android/gradlew"
}

owly_sdk_candidates() {
    local user_home="${HOME:-}"
    printf '%s\n' \
        "${ANDROID_SDK_ROOT:-}" \
        "${ANDROID_HOME:-}" \
        "${user_home}/Library/Android/sdk" \
        "${user_home}/Android/Sdk" \
        "/opt/homebrew/share/android-commandlinetools"
}

owly_select_android_sdk() {
    local candidate
    while IFS= read -r candidate; do
        [ -n "$candidate" ] || continue
        [ -d "$candidate" ] || continue
        if [ -x "${candidate}/platform-tools/adb" ] || [ -x "${candidate}/cmdline-tools/latest/bin/sdkmanager" ]; then
            export ANDROID_SDK_ROOT="$candidate"
            export ANDROID_HOME="$candidate"
            export PATH="${ANDROID_SDK_ROOT}/platform-tools:${ANDROID_SDK_ROOT}/emulator:${ANDROID_SDK_ROOT}/cmdline-tools/latest/bin:${PATH}"
            return 0
        fi
    done < <(owly_sdk_candidates)
    return 1
}

owly_find_sdkmanager() {
    if command -v sdkmanager >/dev/null 2>&1; then
        command -v sdkmanager
        return 0
    fi
    if [ -n "${ANDROID_SDK_ROOT:-}" ] && [ -x "${ANDROID_SDK_ROOT}/cmdline-tools/latest/bin/sdkmanager" ]; then
        printf '%s\n' "${ANDROID_SDK_ROOT}/cmdline-tools/latest/bin/sdkmanager"
        return 0
    fi
    return 1
}

owly_find_avdmanager() {
    if command -v avdmanager >/dev/null 2>&1; then
        command -v avdmanager
        return 0
    fi
    if [ -n "${ANDROID_SDK_ROOT:-}" ] && [ -x "${ANDROID_SDK_ROOT}/cmdline-tools/latest/bin/avdmanager" ]; then
        printf '%s\n' "${ANDROID_SDK_ROOT}/cmdline-tools/latest/bin/avdmanager"
        return 0
    fi
    return 1
}

owly_sdkmanager_or_empty() { owly_find_sdkmanager 2>/dev/null || true; }
owly_avdmanager_or_empty() { owly_find_avdmanager 2>/dev/null || true; }

owly_gradle() {
    owly_require_wrapper
    owly_select_android_sdk || true
    (cd "${OWLY_ANDROID_ROOT}" && ./gradlew "$@")
}

owly_sha256() {
    if command -v shasum >/dev/null 2>&1; then
        shasum -a 256 "$1" | awk '{ print $1 }'
    else
        sha256sum "$1" | awk '{ print $1 }'
    fi
}
