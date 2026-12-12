#!/usr/bin/env bash
# Provision and verify the reproducible local Android toolchain.

set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "${SCRIPT_DIR}/android-env.sh"

install_host_toolchain() {
    local brew_cmd
    brew_cmd="$(command -v brew || true)"
    if ! owly_select_java17; then
        [ -n "$brew_cmd" ] || owly_die "JDK 17 missing and Homebrew is unavailable"
        "$brew_cmd" install openjdk@17
    fi
    owly_require_java17
    if ! command -v gradle >/dev/null 2>&1 && [ -n "$brew_cmd" ]; then
        "$brew_cmd" install gradle
    fi
}

install_android_sdk() {
    owly_select_android_sdk || true
    local sdkmanager
    sdkmanager="$(owly_sdkmanager_or_empty)"
    if [ -z "$sdkmanager" ]; then
        printf '%s\n' "Android SDK not found. Install command-line tools and set ANDROID_SDK_ROOT." >&2
        printf '%s\n' "The Gradle project is ready for SDK platform 36 and build-tools 36.0.0." >&2
        return 0
    fi
    export OWLY_SDKMANAGER="$sdkmanager"
    if [ "${OWLY_BOOTSTRAP_INSTALL_SDK:-0}" = "1" ]; then
        yes | "$sdkmanager" --licenses >/dev/null || true
        "$sdkmanager" "platform-tools" "platforms;android-36" "build-tools;36.0.0"
        if [ "${OWLY_BOOTSTRAP_INSTALL_EMULATOR:-0}" = "1" ]; then
            "$sdkmanager" "emulator" "system-images;android-36;google_apis;arm64-v8a"
        fi
    else
        printf '%s\n' "SDK manager found; set OWLY_BOOTSTRAP_INSTALL_SDK=1 to install pinned SDK packages." >&2
    fi
}

install_host_toolchain
install_android_sdk
owly_require_wrapper

printf '%s\n' "JDK_HOME=${JAVA_HOME}"
java -version 2>&1 | sed -n '1p'
owly_gradle --version | sed -n '1,16p'
owly_gradle --no-daemon printAndroidToolchain
printf '%s\n' "Android bootstrap complete. Run scripts/ci-android.sh for checks."
