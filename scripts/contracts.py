#!/usr/bin/env python3
"""Refresh, check, and capture the Android gateway contract.

The mobile contract is intentionally sourced from a Git object, not from a
mutable backend checkout. This keeps refreshes reproducible and makes a
working backend tree safe to inspect while another process is developing it.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path
from typing import Any, NoReturn
from urllib.error import HTTPError, URLError
from urllib.request import HTTPRedirectHandler, Request, build_opener


ROOT = Path(__file__).resolve().parents[1]
DEFAULT_BACKEND = ROOT.parent / "owly-backend"
BACKEND_REPOSITORY = "averyfreeman/owly-backend"
BACKEND_VERSION = "0.6.0"
BACKEND_COMMIT = "b3ecb39b01dc104cb002c3781084479edf2a83e6"
BACKEND_SPEC = "docs/openapi.json"
LOCK_FILE = ROOT / "contracts" / "contract.lock.json"
CONTRACT_FILES = (ROOT / "contracts" / "openapi.json", ROOT / "docs" / "openapi.json")
FIXTURE_ROOT = ROOT / "contracts" / "fixtures" / f"v{BACKEND_VERSION}"
LOCAL_OPENAPI_FIXTURE = FIXTURE_ROOT / "http" / "openapi-local.json"
SHARED_OPENAPI_FIXTURE = FIXTURE_ROOT / "http" / "openapi-shared.json"

SHARED_PATHS = {
    "/health",
    "/api/openapi.json",
    "/api/auth/login",
    "/api/auth/session",
    "/api/status",
    "/api/auth/logout",
    "/api/auth/owner/exchange",
    "/api/auth/owner/session",
    "/api/auth/owner/logout",
    "/api/providers",
    "/api/providers/openai-api/credential",
    "/api/providers/openai-api/credential/verify",
    "/api/providers/openai-codex/oauth",
    "/api/providers/openai-codex/oauth/{id}",
    "/api/providers/openai-codex/models",
    "/api/providers/openai-codex/model",
    "/api/chat",
    "/api/history",
    "/api/session/{thread_id}",
}

REQUIRED_PATHS = {
    "/api/openapi.json",
    "/api/providers",
    "/api/providers/openai-api/credential",
    "/api/providers/openai-api/credential/verify",
    "/api/providers/openai-codex/model",
    "/api/providers/openai-codex/models",
    "/api/providers/openai-codex/oauth",
    "/api/providers/openai-codex/oauth/{id}",
    "/api/chat",
    "/api/history",
    "/api/session/{thread_id}",
    "/ws/chat",
}


def fail(message: str) -> NoReturn:
    print(f"contracts: error: {message}", file=sys.stderr)
    raise SystemExit(1)


def git_bytes(backend: Path) -> bytes:
    if not backend.is_dir():
        fail(f"backend checkout does not exist: {backend}")
    check = subprocess.run(
        ["git", "-C", str(backend), "cat-file", "-e", f"{BACKEND_COMMIT}^{{commit}}"],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.PIPE,
        text=True,
    )
    if check.returncode:
        fail(
            f"backend checkout cannot resolve pinned commit {BACKEND_COMMIT}: "
            f"{check.stderr.strip()}"
        )
    result = subprocess.run(
        ["git", "-C", str(backend), "show", f"{BACKEND_COMMIT}:{BACKEND_SPEC}"],
        check=False,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    if result.returncode:
        fail(f"unable to read {BACKEND_SPEC} at {BACKEND_COMMIT}: {result.stderr.decode().strip()}")
    return result.stdout


def parse_spec(raw: bytes, source: str) -> dict[str, Any]:
    try:
        value = json.loads(raw)
    except json.JSONDecodeError as exc:
        fail(f"{source} is not valid JSON: {exc}")
    if not isinstance(value, dict):
        fail(f"{source} must contain a JSON object")
    if value.get("openapi") != "3.1.0":
        fail(f"{source} is not OpenAPI 3.1.0")
    info = value.get("info")
    if not isinstance(info, dict) or info.get("version") != BACKEND_VERSION:
        actual = info.get("version") if isinstance(info, dict) else None
        fail(f"{source} must declare backend version {BACKEND_VERSION}, found {actual!r}")
    paths = value.get("paths")
    if not isinstance(paths, dict):
        fail(f"{source} has no OpenAPI paths object")
    missing = sorted(REQUIRED_PATHS - paths.keys())
    if missing:
        fail(f"{source} is missing required paths: {', '.join(missing)}")
    return value


def write_if_changed(path: Path, content: bytes) -> bool:
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.exists() and path.read_bytes() == content:
        return False
    with tempfile.NamedTemporaryFile(dir=path.parent, prefix=f".{path.name}.", delete=False) as handle:
        handle.write(content)
        temporary = Path(handle.name)
    temporary.replace(path)
    return True


def lock_payload(raw: bytes) -> bytes:
    lock = {
        "backend": {
            "repository": BACKEND_REPOSITORY,
            "version": BACKEND_VERSION,
            "commit": BACKEND_COMMIT,
            "contract": BACKEND_SPEC,
        },
        "mobile": {
            "openapi": "3.1.0",
            "snapshot_sha256": hashlib.sha256(raw).hexdigest(),
            "snapshots": ["contracts/openapi.json", "docs/openapi.json"],
        },
    }
    return (json.dumps(lock, indent=2, sort_keys=True) + "\n").encode()


def shared_projection(raw: bytes) -> dict[str, Any]:
    """Reproduce the v0.6.0 shared router's deterministic OpenAPI projection."""
    document = json.loads(raw)
    paths = document["paths"]
    document["paths"] = {path: operation for path, operation in paths.items() if path in SHARED_PATHS}
    paths = document["paths"]
    paths["/api/auth/login"]["post"]["summary"] = "Redeem a host-issued employee invitation"
    paths["/api/auth/login"]["post"]["security"] = [{"pairingCode": []}]
    paths["/api/status"]["get"]["summary"] = "Inspect authentication on the shared gateway"
    paths["/api/status"]["get"]["responses"] = paths["/api/auth/session"]["get"]["responses"]
    paths["/api/chat"]["post"]["summary"] = "Send a text-only turn in an employee-owned conversation"
    paths["/api/chat"]["post"]["responses"].update(
        {
            "409": {"description": "A turn is already running on this thread"},
            "429": {"description": "Employee chat quota exceeded"},
            "502": {"description": "Model request failed"},
            "503": {"description": "Host's model provider is unavailable"},
            "504": {"description": "Model request timed out"},
        }
    )
    paths["/api/history"]["get"]["summary"] = "List the paired employee's conversations"
    paths["/api/session/{thread_id}"]["get"]["summary"] = "Read a conversation owned by the paired employee"
    for path, method in (
        ("/api/providers/openai-api/credential", "get"),
        ("/api/providers/openai-api/credential", "put"),
        ("/api/providers/openai-api/credential", "delete"),
        ("/api/providers/openai-api/credential/verify", "post"),
        ("/api/providers/openai-codex/oauth", "post"),
        ("/api/providers/openai-codex/oauth/{id}", "get"),
        ("/api/providers/openai-codex/oauth/{id}", "delete"),
        ("/api/providers/openai-codex/models", "get"),
        ("/api/providers/openai-codex/model", "post"),
        ("/api/auth/owner/session", "get"),
        ("/api/auth/owner/logout", "post"),
    ):
        paths[path][method]["security"] = [{"ownerBearerAuth": []}]
    schemas = document["components"]["schemas"]
    for name in ("LoginResponse", "SessionResponse"):
        required = schemas[name].get("required", [])
        if "employee_id" not in required:
            required.append("employee_id")
        schemas[name]["required"] = required
    return document


