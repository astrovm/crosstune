#!/usr/bin/env python3
"""Splits the app's unit test classes between CI jobs, so each job takes about as long as the others.

  python3 scripts/test-shards/shards.py others 2/4           # the classes the other 3 jobs run, for -PskipTests
  python3 scripts/test-shards/shards.py own 2/3 --forks 1    # the classes this job runs, for -PmutateTests
  python3 scripts/test-shards/shards.py check RESULTS 4      # after the jobs: each class ran in one of them
  python3 scripts/test-shards/shards.py seconds RESULTS...   # writes seconds.tsv again from runs' results

The classes come from the test sources, and how long each takes from seconds.tsv beside this file. An old or missing
time only makes the jobs less even: every class still runs. Take new times from the test-reports-N artifacts of a few
CI runs, one folder for each run.

Gradle gives a job's classes to its test processes in turn, by name, whatever each takes: in one job for every class,
one process ran for 23 minutes and the other for 17. So the split counts how long each process takes, not the job.
"""
import argparse
import re
import statistics
import sys
import xml.etree.ElementTree as ET
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCES = (ROOT / "app/src/test/java", ROOT / "app/src/sharedTest/kotlin")
SECONDS = Path(__file__).resolve().parent / "seconds.tsv"
# What app/build.gradle.kts leaves out of testDebugUnitTest: other tasks run these.
OTHER_TASKS = re.compile(r"com\.astrovm\.crosstune\.(?:(?:shots|songcheck|notices)\..+|GrowthTest)")
# A class at the start of a line, after its modifiers and annotations.
CLASS = re.compile(r"^(?:(?:@[\w.]+(?:\([^)\n]*\))?|public|internal|private|open|final|abstract|sealed|data)\s+)*(class|object|interface)\s+(\w+)", re.MULTILINE)
TEST = re.compile(r"^\s*@(?:org\.junit\.)?Test\b", re.MULTILINE)
# A class seconds.tsv doesn't have takes this long: a new one, or one that takes less than a second.
UNKNOWN = 0.5
# The split is even enough once its slowest process takes this much more than a perfect one's.
EVEN = 1.02


def test_classes(sources=SOURCES):
    """Each class testDebugUnitTest runs, by its full name, sorted as Gradle runs them."""
    found = set()
    for folder in sources:
        for file in folder.rglob("*"):
            if file.suffix not in (".kt", ".java"):
                continue
            text = file.read_text(encoding="utf-8")
            package = re.search(r"^package ([\w.]+)", text, re.MULTILINE)
            prefix = f"{package.group(1)}." if package else ""
            starts = list(CLASS.finditer(text))
            for match, after in zip(starts, [*starts[1:], None]):
                name = prefix + match.group(2)
                body = text[match.end() : after.start() if after else len(text)]
                if "abstract" not in match.group(0).split() and TEST.search(body) and not OTHER_TASKS.fullmatch(name):
                    found.add(name)
    return sorted(found)


def read_seconds(file=SECONDS):
    rows = (line.split("\t") for line in file.read_text(encoding="utf-8").splitlines())
    return {name: float(seconds) for name, seconds in rows}


def slowest(classes, seconds, forks):
    """How long the slowest of a job's [forks] processes takes, each given every [forks]th of the sorted classes."""
    return max(sum(seconds.get(name, UNKNOWN) for name in classes[fork::forks]) for fork in range(forks))


def split(classes, seconds, count, forks):
    """The classes of each of [count] jobs, each job's sorted. The same classes and times always split the same way."""

    def cost(jobs):
        return [slowest(job, seconds, forks) for job in jobs]

    def longest_first(name):
        return -seconds.get(name, UNKNOWN), name

    # The longest class first, each to the job with the least to do.
    jobs = [[] for _ in range(count)]
    for name in sorted(classes, key=longest_first):
        min(jobs, key=lambda job: sum(seconds.get(other, UNKNOWN) for other in job)).append(name)
    jobs = [sorted(job) for job in jobs]
    # Then a class at a time moves from the slowest job, or changes places with another's, while that makes both of the
    # two faster than the slowest was. Moving one also changes which process runs each class after it.
    perfect = sum(seconds.get(name, UNKNOWN) for name in classes) / count / forks
    costs = cost(jobs)
    while max(costs) > EVEN * perfect:
        changed = better(jobs, costs, seconds, forks)
        if changed is None:
            break
        for index, job in changed.items():
            jobs[index] = job
        costs = cost(jobs)
    return jobs


