#!/usr/bin/env python3
"""Deterministic local-only HTTP(S) fixture for Android pairing smoke tests.

The fixture accepts only synthetic pairing code 246810 by default, emits a
synthetic owly_fixture_* token, and never logs request headers or bodies.
"""

from __future__ import annotations

import argparse
import json
import os
import ssl
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
CONTRACT = Path(os.environ.get("OWLY_FIXTURE_CONTRACT", ROOT / "contracts" / "openapi.json"))
PAIRING_CODE = os.environ.get("OWLY_FIXTURE_PAIRING_CODE", "246810")
TOKEN = "owly_fixture_token_v1"
EXPIRES_AT = "2099-01-01T00:00:00Z"


def load_contract() -> dict[str, Any]:
    try:
        return json.loads(CONTRACT.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise SystemExit(f"fixture contract unavailable: {CONTRACT}: {exc}") from exc


CONTRACT_BODY = load_contract()


class FixtureHandler(BaseHTTPRequestHandler):
    server_version = "OwlyFixture/1"

    def log_message(self, *_args: object) -> None:
        return

    def _body(self, status: int, value: Any) -> None:
        payload = json.dumps(value, sort_keys=True, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def _authorized(self) -> bool:
        return self.headers.get("Authorization", "") == f"Bearer {TOKEN}"

    def _json_request(self) -> dict[str, Any]:
        length = int(self.headers.get("Content-Length", "0"))
        return json.loads(self.rfile.read(length) or b"{}")

    def do_GET(self) -> None:  # noqa: N802
        if self.path == "/health":
            self._body(200, {"status": "ok", "fixture": True})
        elif self.path == "/api/openapi.json":
            self._body(200, CONTRACT_BODY)
        elif self.path == "/api/auth/session" and self._authorized():
            self._body(200, {"authenticated": True})
        else:
            self._body(401 if self.path.startswith("/api/") else 404, {"detail": "not found"})

    def do_POST(self) -> None:  # noqa: N802
        if self.path == "/api/auth/login":
            try:
                body = self._json_request()
            except (ValueError, TypeError):
                self._body(400, {"detail": "invalid json"})
                return
            valid = (
                self.headers.get("X-Pairing-Code") == PAIRING_CODE
                and body.get("client") == "mobile-android"
                and body.get("ttl_secs") == 2_592_000
            )
            if valid:
                self._body(
                    200,
                    {
                        "paired": True,
                        "token": TOKEN,
                        "expires_at": EXPIRES_AT,
                        "ttl_secs": 2_592_000,
                        "client": "mobile-android",
                    },
                )
            else:
                self._body(401, {"detail": "invalid pairing code"})
        elif self.path == "/api/auth/logout" and self._authorized():
            self._body(200, {"ok": True})
        elif self.path == "/api/chat" and self._authorized():
            self._body(
                200,
                {
                    "response": "Fixture reply: deterministic success.",
                    "model": "fixture-model",
                    "thread_id": "fixture-thread-001",
                },
            )
        else:
            self._body(401 if self.path.startswith("/api/") else 404, {"detail": "not found"})


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=0)
    parser.add_argument("--tls-cert", type=Path)
    parser.add_argument("--tls-key", type=Path)
    args = parser.parse_args()
    if bool(args.tls_cert) != bool(args.tls_key):
        parser.error("--tls-cert and --tls-key must be supplied together")

    httpd = ThreadingHTTPServer((args.host, args.port), FixtureHandler)
    scheme = "http"
    if args.tls_cert:
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(args.tls_cert, args.tls_key)
        httpd.socket = context.wrap_socket(httpd.socket, server_side=True)
        scheme = "https"
    host, port = httpd.server_address[:2]
    print(f"FIXTURE_BASE_URL={scheme}://{host}:{port}", flush=True)
    print("FIXTURE_READY=1", flush=True)
    print(f"FIXTURE_EXPIRES_AT={EXPIRES_AT}", flush=True)
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        httpd.server_close()


if __name__ == "__main__":
    main()
