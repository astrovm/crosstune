#!/usr/bin/env python3
"""Starts CI on the default branch when the Gradle dependencies every CI job starts from are gone.

  python3 scripts/cache-prune/warm_caches.py [--dry-run]

Needs `gh` signed in with a token that may write Actions (GH_TOKEN in the workflow).

Only CI's run on the default branch saves them (.github/actions/jdk/action.yml names them, ci.yml saves them). So
when GitHub evicts them, or a month starts with none, every pull request's job resolves everything from the network
until the next merge, and fails when a repository doesn't answer. On 2026-11-30 that failed three jobs in a morning.

It starts no run while one is going there, or when one began in the last three hours, and no more than three in a
day. A run on a broken default branch saves nothing, and GitHub can evict what a run saved within hours (seen on
2026-11-30), so without the day's limit this would start CI again and again.
"""

import argparse
import re
import subprocess
import sys
from datetime import UTC, datetime, timedelta

from prune_caches import all_caches, gh_json

WORKFLOW = "ci.yml"
# The shared dependencies' key, as .github/actions/jdk/action.yml writes it: the kind, the runner's system, the month.
DEPENDENCIES = re.compile(
    r"^gradle-(mirror|central)-dependencies-v\d+-\w+-(\d{4}-\d{2})-"
)
KINDS = frozenset({"mirror", "central"})
QUIET = timedelta(hours=3)
STARTS_A_DAY = 3
# The runs of the default branch itself. The API's branch filter also lists a fork's pull request from a branch of
# the same name.
OWN_EVENTS = frozenset({"push", "workflow_dispatch"})


def missing(caches: list[dict], default_ref: str, month: str) -> list[str]:
    """The kinds of shared dependencies the default branch has no cache of for [month], from the API's entries."""
    kept = set()
    for cache in caches:
        key = DEPENDENCIES.match(cache["key"])
        if key and cache["ref"] == default_ref and key.group(2) == month:
            kept.add(key.group(1))
    return sorted(KINDS - kept)


def waits_for(runs: list[dict], now: datetime) -> str | None:
    """Why not to start CI now, from its runs on the default branch as the API lists them, or None to start it."""
    started = 0
    for run in runs:
        if run["event"] not in OWN_EVENTS:
            continue
        if run["status"] != "completed":
            return f"run {run['id']} is {run['status']}"
        age = now - datetime.fromisoformat(run["created_at"])
        if age < QUIET:
            return f"run {run['id']} began at {run['created_at']}"
        if run["event"] == "workflow_dispatch" and age < timedelta(days=1):
            started += 1
    if started >= STARTS_A_DAY:
        return f"{started} runs were started in the last day"
    return None


def main(argv: list[str], now: datetime | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument(
        "--dry-run", action="store_true", help="say what it would do, start nothing"
    )
    args = parser.parse_args(argv)
    now = now or datetime.now(UTC)
    branch = gh_json("api", "repos/{owner}/{repo}")["default_branch"]
    gone = missing(all_caches(), f"refs/heads/{branch}", now.strftime("%Y-%m"))
    if not gone:
        print(f"{branch} has this month's Gradle dependencies")
        return 0
    runs = gh_json(
        "api",
        "-X",
        "GET",
        f"repos/{{owner}}/{{repo}}/actions/workflows/{WORKFLOW}/runs",
        "-f",
        f"branch={branch}",
        "-f",
        # More than a day of them, so the day's starts are all in it: 28 was the most in a day of the last 100.
        "per_page=100",
    )["workflow_runs"]
    wait = waits_for(runs, now)
    print(f"{branch} has no {' or '.join(gone)} Gradle dependencies for this month")
    if wait:
        print(f"not starting {WORKFLOW}: {wait}")
    elif args.dry_run:
        print(f"would start {WORKFLOW} on {branch}")
    else:
        print(f"starting {WORKFLOW} on {branch}")
        # Without the matcher's whole test, which saves nothing. Not captured: when GitHub refuses, the log has
        # gh's reason.
        subprocess.run(
            ["gh", "workflow", "run", WORKFLOW, "--ref", branch, "-f", "matcher=false"],
            check=True,
        )
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
