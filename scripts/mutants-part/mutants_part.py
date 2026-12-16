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
loses everything. The weekly plugin names the changes no test reached as soon as PIT assigns tests.
Read these and changes that started from the log, and take final answers from the report where it got
that far. List unfinished changes with no result. --unfinished says if the part stopped or failed.
A broken run still fails after writing any results it could recover.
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


# A Compose function checks its inputs on the line where its body starts. A few such lines
# can dominate a run. On 29ba629ad, nine held 148 of the 216 changes left in part 0.
# This is a cost estimate in ordinary lines. A missed header only changes which job runs it.
HEADER = re.compile(
    r"(?m)^[ \t]*(?:@NonRestartableComposable\s+)?@Composable\s+"
    r"(?:(?:private|internal)\s+)?fun (?:<[^>]+>\s+)?[\w.]+\("
)
KEYS = re.compile(r"\b(?:remember|LaunchedEffect|rememberSaveable)\(([^()]*)\)")


def _header_end(source, start):
    """Index of the `{` or `=` expression starting a composable body after its `(`, or None."""
    depth, index, length = 1, start, len(source)
    while index < length and depth > 0:
        char = source[index]
        if char == "(":
            depth += 1
        elif char == ")":
            depth -= 1
        index += 1
    if depth != 0:
        return None
    close = index - 1
    while index < length and source[index] not in "{=};":
        index += 1
    if index >= length or source[index] in "};":
        return None
    if source[index] == "=":
        index += 1
        while index < length and source[index].isspace():
            index += 1
        if index >= length:
            return None
    return close, index


def weights(sources):
    """Give extra weight to Compose input checks and to keys checked during recomposition."""
    found = {}
    for file in sources.rglob("*.kt"):
        name = file.relative_to(sources).as_posix()
        source = file.read_bytes().decode()
        last, number = 0, 1
        for match in HEADER.finditer(source):
            bounds = _header_end(source, match.end())
            if bounds is None:
                continue
            close, body = bounds
            number += source.count("\n", last, body + 1)
            last = body + 1
            if "NonRestartableComposable" in match[0]:
                continue
            arguments = source[match.end():close]
            found[f"{name}:{number}"] = 62 + 50 * arguments.count(":") + 20 * arguments.count("=")
        for number, line in enumerate(source.splitlines(), 1):
            for keys in KEYS.findall(line):
                key = f"{name}:{number}"
                found[key] = found.get(key, 0) + 25 * (1 + keys.count(","))
    return found


# A line of a file with Compose code costs this much more than an ordinary line: its changes run
# the Robolectric screen tests, often 100 to 300 of them for one that lives. On 0e71153f8, part 0 had
# 185 lines of CrosstuneScreen.kt and stopped at its time limit after 276 changes. Each part still
# gets its share of these lines in turn. The estimate decides only which parts take one line more.
UI_LINE = 3


def ui_files(sources):
    """The files with Compose code, whose lines the slow Robolectric screen tests run."""
    return {
        file.relative_to(sources).as_posix()
        for file in sources.rglob("*.kt")
        if "@Composable" in file.read_bytes().decode()
    }


def parts(lines, n, extra=None, ui=frozenset()):
    """All n parts. Every part takes lines from every file, so all 64 jobs share each slow screen.

    First the costly lines, heaviest first, each to the job with the lowest cost so far. Then the other
    lines of [ui] files, then all the rest, each in order: one line to each job in turn, so neighbouring
    lines go to different jobs. Each turn starts with the job with the lowest cost, then fewer lines,
    then the lower number. Each runner makes the same assignment.
    """
    costs = extra or {}

    def cost(line):
        return 1 + costs.get(line, 0) + (UI_LINE if str(line).rpartition(":")[0] in ui else 0)

    jobs = [[0, 0, number] for number in range(n)]
    chosen = [[] for _ in range(n)]

    def give(job, index):
        job[0] += cost(lines[index])
        job[1] += 1
        chosen[job[2]].append(index)

    heavy = sorted((index for index, line in enumerate(lines) if costs.get(line)), key=lambda index: -cost(lines[index]))
    for index in heavy:
        give(min(jobs), index)
    rest = [index for index, line in enumerate(lines) if not costs.get(line)]
    for group in ([i for i in rest if cost(lines[i]) > 1], [i for i in rest if cost(lines[i]) == 1]):
        order = sorted(jobs)
        for turn, index in enumerate(group):
            give(order[turn % n], index)
    return [[lines[index] for index in sorted(job)] for job in chosen]


