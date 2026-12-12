#!/usr/bin/env bash
# Optional real-gateway gate. It refuses cleartext and only sends credentials
# when OWLY_RUN_AUTH_GATE=1 is explicitly set.

set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "${SCRIPT_DIR}/android-env.sh"

BASE_URL="${1:-${OWLY_BACKEND_URL:-}}"
[ -n "$BASE_URL" ] || owly_die "set OWLY_BACKEND_URL or pass an HTTPS base URL"
PROFILE="${OWLY_GATEWAY_PROFILE:-local}"
case "$BASE_URL" in
    https://*) ;;
    *) owly_die "TLS gate requires an https:// endpoint" ;;
esac
BASE_URL="${BASE_URL%/}"
if [ "${OWLY_GATEWAY_PROFILE:-local}" = "shared" ]; then
    CONTRACT_PATH="${OWLY_CONTRACT_PATH:-${OWLY_SHARED_CONTRACT_PATH:-${OWLY_REPO_ROOT}/contracts/fixtures/v0.6.0/http/openapi-shared.json}}"
else
    CONTRACT_PATH="${OWLY_CONTRACT_PATH:-${OWLY_REPO_ROOT}/contracts/openapi.json}"
fi
[ -f "$CONTRACT_PATH" ] || owly_die "contract snapshot not found: $CONTRACT_PATH"

tmp_dir="$(mktemp -d -t owly-tls-gate.XXXXXX)"
trap 'rm -rf "$tmp_dir"' EXIT
curl_args=(--fail --silent --show-error --max-redirs 0 --proto '=https' --tlsv1.2 --connect-timeout 10 --max-time 30)
if [ -n "${OWLY_BACKEND_CA_CERT:-}" ]; then
    curl_args+=(--cacert "$OWLY_BACKEND_CA_CERT")
fi

curl "${curl_args[@]}" "${BASE_URL}/health" > "${tmp_dir}/health.json"
curl "${curl_args[@]}" "${BASE_URL}/api/openapi.json" > "${tmp_dir}/openapi.json"
jq -S -c . "$CONTRACT_PATH" > "${tmp_dir}/expected.json"
jq -S -c . "${tmp_dir}/openapi.json" > "${tmp_dir}/actual.json"
cmp -s "${tmp_dir}/expected.json" "${tmp_dir}/actual.json" || owly_die "backend OpenAPI differs from pinned snapshot"

if [ "${OWLY_RUN_AUTH_GATE:-0}" = "1" ]; then
    pairing_code="${OWLY_PAIRING_CODE:-}"
    [ -n "$pairing_code" ] || owly_die "OWLY_PAIRING_CODE is required for the auth gate"
    printf '%s\n' '{"client":"mobile-android","ttl_secs":2592000}' > "${tmp_dir}/login.json"
    curl "${curl_args[@]}" -X POST -H "X-Pairing-Code: ${pairing_code}" \
        -H 'Content-Type: application/json' --data-binary "@${tmp_dir}/login.json" \
        "${BASE_URL}/api/auth/login" > "${tmp_dir}/login-response.json"
    token="$(jq -r '.token // empty' "${tmp_dir}/login-response.json" 2>/dev/null || true)"
    [[ "$token" == owly_* ]] || owly_die "auth gate did not receive an Owly token"
    curl "${curl_args[@]}" -H "Authorization: Bearer ${token}" "${BASE_URL}/api/auth/session" > "${tmp_dir}/session.json"
    curl "${curl_args[@]}" -X POST -H "Authorization: Bearer ${token}" "${BASE_URL}/api/auth/logout" > "${tmp_dir}/logout.json"
fi

printf '%s\n' "TLS gate passed (${PROFILE} profile)" "Pinned contract snapshot verified"