def refresh(backend: Path) -> int:
    raw = git_bytes(backend)
    spec = parse_spec(raw, f"{BACKEND_SPEC}@{BACKEND_COMMIT}")
    changed = [str(path.relative_to(ROOT)) for path in CONTRACT_FILES if write_if_changed(path, raw)]
    if write_if_changed(LOCK_FILE, lock_payload(raw)):
        changed.append(str(LOCK_FILE.relative_to(ROOT)))
    if write_if_changed(LOCAL_OPENAPI_FIXTURE, raw):
        changed.append(str(LOCAL_OPENAPI_FIXTURE.relative_to(ROOT)))
    shared_raw = (json.dumps(shared_projection(json.dumps(spec).encode()), indent=2) + "\n").encode()
    if write_if_changed(SHARED_OPENAPI_FIXTURE, shared_raw):
        changed.append(str(SHARED_OPENAPI_FIXTURE.relative_to(ROOT)))
    print(f"contracts: refreshed backend {BACKEND_VERSION} ({BACKEND_COMMIT})")
    print("contracts: changed " + (", ".join(changed) if changed else "nothing"))
    return 0


def load_lock() -> dict[str, Any]:
    if not LOCK_FILE.exists():
        fail(f"missing {LOCK_FILE.relative_to(ROOT)}; run refresh")
    try:
        value = json.loads(LOCK_FILE.read_text())
    except json.JSONDecodeError as exc:
        fail(f"{LOCK_FILE.relative_to(ROOT)} is not valid JSON: {exc}")
    if not isinstance(value, dict):
        fail(f"{LOCK_FILE.relative_to(ROOT)} must contain a JSON object")
    return value