def part(lines, k, n, extra=None, ui=frozenset()):
    """The kth of n parts, in the order of [lines]."""
    if not 0 <= k < n:
        raise ValueError(f"part {k} isn't one of 0 to {n - 1}")
    return parts(lines, n, extra, ui)[k]


def plugin_lines(file, stopped):
    # Both plugin files end each record with a newline. A stop can split the last record even within a character.
    data = file.read_bytes()
    if stopped:
        data = data.rpartition(b"\n")[0]
    return data.decode("utf-8").splitlines()


def shapes(file=SHAPES, *, stopped=False):
    """Each mutant's Compose shape, by class, method, descriptor, mutator and instruction: (shape, names)."""
    if not file.exists():
        return {}
    found = {}
    for line in plugin_lines(file, stopped):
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


def key(m):
    """A PIT mutation identifier includes all instruction indexes, even when only the first names its Compose shape."""
    return (m.findtext("mutatedClass"), m.findtext("mutatedMethod"), m.findtext("methodDescription"),
            m.findtext("mutator"), tuple(e.text for e in m.findall("indexes/index")))


def lived(report, shapes_file=SHAPES):
    return tally(ET.parse(report).getroot(), shapes_file)


def tally(mutations, shapes_file, *, stopped=False):
    """What no test killed, "File.kt:12  survived: description", by file and line, and how many changes there were.
    Anything but KILLED counts: a change that ran out of memory or broke the run was not caught either, and
    must not vanish from the list while the job says success. A change to what Compose wrote is named by
    its shape, with what test would kill it."""
    known = shapes(shapes_file, stopped=stopped)
    left = [m for m in mutations if m.get("status") != "KILLED"]
    left.sort(key=lambda m: (m.findtext("sourceFile"), int(m.findtext("lineNumber"))))

    def shape_key(m):
        return (*key(m)[:4], m.findtext("indexes/index"))

    def site(m):
        return (*key(m)[:3], m.findtext("lineNumber"))

    # The restart sites a test reached, killed or not: their check of the scope endRestartGroup gives ran.
    composed = {site(m) for m in mutations if m.get("status") != "NO_COVERAGE" and known.get(shape_key(m), ("",))[0] == "RESTART"}

    def compose(m):
        found = known.get(shape_key(m))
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
DETAILS = re.compile(r"(?P<action>No coverage for|Running) mutation MutationDetails \[id=(?P<id>" + CHANGE + r"), filename=(?P<file>[^,]+), "
                     r"block=\[(?P<blocks>[^\]]*)\], lineNumber=(?P<line>\d+), description=(?P<description>.*?), testsInOrder=")
DETECTED = re.compile(r"(?P<id>" + CHANGE + r") (?:detected = )?(?P<status>[A-Z_]+)\b")
# How long a stopped run's processes get to end before they're killed.
GRACE_SECONDS = 30


def completed(report):
    """A stopped part can end in the middle of a record. Keep every whole mutation before that."""
    if report.exists():
        with report.open("rb") as stream, contextlib.suppress(ET.ParseError):
            for _, node in ET.iterparse(stream):
                if node.tag == "mutation":
                    yield node


def logged(match, status):
    """Read a verbose log entry into the same fields as a mutation in PIT's XML."""
    item = ET.Element("mutation", status=status)
    for tag, field in [("sourceFile", "file"), ("lineNumber", "line"), ("description", "description"),
                       ("mutatedClass", "clazz"), ("mutatedMethod", "method"), ("methodDescription", "desc"), ("mutator", "mutator")]:
        ET.SubElement(item, tag).text = match[field]
    for tag, field in [("block", "blocks"), ("index", "indexes")]:
        group = ET.SubElement(item, field)
        for number in match[field].split(","):
            ET.SubElement(group, tag).text = number.strip()
    return item


