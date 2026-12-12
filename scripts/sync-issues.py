#!/usr/bin/env python3
"""Preview or synchronize the sanitized Android ticket backlog to GitHub.

The default mode performs no writes. Use ``--apply`` explicitly to create or
edit issues and to add REST API dependency relationships. The optional backend
issue is linked only when its repository and issue number are supplied with
``--apply``.
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path


TICKET_RE = re.compile(
    r"^## Ticket (?P<number>\d+) — (?P<title>.+?)\n\n(?P<body>.*?)(?=^## Ticket \d+ — |\Z)",
    re.MULTILINE | re.DOTALL,
)
MARKER_RE = re.compile(r"<!--\s*owly-mobile-ticket:\s*(\d+)\s*-->")
ABSOLUTE_PATH_RE = re.compile(r"/(?:Users|home|private)/[^\s)`]+")
SECRET_RE = re.compile(r"(?i)(bearer\s+)[A-Za-z0-9._~+/=-]{12,}")
API_VERSION = "2022-11-28"


@dataclass(frozen=True)
class Ticket:
    number: str
    title: str
    body: str

    @property
    def marker(self) -> str:
        return f"owly-mobile-ticket: {self.number}"

    @property
    def dependencies(self) -> list[str]:
        match = re.search(r"^\*\*Blocked by:\*\*\s*(.+)$", self.body, re.MULTILINE)
        if match is None or match.group(1).strip().lower().startswith("none"):
            return []
        return re.findall(r"\b(\d{2})\b", match.group(1))


def parse_tickets(path: Path) -> list[Ticket]:
    source = path.read_text(encoding="utf-8")
    tickets: list[Ticket] = []
    for match in TICKET_RE.finditer(source):
        number = match.group("number")
        title = match.group("title").strip()
        body = match.group("body").strip()
        marker = MARKER_RE.search(body)
        if marker is None or marker.group(1) != number:
            raise ValueError(f"ticket {number} is missing its stable marker")
        tickets.append(Ticket(number, title, body))
    if not tickets:
        raise ValueError(f"no ticket sections found in {path}")
    return tickets


def sanitize(body: str) -> str:
    """Keep issue bodies free of machine paths and bearer-like credentials."""
    body = ABSOLUTE_PATH_RE.sub("<local-path>", body)
    return SECRET_RE.sub(r"\1<redacted>", body)


def run_api(
    endpoint: str,
    *,
    method: str = "GET",
    payload: dict[str, object] | None = None,
    paginate: bool = False,
) -> object:
    """Call GitHub's REST API through the authenticated gh CLI."""
    command = [
        "gh",
        "api",
        "--method",
        method,
        "--header",
        "Accept: application/vnd.github+json",
        "--header",
        f"X-GitHub-Api-Version: {API_VERSION}",
    ]
    if paginate:
        command.extend(["--paginate", "--slurp"])
    command.append(endpoint)
    encoded = None
    if payload is not None:
        command.extend(["--input", "-"])
        encoded = json.dumps(payload, ensure_ascii=False)
    result = subprocess.run(
        command,
        check=True,
        text=True,
        input=encoded,
        capture_output=True,
    )
    if not result.stdout.strip():
        return []
    return json.loads(result.stdout)


def discover(repo: str, marker: str) -> list[dict[str, object]]:
    endpoint = f"repos/{repo}/issues?state=all&per_page=100"
    pages = run_api(endpoint, paginate=True)
    if not isinstance(pages, list):
        raise ValueError("GitHub returned a non-list issue page")
    issues = [issue for page in pages for issue in page] if pages and isinstance(pages[0], list) else pages
    marker_pattern = re.compile(
        rf"<!--\s*owly-mobile-ticket:\s*{re.escape(marker.rsplit(':', 1)[-1].strip())}\s*-->"
    )
    return [
        issue
        for issue in issues
        if isinstance(issue, dict)
        and "pull_request" not in issue
        and marker_pattern.search(str(issue.get("body", "")))
    ]


def issue(repo: str, number: str) -> dict[str, object]:
    value = run_api(f"repos/{repo}/issues/{number}")
    if not isinstance(value, dict):
        raise ValueError(f"GitHub returned an invalid issue for {repo}#{number}")
    return value


def upsert(repo: str, ticket: Ticket, body: str, match: dict[str, object] | None) -> dict[str, object]:
    payload = {"title": f"{ticket.number}: {ticket.title}", "body": body}
    if match is None:
        value = run_api(f"repos/{repo}/issues", method="POST", payload=payload)
    else:
        value = run_api(f"repos/{repo}/issues/{match['number']}", method="PATCH", payload=payload)
    if not isinstance(value, dict) or "number" not in value or "id" not in value:
        raise ValueError(f"GitHub returned an invalid issue mutation for ticket {ticket.number}")
    return value


