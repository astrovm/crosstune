#!/usr/bin/env python3
"""Mutation testing on what a branch changed: PIT changes the app's changed lines a little, one
change at a time, and runs the tests that cover each. A change no test notices is a missing test.

  python3 scripts/mutants.py                        # what this branch changed from origin/main
  python3 scripts/mutants.py HEAD~1                 # from somewhere else
  python3 scripts/mutants.py --gradle "sh run.sh"   # Gradle run some other way, like in a container

Uncommitted changes count too. Lists the changes that lived, by file and line, and exits 1 if any
did; PIT's full report is in app/build/reports/pitest/debug/. Exits 2, with no tally, if PIT ran none
of a parameterized test class's tests, as it once missed all of them (Issue #1560).
"""
import argparse
import re
import shlex
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(Path(__file__).resolve().parent / "mutants-part"))
from mutants_part import CODE, SHAPES, lived  # noqa: E402  the weekly run lists changes the same way

SOURCES = "app/src/main/java/"
TESTS = ROOT / "app/src/test/java"
LINES = ROOT / "app/build/mutants/changed-lines.txt"
REPORT = ROOT / "app/build/reports/pitest/debug/mutations.xml"


def changed_lines(base):
    """Each changed line of code, as "com/astrovm/crosstune/File.kt:12", the way PIT names one."""
    since = subprocess.run(["git", "merge-base", base, "HEAD"], cwd=ROOT, check=True, capture_output=True, text=True).stdout.strip()
    diff = subprocess.run(["git", "diff", "-U0", "--no-color", since, "--", SOURCES], cwd=ROOT, check=True, capture_output=True, text=True).stdout
    lines, file = [], None
    for line in diff.splitlines():
        if line.startswith("+++ "):
            path = line[4:].removeprefix("b/")
            file = path.removeprefix(SOURCES) if path.endswith(CODE) else None
        elif line.startswith("@@") and file:
            start, _, count = re.match(r"@@ -\S+ \+(\d+)(,(\d+))? @@", line).groups()
            lines += [f"{file}:{n}" for n in range(int(start), int(start) + int(count or 1))]
    return lines


def parameterized(tests=TESTS):
    """Each test class run once for each of its cases, as "com.astrovm.crosstune.CardToolsFitTest". PIT's own
    JUnit 4 finder found none of their tests; tools/pitest-changed-lines finds them now."""
    names = []
    for file in sorted(tests.rglob("*.kt")):
        text = file.read_text(encoding="utf-8")
        package = re.search(r"^package ([\w.]+)", text, re.MULTILINE)
        prefix = f"{package.group(1)}." if package else ""
        # The class's other annotations and its modifiers may come between the runner and its name.
        runs = r"@RunWith\(\w*Parameterized\w*::class\)\s*(?:@[\w.]+(?:\([^)]*\))?\s*)*(?:\w+\s+)*?class (\w+)"
        names += [prefix + name for name in re.findall(runs, text)]
    return names


def gradle(command):
    """Runs Gradle, its output passed on as it comes, and gives the test classes PIT gathered coverage for, which
    its verbose output names one test at a time."""
    ran = set()
    # A byte that isn't UTF-8, like a time PIT writes in the system's own encoding, is shown as "�" rather than ending the run.
    with subprocess.Popen(command, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace") as process:
        for line in process.stdout:
            print(line, end="", flush=True)
            ran.update(re.findall(r"Gathering coverage for test Description \[testClass=([\w.$]+),", line))
    if process.returncode:
        raise subprocess.CalledProcessError(process.returncode, command)
    return ran


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("base", nargs="?", default="origin/main")
    parser.add_argument("--gradle", default="./gradlew", help="how to run Gradle")
    args = parser.parse_args()

    lines = changed_lines(args.base)
    if not lines:
        print("No lines of code changed in the app.")
        return 0
    LINES.parent.mkdir(parents=True, exist_ok=True)
    LINES.write_text("\n".join(lines) + "\n")
    print(f"{len(lines)} changed lines in {len({line.split(':')[0] for line in lines})} files.")
    REPORT.unlink(missing_ok=True)
    SHAPES.unlink(missing_ok=True)
    # Verbose, as only then does PIT say why a test failed before any change: quiet, it names the
    # test and nothing else, and a test that fails once in a while can't be looked into. Verbose, it
    # names each test it runs, too.
    ran = gradle([*shlex.split(args.gradle), ":app:pitestDebug", f"-PmutateLines={LINES}", "-PmutateVerbose=true"])

    # A change only these tests catch would read as one no test covers, so no tally is better than that one.
    unrun = [name for name in parameterized(TESTS) if name not in ran]
    if unrun:
        print(f"PIT ran none of the tests of {', '.join(unrun)}: the plugin that finds them is NestedTestsPlugin, in tools/pitest-changed-lines.", file=sys.stderr)
        return 2

    rows, total = lived(REPORT)
    for row in rows:
        print(row)
    print(f"{total - len(rows)} of {total} changes caught by a test.")
    return 1 if rows else 0


if __name__ == "__main__":
    sys.exit(main())
