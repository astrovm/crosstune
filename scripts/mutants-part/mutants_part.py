#!/usr/bin/env python3
"""One part of mutation testing on all of the app's code, for the weekly run: every Kotlin line,
in order, split into N equal parts. PIT changes the part's lines a little, one change at a time,
through the same plugin scripts/mutants.py uses on a branch's diff.

  python3 scripts/mutants-part/mutants_part.py 3 64
  python3 scripts/mutants-part/mutants_part.py 3 64 --gradle "sh run.sh" --lived lived.txt

Lists the changes that lived, by file and line, and writes them to --lived. A test that fails before
any change is left out rather than stopping the part, and named in --failing: what only it catches then
reads as lived. PIT runs verbose, so the log says why it failed. Exits 0 when the run got to its tally,
whatever lived; only a broken run fails.
"""
import argparse
import shlex
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCES = ROOT / "app/src/main/java"
LINES = ROOT / "app/build/mutants/part-lines.txt"
REPORT = ROOT / "app/build/reports/pitest/debug/mutations.xml"
# The tests that failed before any change, which PIT left out, as the PIT plugin in tools/pitest-changed-lines writes them.
FAILING = ROOT / "app/build/reports/pitest/debug/failing-tests.txt"
# Which of Compose's shapes each mutant is part of, as the PIT plugin in tools/pitest-changed-lines writes it.
SHAPES = ROOT / "app/build/mutants/shapes.tsv"
# The app's code: Kotlin, and the few classes in Java that Kotlin would add bridges to which PIT never sees run.
CODE = (".kt", ".java")


def all_lines(sources=SOURCES):
    """Every line of every file of code, as "com/astrovm/crosstune/File.kt:12", the way PIT names one."""
    lines = []
    for file in sorted(path for path in sources.rglob("*") if path.suffix in CODE):
        name = file.relative_to(sources).as_posix()
        count = len(file.read_text(encoding="utf-8").splitlines())
        lines += [f"{name}:{n}" for n in range(1, count + 1)]
    return lines


def part(lines, k, n):
    """The kth of n parts, 0-based, as equal as whole lines allow."""
    if not 0 <= k < n:
        raise ValueError(f"part {k} isn't one of 0 to {n - 1}")
    return lines[len(lines) * k // n : len(lines) * (k + 1) // n]


def shapes(file=SHAPES):
    """Each mutant's Compose shape, by class, method, descriptor, mutator and instruction: (shape, names)."""
    if not file.exists():
        return {}
    found = {}
    for line in file.read_text(encoding="utf-8").splitlines():
        clazz, method, desc, mutator, index, shape, names = line.split("\t")
        found[(clazz, method, desc, mutator, index)] = (shape, [name for name in names.split(",") if name])
    return found


def label(shape, names, status, composed=True):
    """What a mutant of a Compose shape is, and what test kills it, or why none can. A restart no test reached
    reads no state only when a test [composed] reached that restart: its check of the scope ran."""
    listed = ", ".join(names)
    if shape == "DEFAULT":
        return f"$default mask of {listed or 'a parameter'}: test a call that passes it and one that leaves the default"
    if shape == "REMEMBER":
        return f"remember keys {listed or 'unnamed'}: change one key alone and check the result is worked out again"
    if shape == "BITS":
        return f"$dirty/$changed bits of {listed or 'its parameters'}: change it alone and check the screen follows"
    if status == "NO_COVERAGE" and not composed:
        return "restart: no test reaches this path, so compose it in one first"
    if status == "NO_COVERAGE":
        return "restart bookkeeping: the composable reads no state, so the call never runs"
    return "restart: change a state it reads alone and check the screen follows"


def lived(report, shapes_file=SHAPES):
    """What no test killed, "File.kt:12  survived: description", by file and line, and how many changes there were.
    Anything but KILLED counts: a change that ran out of memory or broke the run was not caught either, and
    must not vanish from the list while the job says success. A change to what Compose wrote is named by
    its shape, with what test would kill it."""
    mutations = ET.parse(report).getroot()
    known = shapes(shapes_file)
    left = [m for m in mutations if m.get("status") != "KILLED"]
    left.sort(key=lambda m: (m.findtext("sourceFile"), int(m.findtext("lineNumber"))))

    def key(m):
        return (m.findtext("mutatedClass"), m.findtext("mutatedMethod"), m.findtext("methodDescription"), m.findtext("mutator"), m.findtext("indexes/index"))

    def site(m):
        return (*key(m)[:3], m.findtext("lineNumber"))

    # The restart sites a test reached, killed or not: their check of the scope endRestartGroup gives ran.
    composed = {site(m) for m in mutations if m.get("status") != "NO_COVERAGE" and known.get(key(m), ("",))[0] == "RESTART"}

    def compose(m):
        found = known.get(key(m))
        return f" (Compose {label(*found, m.get('status'), site(m) in composed)})" if found else ""

    rows = [
        f"{m.findtext('sourceFile')}:{m.findtext('lineNumber')}  {m.get('status').lower().replace('_', ' ')}: {m.findtext('description')}{compose(m)} [class={m.findtext('mutatedClass')} method={m.findtext('mutatedMethod')}{m.findtext('methodDescription')} mutator={m.findtext('mutator')} index={','.join(e.text for e in m.findall('indexes/index'))} block={','.join(e.text for e in m.findall('blocks/block'))}]"
        for m in left
    ]
    return rows, len(mutations)


def failing(file=FAILING):
    """The tests PIT left out as they failed before any change. The plugin writes the file each run, empty when none
    failed: with no file, a test left out would go unsaid, so the run is broken."""
    if not file.exists():
        raise SystemExit(f"PIT wrote no {file.name}: the FailingTests plugin in tools/pitest-changed-lines didn't run.")
    return [line for line in file.read_text(encoding="utf-8").splitlines() if line]


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("k", type=int, help="which part, 0-based")
    parser.add_argument("n", type=int, help="how many parts")
    parser.add_argument("--gradle", default="./gradlew", help="how to run Gradle")
    parser.add_argument("--lived", type=Path, help="where to write what lived")
    parser.add_argument("--failing", type=Path, help="where to write the tests that failed before any change")
    args = parser.parse_args(argv)

    lines = part(all_lines(SOURCES), args.k, args.n)
    print(f"Part {args.k} of {args.n}: {len(lines)} lines, {lines[0]} to {lines[-1]}." if lines else f"Part {args.k} of {args.n} is empty.")
    rows, total, left_out = [], 0, []
    if lines:
        LINES.parent.mkdir(parents=True, exist_ok=True)
        LINES.write_text("\n".join(lines) + "\n")
        for file in (REPORT, SHAPES, FAILING):
            file.unlink(missing_ok=True)
        # Verbose, as scripts/mutants.py runs it: only then does PIT say why a test failed before any change.
        subprocess.run([*shlex.split(args.gradle), ":app:pitestDebug", f"-PmutateLines={LINES}", "-PmutateVerbose=true", "-PmutateSkipFailing=true"], cwd=ROOT, check=True)
        rows, total = lived(REPORT)
        left_out = failing(FAILING)
    for row in rows:
        print(row)
    print(f"{total - len(rows)} of {total} changes caught by a test.")
    for test in left_out:
        print(f"Left out, as it failed before any change: {test}")
    if args.lived:
        args.lived.write_text("".join(f"{row}\n" for row in rows))
    if args.failing:
        args.failing.write_text("".join(f"{test}\n" for test in left_out))
    return 0


if __name__ == "__main__":
    sys.exit(main())