def blocked_by(repo: str, issue_number: str) -> list[dict[str, object]]:
    value = run_api(f"repos/{repo}/issues/{issue_number}/dependencies/blocked_by")
    if not isinstance(value, list):
        raise ValueError("GitHub returned an invalid blocked_by list")
    return [item for item in value if isinstance(item, dict)]


def ensure_dependency(repo: str, issue_number: str, blocker_id: int) -> bool:
    """Add a dependency by global issue database ID if it is absent."""
    if any(item.get("id") == blocker_id for item in blocked_by(repo, issue_number)):
        return False
    run_api(
        f"repos/{repo}/issues/{issue_number}/dependencies/blocked_by",
        method="POST",
        payload={"issue_id": blocker_id},
    )
    return True


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--tasks",
        type=Path,
        default=Path("specs/001-android-client/tasks.md"),
        help="ticket markdown source",
    )
    parser.add_argument(
        "--repo",
        default="averyfreeman/owly-mobile",
        help="GitHub owner/name",
    )
    parser.add_argument(
        "--apply",
        action="store_true",
        help="create or edit GitHub issues; without this flag only preview",
    )
    parser.add_argument(
        "--backend-repo",
        default="averyfreeman/owly-backend",
        help="backend repository used for the optional streaming dependency",
    )
    parser.add_argument(
        "--backend-streaming-issue",
        help="backend issue number to block ticket 06; only used with --apply",
    )
    args = parser.parse_args()

    try:
        tickets = parse_tickets(args.tasks)
    except (OSError, ValueError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 2

    print(f"repository: {args.repo}")
    print(f"mode: {'apply' if args.apply else 'dry-run'}")
    if args.backend_streaming_issue and not args.apply:
        print("backend streaming linkage is shown only with --apply")

    issue_by_ticket: dict[str, dict[str, object]] = {}
    for ticket in tickets:
        body = sanitize(ticket.body)
        if body != ticket.body:
            print(f"warning: sanitized ticket {ticket.number} before synchronization")
        try:
            matches = discover(args.repo, ticket.marker)
        except (OSError, ValueError, subprocess.CalledProcessError, json.JSONDecodeError) as error:
            print(f"error: unable to inspect GitHub Issues: {error}", file=sys.stderr)
            return 3

        if len(matches) > 1:
            print(f"error: marker {ticket.marker!r} matches multiple issues", file=sys.stderr)
            return 4

        if matches:
            existing = matches[0]
            number = str(existing["number"])
            action = f"edit #{number}"
        else:
            existing = None
            action = "create"

        print(f"{action}: {ticket.number}: {ticket.title}")
        if args.apply:
            try:
                result = upsert(args.repo, ticket, body, existing)
            except (OSError, ValueError, subprocess.CalledProcessError, json.JSONDecodeError) as error:
                print(f"error: GitHub mutation failed for ticket {ticket.number}: {error}", file=sys.stderr)
                return 5
            issue_by_ticket[ticket.number] = result
            print(f"  issue #{result['number']} database id {result['id']}")

    if args.apply:
        for ticket in tickets:
            target = issue_by_ticket[ticket.number]
            target_number = str(target["number"])
            for dependency in ticket.dependencies:
                blocker = issue_by_ticket.get(dependency)
                if blocker is None:
                    print(
                        f"error: ticket {ticket.number} depends on ticket {dependency}, which was not synchronized",
                        file=sys.stderr,
                    )
                    return 6
                try:
                    added = ensure_dependency(args.repo, target_number, int(blocker["id"]))
                except (OSError, ValueError, subprocess.CalledProcessError, json.JSONDecodeError) as error:
                    print(f"error: dependency mutation failed for {ticket.number}: {error}", file=sys.stderr)
                    return 7
                print(f"  {'linked' if added else 'already linked'} blocker {dependency} -> {ticket.number}")

        if args.backend_streaming_issue:
            streaming = issue(args.backend_repo, args.backend_streaming_issue)
            streaming_id = streaming.get("id")
            ticket = issue_by_ticket.get("06")
            if not isinstance(streaming_id, int) or ticket is None:
                print("error: backend streaming issue or ticket 06 is invalid", file=sys.stderr)
                return 8
            try:
                added = ensure_dependency(args.repo, str(ticket["number"]), streaming_id)
            except (OSError, ValueError, subprocess.CalledProcessError, json.JSONDecodeError) as error:
                print(f"error: backend streaming dependency failed: {error}", file=sys.stderr)
                return 9
            print(
                f"  {'linked' if added else 'already linked'} backend {args.backend_repo}#{args.backend_streaming_issue} -> ticket 06"
            )

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
