#!/usr/bin/env python3
"""One tally of a pull request's changes from CI's jobs of the Mutants workflow.

  python3 scripts/mutants-merge/mutants_merge.py RESULTS 3

PIT runs every test once before it changes anything, to see which lines each reaches, and on a small pull request that
is nearly all of its half hour. So each job runs scripts/mutants.py on the same changes with its share of the test
classes (scripts/test-shards/shards.py). A test that catches a change catches it in the job that has the test, so a
change is caught when any job caught it, as in one run of all the tests.

RESULTS has a folder for each job, with its tally.txt, and its report when there were changes to make. Prints what
scripts/mutants.py does: the changes that lived, by file and line, then the tally.
"""
import argparse
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "mutants-part"))
from mutants_part import (
    key,
    tally,
)

NOTHING = "No lines of code changed in the app."


def outcome(status):
    """What the jobs say of one change, the most telling first. One that broke or hung a run in one job, with no
    job to catch it, is listed as that; and one no test reached is one no job's tests reached."""
    return {"KILLED": 0, "SURVIVED": 2, "NO_COVERAGE": 3}.get(status, 1)


def merge(reports):
    """Each change once, from the list of changes of each job. Every job makes the same changes."""
    jobs = [{key(change): change for change in report} for report in reports]
    for number, job in enumerate(jobs[1:], 2):
        if job.keys() != jobs[0].keys():
            raise SystemExit(f"Job {number} made {len(job)} changes and job 1 made {len(jobs[0])}, not the same ones, so they can't be put together.")
    return [min((job[change] for job in jobs), key=lambda found: outcome(found.get("status"))) for change in jobs[0]]


def one(folder, name):
    """The only file called [name] of a job."""
    found = list(folder.rglob(name))
    if len(found) != 1:
        raise SystemExit(f"{folder.name} has {len(found)} files called {name}, expected 1.")
    return found[0]


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("results", type=Path, help="a folder with one for each job")
    parser.add_argument("count", type=int, help="how many jobs there were")
    args = parser.parse_args(argv)

    jobs = sorted(path for path in args.results.iterdir() if path.is_dir())
    if len(jobs) != args.count:
        raise SystemExit(f"Expected the results of {args.count} jobs, found {len(jobs)}: {', '.join(job.name for job in jobs)}.")
    nothing = [NOTHING in one(job, "tally.txt").read_text(encoding="utf-8").splitlines() for job in jobs]
    if all(nothing):
        print(NOTHING)
        return 0
    changes = merge([list(ET.parse(one(job, "mutations.xml")).getroot()) for job in jobs])
    # Which of Compose's shapes each change is part of doesn't depend on the tests, so any job's file says it.
    # There's none when no change is part of one.
    rows, total = tally(changes, next(jobs[0].rglob("shapes.tsv"), jobs[0] / "shapes.tsv"))
    for row in rows:
        print(row)
    print(f"{total - len(rows)} of {total} changes caught by a test.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
