#!/usr/bin/env python3
"""Says which lines of the iOS app no test ran, and fails when there's one.

  xcrun xccov view --archive --json tests.xcresult > lines.json
  python3 scripts/ios/coverage.py lines.json [another.json ...]

A line that ran in any of the files given counts. ONLY_IOS names the files that only call iOS for what no test can do or
see: the microphone, the Music app, other apps, the clipboard and an iOS older than the simulators'. NO_LINES names those with nothing to run, as types alone.
Any other file of the app has to be in the reports.
"""

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2] / "apps/ios"
APP = "/apps/ios/"
OURS = ("App/", "Share/", "Shared/")
# What stands in for iOS in tests.
NOT_THE_APP = "App/Pretend/"
ONLY_IOS = {
    "App/Device/DeviceMicrophone.swift", "App/Device/SystemHands.swift", "App/Device/SystemMusicPlayer.swift", "App/Device/ToolsStay.swift",
    "Share/SystemHandover.swift",
}
NO_LINES: set[str] = set()
# What a view starts with. The compiler counts it in a function of its own that nothing calls, so it's always 0.
FIRST_VALUE = re.compile(r"\s*@(State|ScaledMetric)\b[^=]* = [\w.]+(\(\))?\s*")


def first_values(path: str) -> set[int]:
    """The lines of a file that only give a view's property its first value."""
    try:
        source = Path(path).read_text()
    except OSError:
        return set()
    return {number for number, line in enumerate(source.splitlines(), 1) if FIRST_VALUE.fullmatch(line)}


def is_ours(name: str) -> bool:
    return name.startswith(OURS) and not name.startswith(NOT_THE_APP)


def of_the_app() -> set[str]:
    """Every Swift file of the app, reported or not."""
    return {name for name in (str(path.relative_to(ROOT)) for path in ROOT.rglob("*.swift")) if is_ours(name)}


def ran(reports: list[dict]) -> dict[str, dict[int, bool]]:
    """Whether each line of the app that can run did in one of the reports, by its file and number."""
    found = {}
    for report in reports:
        for path, lines in report.items():
            name = path.rpartition(APP)[2]
            if APP not in path or not is_ours(name):
                continue
            file = found.setdefault(name, {})
            uncounted = first_values(path)
            for line in lines:
                if line["isExecutable"] and line["line"] not in uncounted:
                    file[line["line"]] = file.get(line["line"], False) or line["executionCount"] > 0
    return found


def in_all(files: list[dict[int, bool]]) -> str:
    return f"{sum(sum(lines.values()) for lines in files)} of {sum(map(len, files))} lines"


def main(paths: list[str]) -> int:
    found = ran([json.loads(Path(path).read_text()) for path in paths])
    missed = 0
    for name, lines in sorted(found.items()):
        only_compiled = name in ONLY_IOS
        print(f"{name}: {sum(lines.values())} of {len(lines)} lines" + (", only compiled" if only_compiled else ""))
        for number in sorted(number for number, did in lines.items() if not did and not only_compiled):
            missed += 1
            print(f"::error file=apps/ios/{name},line={number}::No test runs line {number} of {name}")
    tested = [lines for name, lines in found.items() if name not in ONLY_IOS]
    compiled = [lines for name, lines in found.items() if name in ONLY_IOS]
    print(f"In all: {in_all(tested)}, and {in_all(compiled)} of the files only compiled")
    app = of_the_app()
    has_lines = {name for name, lines in found.items() if lines}
    wrong = [f"{name} isn't in the app, so it can leave ONLY_IOS or NO_LINES" for name in sorted((ONLY_IOS | NO_LINES) - app)]
    wrong += [f"{name} has no line in the reports: test it, or name it in NO_LINES" for name in sorted(app - has_lines - NO_LINES)]
    wrong += [f"{name} has lines that run, so it can leave NO_LINES" for name in sorted(NO_LINES & has_lines)]
    for what in wrong:
        print(f"::error::{what}")
    return 1 if missed or wrong else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