def better(jobs, costs, seconds, forks):
    """The slowest job and another with a class moved or swapped so both take less than the slowest did, or None."""
    worst = costs.index(max(costs))
    for index in sorted(range(len(jobs)), key=costs.__getitem__):
        if index == worst:
            continue
        for name in jobs[worst]:
            for other in [None, *jobs[index]]:
                mine = sorted([one for one in jobs[worst] if one != name] + ([other] if other else []))
                if slowest(mine, seconds, forks) >= costs[worst]:
                    continue
                theirs = sorted([one for one in jobs[index] if one != other] + [name])
                if slowest(theirs, seconds, forks) < costs[worst]:
                    return {worst: mine, index: theirs}
    return None


def results(folder):
    """Each class with a results file under [folder], with its tests, its skipped tests and its seconds."""
    found = {}
    for file in sorted(folder.rglob("TEST-*.xml")):
        suite = ET.parse(file).getroot()
        found[suite.get("name")] = (int(suite.get("tests")), int(suite.get("skipped")), float(suite.get("time")))
    return found


def check(folder, count, classes):
    """What is wrong with the results of [count] jobs, a folder each under [folder], and the tests they ran.
    Kover reads a missing coverage report as no coverage at all, without a word, so each job's has to be here."""
    problems = []
    jobs = sorted(path for path in folder.iterdir() if path.is_dir())
    if len(jobs) != count:
        problems.append(f"expected the results of {count} jobs, found {len(jobs)}: {', '.join(job.name for job in jobs)}")
    ran = defaultdict(list)
    tests = skipped = 0
    for job in jobs:
        reports = list(job.rglob("*.ic"))
        if len(reports) != 1:
            problems.append(f"{job.name} has {len(reports)} coverage reports, expected 1")
        for name, (all_tests, left_out, _) in results(job).items():
            ran[name].append(job.name)
            tests += all_tests
            skipped += left_out
    problems += [f"{name} ran in no job" for name in classes if name not in ran]
    problems += [f"{name} ran in {len(where)} jobs: {', '.join(where)}" for name, where in sorted(ran.items()) if len(where) > 1]
    # It ran in each job, as no job was told to skip it. In one job alone, that's a job that ran without the others.
    problems += [f"{name} isn't one of the classes test_classes() finds in the sources" for name in sorted(ran) if name not in classes]
    return problems, f"{tests} tests in {len(ran)} classes ran in {len(jobs)} jobs, {skipped} skipped."


def middle_seconds(runs):
    """Each class's middle time of [runs], of those it's in, without the ones as short as an unknown class."""
    times = defaultdict(list)
    for run in runs:
        for name, (_, _, seconds) in results(run).items():
            times[name].append(seconds)
    middle = {name: statistics.median(seconds) for name, seconds in times.items()}
    return {name: round(seconds, 1) for name, seconds in sorted(middle.items()) if seconds >= 1}


def job_of(text):
    """2/4 as (2, 4)."""
    number, _, count = text.partition("/")
    if not (number.isdecimal() and count.isdecimal() and 1 <= int(number) <= int(count)):
        raise argparse.ArgumentTypeError(f"{text} isn't a job of some, such as 2/4")
    return int(number), int(count)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)
    for command, says in (("others", "the classes the other jobs run, one a line"), ("own", "the classes this job runs, with commas")):
        plan = commands.add_parser(command, help=says)
        plan.add_argument("job", type=job_of, help="which job of how many, such as 2/4")
        plan.add_argument("--forks", type=int, default=2, help="how many test processes each job runs at once")
    checked = commands.add_parser("check", help="fail unless each class ran in one job")
    checked.add_argument("results", type=Path, help="a folder with one for each job's results")
    checked.add_argument("count", type=int, help="how many jobs there were")
    timed = commands.add_parser("seconds", help="write seconds.tsv from the results of some runs")
    timed.add_argument("results", type=Path, nargs="+", help="a folder for each run")
    args = parser.parse_args(argv)

    if args.command == "seconds":
        SECONDS.write_text("".join(f"{name}\t{seconds}\n" for name, seconds in middle_seconds(args.results).items()), encoding="utf-8")
        return 0
    classes = test_classes()
    if args.command == "check":
        problems, tally = check(args.results, args.count, classes)
        print(tally)
        for problem in problems:
            print(f"::error::{problem}")
        return 1 if problems else 0
    number, count = args.job
    jobs = split(classes, read_seconds(), count, args.forks)
    own = jobs.pop(number - 1)
    if args.command == "own":
        print(",".join(own))
    else:
        print("\n".join(sorted(name for job in jobs for name in job)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