def check(backend: Path, check_fixtures: bool = True) -> int:
    raw = git_bytes(backend)
    parse_spec(raw, f"{BACKEND_SPEC}@{BACKEND_COMMIT}")
    expected_hash = hashlib.sha256(raw).hexdigest()
    problems: list[str] = []
    for path in CONTRACT_FILES:
        if not path.exists():
            problems.append(f"missing {path.relative_to(ROOT)}")
        elif path.read_bytes() != raw:
            problems.append(f"{path.relative_to(ROOT)} differs from pinned backend snapshot")
    lock = load_lock()
    backend_lock = lock.get("backend", {})
    mobile_lock = lock.get("mobile", {})
    if backend_lock != {
        "commit": BACKEND_COMMIT,
        "contract": BACKEND_SPEC,
        "repository": BACKEND_REPOSITORY,
        "version": BACKEND_VERSION,
    }:
        problems.append("contracts/contract.lock.json backend pin is not exact")
    if mobile_lock.get("openapi") != "3.1.0":
        problems.append("contracts/contract.lock.json OpenAPI version is not 3.1.0")
    if mobile_lock.get("snapshot_sha256") != expected_hash:
        problems.append("contracts/contract.lock.json snapshot hash is stale")
    if mobile_lock.get("snapshots") != ["contracts/openapi.json", "docs/openapi.json"]:
        problems.append("contracts/contract.lock.json snapshot list is stale")
    if check_fixtures:
        problems.extend(validate_fixtures(raw))
    if problems:
        for problem in problems:
            print(f"contracts: mismatch: {problem}", file=sys.stderr)
        return 1
    print(f"contracts: check passed (backend {BACKEND_VERSION}, {BACKEND_COMMIT})")
    return 0


def validate_fixtures(raw: bytes) -> list[str]:
    problems: list[str] = []
    ws_local = FIXTURE_ROOT / "ws" / "local-complete-only.json"
    ws_gate = FIXTURE_ROOT / "ws" / "backend-streaming-gated.json"
    shared_http = FIXTURE_ROOT / "http" / "shared-saved-thread.json"
    for path in (ws_local, ws_gate, shared_http):
        if not path.exists():
            problems.append(f"missing versioned fixture {path.relative_to(ROOT)}")
            continue
        try:
            value = json.loads(path.read_text())
        except json.JSONDecodeError as exc:
            problems.append(f"{path.relative_to(ROOT)} is not valid JSON: {exc}")
            continue
        if value.get("contract_version") != BACKEND_VERSION:
            problems.append(f"{path.relative_to(ROOT)} has the wrong contract version")
    for path in (LOCAL_OPENAPI_FIXTURE, SHARED_OPENAPI_FIXTURE):
        if not path.exists():
            problems.append(f"missing versioned OpenAPI profile {path.relative_to(ROOT)}")
    if LOCAL_OPENAPI_FIXTURE.exists() and LOCAL_OPENAPI_FIXTURE.read_bytes() != raw:
        problems.append("local OpenAPI fixture differs from the pinned snapshot")
    if SHARED_OPENAPI_FIXTURE.exists():
        try:
            shared_value = json.loads(SHARED_OPENAPI_FIXTURE.read_text())
            expected_shared = shared_projection(raw)
            if shared_value != expected_shared:
                problems.append("shared OpenAPI fixture differs from the pinned shared projection")
            if set(shared_value.get("paths", {})) != SHARED_PATHS:
                problems.append("shared OpenAPI fixture does not contain exactly the 19 shared paths")
        except json.JSONDecodeError as exc:
            problems.append(f"{SHARED_OPENAPI_FIXTURE.relative_to(ROOT)} is not valid JSON: {exc}")
    if ws_local.exists():
        value = json.loads(ws_local.read_text())
        events = value.get("events", [])
        event_types = [event.get("type") for event in events if isinstance(event, dict)]
        if event_types != ["done"]:
            problems.append("local WebSocket fixture must contain exactly one done event")
        if value.get("transport") != "local-websocket-complete-only":
            problems.append("local WebSocket fixture transport is not complete-only")
    if ws_gate.exists():
        value = json.loads(ws_gate.read_text())
        if value.get("enabled") is not False or value.get("transport") != "backend-true-streaming-gate":
            problems.append("backend streaming fixture must remain disabled behind its gate")
    if shared_http.exists():
        value = json.loads(shared_http.read_text())
        routes = [step.get("request", {}).get("path") for step in value.get("steps", [])]
        for route in ("/api/chat", "/api/history", "/api/session/{thread_id}"):
            if route not in routes:
                problems.append(f"shared HTTP fixture is missing {route}")
    return problems