class Progress:
    """What PIT has said of each change so far. A change it started and said nothing more of timed out, ran out of
    memory, or was still running when the part stopped: no test was seen to catch it either."""

    def __init__(self):
        self.details = {}
        self.ended = {}

    def read(self, line):
        entry = DETAILS.search(line)
        if entry:
            identifier = entry["id"]
            if identifier in self.details:
                # A retry needs its own result. The final XML, if written, still wins.
                self.ended.pop(identifier, None)
            self.details[identifier] = entry
            if entry["action"] == "No coverage for":
                self.ended[identifier] = "NO_COVERAGE"
        detected = DETECTED.search(line)
        if detected:
            self.ended[detected["id"]] = detected["status"]

    def lived(self):
        """The final report for each change wins over an earlier attempt by a minion."""
        changes = [logged(m, self.ended.get(identifier, "NO_RESULT")) for identifier, m in self.details.items()]
        found = {key(m): m for m in changes}
        found.update((key(m), m) for m in completed(REPORT))
        return tally(list(found.values()), SHAPES, stopped=True)


def run_for(command, seconds, progress=None):
    """Runs [command], printing what it prints, and stops it after [seconds]: what PIT said of each change if it
    was stopped, or None if it ended first. A broken run that ends first fails as subprocess.run's check does."""
    if progress is None:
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


def failing(file=FAILING, *, stopped=False):
    """The tests PIT left out as they failed before any change. The plugin writes the file each run, empty when none
    failed: with no file, a test left out would go unsaid, so the run is broken."""
    if not file.exists():
        # PIT may have stopped before it finished gathering coverage.
        if stopped:
            return []
        raise SystemExit(f"PIT wrote no {file.name}: the FailingTests plugin in tools/pitest-changed-lines didn't run.")
    return [line for line in plugin_lines(file, stopped) if line]


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("k", type=int, help="which part, 0-based")
    parser.add_argument("n", type=int, help="how many parts")
    parser.add_argument("--gradle", default="./gradlew", help="how to run Gradle")
    parser.add_argument("--lived", type=Path, help="where to write what lived")
    parser.add_argument("--failing", type=Path, help="where to write the tests that failed before any change")
    parser.add_argument("--stop-after", type=float, metavar="MINUTES", help="stop PIT after this long and list what it got to")
    parser.add_argument("--unfinished", type=Path, help="where to say if the part timed out or failed (empty when it finished)")
    args = parser.parse_args(argv)

    lines = part(all_lines(SOURCES), args.k, args.n, weights(SOURCES), ui_files(SOURCES))
    print(f"Part {args.k} of {args.n}: {len(lines)} lines, first {lines[0]}, last {lines[-1]}." if lines else f"Part {args.k} of {args.n} is empty.")
    # The workflow uploads results even on failure. Never upload the previous attempt's files.
    for file in (REPORT, SHAPES, FAILING, args.lived, args.failing, args.unfinished):
        if file:
            file.unlink(missing_ok=True)
    rows, total, left_out, unfinished = [], 0, [], ""
    failure = None
    if lines:
        LINES.parent.mkdir(parents=True, exist_ok=True)
        LINES.write_text("\n".join(lines) + "\n")
        # Verbose, as scripts/mutants.py runs it: only then does PIT say why a test failed before any change, and what
        # came of each change as it goes.
        command = [*shlex.split(args.gradle), ":app:pitestDebug", f"-PmutateLines={LINES}", "-PmutateVerbose=true", "-PmutateSkipFailing=true"]
        progress = Progress()
        try:
            if args.stop_after is None:
                subprocess.run(command, cwd=ROOT, check=True)
                stopped = None
            else:
                stopped = run_for(command, args.stop_after * 60, progress)
            if stopped is None:
                rows, total = lived(REPORT)
                left_out = failing(FAILING)
        except (subprocess.CalledProcessError, FileNotFoundError, ET.ParseError, SystemExit) as error:
            # A broken run or a missing plugin report can still leave whole changes in the log or XML.
            failure = error
            stopped = progress
        if stopped is not None:
            rows, total = stopped.lived()
            left_out = failing(FAILING, stopped=True)
            if failure and not total and not left_out:
                raise failure
            reason = "failed" if failure else f"stopped at its time limit of {args.stop_after:g} minutes"
            changes = "change" if total == 1 else "changes"
            unfinished = (f"Part {args.k} of {args.n} {reason}. PIT started or reported {total} {changes}. "
                          "The list may miss other changes, including ones no test reached.")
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
    if failure:
        raise failure
    return 0


if __name__ == "__main__":
    sys.exit(main())
