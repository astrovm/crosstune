#!/usr/bin/env python3
"""One of the weekly mutation checks on all the app's Kotlin and Java code.
PIT changes the part's lines a little, one change at a time,
through the same plugin scripts/mutants.py uses on a branch's diff.

  python3 scripts/mutants-part/mutants_part.py 3 64
  python3 scripts/mutants-part/mutants_part.py 3 64 --gradle "sh run.sh" --lived lived.txt

Lists the changes that lived, by file and line, and writes them to --lived. A test that fails before
any change is left out rather than stopping the part, and named in --failing: what only it catches then
reads as lived. PIT runs verbose, so the log says why it failed. Exits 0 when the run got to its tally,
whatever lived; only a broken run fails.

With --stop-after, PIT is stopped after that many minutes, before the job's own limit cancels it and
loses everything. What lived is then read from what PIT said as it went, a change it never finished is
listed with no result, and --unfinished says the part stopped. A part that ends in time leaves it empty.
"""
import argparse
import contextlib
import os
import re
import shlex
import signal
import subprocess
import sys
import threading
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
    # Keep the same quarter each week. Nearby lines often go through the same slow tests, so
    # deal them to the week's jobs in turn. Three adjacent parts in Settings used all 270 minutes.
    per_week = n // 4 if n % 4 == 0 else 1
    week, slot = divmod(k, per_week)
    start = len(lines) * week * per_week // n
    end = len(lines) * (week + 1) * per_week // n
    return lines[start + slot : end : per_week]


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


# What PIT, run verbose, says of each change as it goes: the change and where it is, then what came of it, as the
# minion tells it and as PIT's own process notes it.
CHANGE = (r"MutationIdentifier \[location=Location \[clazz=(?P<clazz>[^,\]]+), method=(?P<method>[^,\]]+), "
          r"methodDesc=(?P<desc>[^\]]*)\], indexes=\[(?P<indexes>[^\]]*)\], mutator=(?P<mutator>[^\]]+)\]")
RUNNING = re.compile(r"Running mutation MutationDetails \[id=(?P<id>" + CHANGE + r"), filename=(?P<file>[^,]+), "
                     r"block=\[[^\]]*\], lineNumber=(?P<line>\d+), description=(?P<description>.*?), testsInOrder=")
DETECTED = re.compile(r"(?P<id>" + CHANGE + r") (?:detected = )?(?P<status>[A-Z_]+)\b")
# How long a stopped run's processes get to end before they're killed.
GRACE_SECONDS = 30


class Progress:
    """What PIT has said of each change so far. A change it started and said nothing more of timed out, ran out of
    memory, or was still running when the part stopped: no test was seen to catch it either."""

    def __init__(self):
        self.started = {}
        self.ended = {}

    def read(self, line):
        running = RUNNING.search(line)
        if running:
            self.started[running["id"]] = running
        detected = DETECTED.search(line)
        if detected:
            self.ended[detected["id"]] = detected["status"]

    def lived(self):
        """What no test was seen to kill, as lived() lists it, and how many changes PIT started."""
        left = [(m, self.ended.get(key, "NO_RESULT")) for key, m in self.started.items() if self.ended.get(key) != "KILLED"]
        left.sort(key=lambda found: (found[0]["file"], int(found[0]["line"])))
        rows = [
            f"{m['file']}:{m['line']}  {status.lower().replace('_', ' ')}: {m['description']} [class={m['clazz']} "
            f"method={m['method']}{m['desc']} mutator={m['mutator']} index={m['indexes']}]"
            for m, status in left
        ]
        return rows, len(self.started)


def run_for(command, seconds):
    """Runs [command], printing what it prints, and stops it after [seconds]: what PIT said of each change if it
    was stopped, or None if it ended first. A broken run that ends first fails as subprocess.run's check does."""
    progress = Progress()
    stopped = threading.Event()
    with subprocess.Popen(command, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                          errors="replace", start_new_session=True) as process:

        def signal_all(sent):
            with contextlib.suppress(ProcessLookupError):
                os.killpg(process.pid, sent)

        kill = threading.Timer(GRACE_SECONDS, signal_all, (signal.SIGKILL,))
        kill.daemon = True

        def stop():
            if process.poll() is not None:
                return
            stopped.set()
            print(f"Stopping PIT at the part's time limit, {seconds / 60:g} minutes.", flush=True)
            signal_all(signal.SIGTERM)
            kill.start()

        timer = threading.Timer(seconds, stop)
        timer.daemon = True
        timer.start()
        for line in process.stdout:
            sys.stdout.write(line)
            progress.read(line)
        code = process.wait()
        timer.cancel()
        kill.cancel()
    sys.stdout.flush()
    if stopped.is_set():
        return progress
    if code != 0:
        raise subprocess.CalledProcessError(code, command)
    return None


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
    parser.add_argument("--stop-after", type=float, metavar="MINUTES", help="stop PIT after this long and list what it got to")
    parser.add_argument("--unfinished", type=Path, help="where to say the part stopped at its time limit; empty when it ended")
    args = parser.parse_args(argv)

    lines = part(all_lines(SOURCES), args.k, args.n)
    print(f"Part {args.k} of {args.n}: {len(lines)} lines, first {lines[0]}, last {lines[-1]}." if lines else f"Part {args.k} of {args.n} is empty.")
    rows, total, left_out, unfinished = [], 0, [], ""
    if lines:
        LINES.parent.mkdir(parents=True, exist_ok=True)
        LINES.write_text("\n".join(lines) + "\n")
        for file in (REPORT, SHAPES, FAILING):
            file.unlink(missing_ok=True)
        # Verbose, as scripts/mutants.py runs it: only then does PIT say why a test failed before any change, and what
        # came of each change as it goes.
        command = [*shlex.split(args.gradle), ":app:pitestDebug", f"-PmutateLines={LINES}", "-PmutateVerbose=true", "-PmutateSkipFailing=true"]
        if args.stop_after is None:
            subprocess.run(command, cwd=ROOT, check=True)
            stopped = None
        else:
            stopped = run_for(command, args.stop_after * 60)
        if stopped is None:
            rows, total = lived(REPORT)
            left_out = failing(FAILING)
        else:
            rows, total = stopped.lived()
            # Stopped while it still gathered coverage, PIT hasn't yet said which tests failed before any change.
            left_out = failing(FAILING) if FAILING.exists() else []
            unfinished = (f"Part {args.k} of {args.n} stopped at its time limit of {args.stop_after:g} minutes, after PIT started "
                          f"{total} of its changes: the rest have no result, so what lived there is not listed.")
    for row in rows:
        print(row)
    print(f"{total - len(rows)} of {total} changes caught by a test.")
    if unfinished:
        print(unfinished)
    for test in left_out:
        print(f"Left out, as it failed before any change: {test}")
    if args.lived:
        args.lived.write_text("".join(f"{row}\n" for row in rows))
    if args.failing:
        args.failing.write_text("".join(f"{test}\n" for test in left_out))
    if args.unfinished:
        args.unfinished.write_text(f"{unfinished}\n" if unfinished else "")
    return 0


if __name__ == "__main__":
    sys.exit(main())