class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def fetch_json(base_url: str, route: str, token: str | None) -> tuple[int, dict[str, Any] | None, str | None]:
    url = base_url.rstrip("/") + route
    headers = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = Request(url, headers=headers)
    try:
        with build_opener(NoRedirect()).open(request, timeout=10) as response:
            raw = response.read()
            status = response.status
    except HTTPError as exc:
        raw = exc.read()
        status = exc.code
    except URLError as exc:
        return 0, None, str(exc.reason)
    try:
        value = json.loads(raw)
    except json.JSONDecodeError:
        return status, None, raw.decode(errors="replace")[:500]
    return status, value if isinstance(value, dict) else None, None


def capture_live(base_url: str, mode: str, token: str | None, output: Path) -> int:
    routes = {
        "local": ("/api/openapi.json", "/api/providers"),
        "shared": ("/health", "/api/openapi.json", "/api/providers", "/api/history"),
    }[mode]
    responses: dict[str, Any] = {}
    failures: list[str] = []
    for route in routes:
        status, body, error = fetch_json(base_url, route, token)
        entry: dict[str, Any] = {"status": status}
        if body is not None:
            entry["body"] = body
        if error:
            entry["error"] = error
        responses[route] = entry
        if status < 200 or status >= 300:
            failures.append(f"{route} returned {status}")
    openapi = responses.get("/api/openapi.json", {}).get("body")
    if isinstance(openapi, dict):
        try:
            parse_spec(json.dumps(openapi).encode(), f"live {base_url}/api/openapi.json")
        except SystemExit:
            failures.append("live OpenAPI snapshot is not the pinned 0.6.0 shape")
    fixture = {
        "contract_version": BACKEND_VERSION,
        "mode": mode,
        "routes": responses,
        "note": "Captured without credentials or bearer tokens; scrub dynamic values before committing.",
    }
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(fixture, indent=2, sort_keys=True) + "\n")
    print(f"contracts: captured {mode} live responses to {output}")
    if failures:
        for failure in failures:
            print(f"contracts: live warning: {failure}", file=sys.stderr)
        return 1
    return 0


def common_arguments(parser: argparse.ArgumentParser) -> None:
    parser.add_argument(
        "--backend",
        type=Path,
        default=DEFAULT_BACKEND,
        help=f"backend checkout containing the pinned Git object (default: {DEFAULT_BACKEND})",
    )


def parser() -> argparse.ArgumentParser:
    root = argparse.ArgumentParser(description=__doc__)
    common_arguments(root)
    commands = root.add_subparsers(dest="command", required=True)
    refresh_command = commands.add_parser("refresh", help="copy the pinned backend OpenAPI snapshot")
    common_arguments(refresh_command)
    check_command = commands.add_parser("check", help="verify snapshots, lock metadata, and fixtures")
    common_arguments(check_command)
    check_command.add_argument("--no-fixtures", action="store_true", help="skip fixture validation")
    capture_command = commands.add_parser("capture-live", help="capture local/shared HTTP responses")
    common_arguments(capture_command)
    capture_command.add_argument("--base-url", required=True)
    capture_command.add_argument("--mode", choices=("local", "shared"), required=True)
    capture_command.add_argument(
        "--token-env",
        default="OWLY_TOKEN",
        help="environment variable containing a bearer token (never pass tokens as CLI args)",
    )
    capture_command.add_argument("--output", type=Path, required=True)
    return root


def main(argv: list[str] | None = None) -> int:
    args = parser().parse_args(argv)
    if args.command == "refresh":
        return refresh(args.backend)
    if args.command == "check":
        return check(args.backend, not args.no_fixtures)
    if args.command == "capture-live":
        return capture_live(args.base_url, args.mode, os.environ.get(args.token_env), args.output)
    fail(f"unknown command {args.command}")


if __name__ == "__main__":
    raise SystemExit(main())
