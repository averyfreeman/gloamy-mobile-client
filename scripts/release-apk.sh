#!/usr/bin/env bash
# Build and verify the release APK. Signing is protected and opt-in.
# Local builds without OWLY_RELEASE_* variables intentionally produce an
# unsigned APK; CI must provide protected secrets and set OWLY_REQUIRE_SIGNED=1.

set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "${SCRIPT_DIR}/android-env.sh"
owly_require_java17
owly_require_wrapper
owly_select_android_sdk || true

ARTIFACT_DIR="${OWLY_RELEASE_ARTIFACT_DIR:-${OWLY_REPO_ROOT}/artifacts/android-release}"
VERIFY_ONLY=0
while [ "$#" -gt 0 ]; do
    case "$1" in
        --verify-only) VERIFY_ONLY=1; shift ;;
        --artifact-dir) ARTIFACT_DIR="$2"; shift 2 ;;
        *) owly_die "unknown option: $1" ;;
    esac
done
mkdir -p "$ARTIFACT_DIR"

is_signed_env=1
for name in OWLY_RELEASE_KEYSTORE OWLY_RELEASE_KEYSTORE_PASSWORD OWLY_RELEASE_KEY_ALIAS OWLY_RELEASE_KEY_PASSWORD; do
    if [ -z "${!name:-}" ]; then is_signed_env=0; fi
done

if [ "$VERIFY_ONLY" -eq 0 ]; then
    if [ "$is_signed_env" -eq 1 ] && [ ! -f "${OWLY_RELEASE_KEYSTORE}" ]; then
        owly_die "OWLY_RELEASE_KEYSTORE does not point to a file"
    fi
    owly_gradle --no-daemon :app:clean :app:assembleRelease
fi

unsigned="${OWLY_ANDROID_ROOT}/app/build/outputs/apk/release/app-release-unsigned.apk"
signed="${OWLY_ANDROID_ROOT}/app/build/outputs/apk/release/app-release.apk"
if [ "$is_signed_env" -eq 1 ] && [ -f "$signed" ]; then
    source_apk="$signed"
elif [ -f "$unsigned" ]; then
    source_apk="$unsigned"
else
    owly_die "release APK not found under app/build/outputs/apk/release"
fi

if [ "${OWLY_REQUIRE_SIGNED:-0}" = "1" ]; then
    [ "$is_signed_env" -eq 1 ] || owly_die "protected signing variables are required"
    [ "$source_apk" = "$signed" ] || owly_die "release build produced an unsigned APK"
fi

artifact="${ARTIFACT_DIR}/$(basename "$source_apk")"
cp "$source_apk" "$artifact"
checksum="$(owly_sha256 "$artifact")"
printf '%s  %s\n' "$checksum" "$(basename "$artifact")" > "${artifact}.sha256"

signed_status=false
if [ "$source_apk" = "$signed" ]; then signed_status=true; fi
cat > "${ARTIFACT_DIR}/manifest.json" <<EOF
{
  "artifact": "$(basename "$artifact")",
  "sha256": "${checksum}",
  "signed": ${signed_status},
  "applicationId": "com.owly.mobile",
  "variant": "release",
  "publishing": "disabled"
}
EOF

if [ "$signed_status" = true ]; then
    apksigner="$(find "${ANDROID_SDK_ROOT:-}" -path '*/build-tools/*/apksigner' -type f -perm -111 2>/dev/null | sort -V | tail -1 || true)"
    [ -n "$apksigner" ] || owly_die "apksigner is required to verify a signed release APK"
    "$apksigner" verify --verbose "$artifact" > "${ARTIFACT_DIR}/apksigner.txt"
else
    printf '%s\n' "unsigned local artifact; protected signing was not requested" > "${ARTIFACT_DIR}/apksigner.txt"
fi

printf '%s\n' "Release artifact: ${artifact}" "SHA-256: ${checksum}" "Signed: ${signed_status}"
