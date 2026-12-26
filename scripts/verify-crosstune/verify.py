"""Exercise the Android player or the Chromium lyrics panel with the checkout's fixtures."""
import argparse
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

CASES = (
    "com.astrovm.crosstune.PlaybackTest.aPauseDuringTheQueueWindowDoesNotMoveAfterItStopped",
    "com.astrovm.crosstune.PlaybackTest.skippingAYouTubeMusicAdForgetsItsLengthAndStartsFromTheSongsOwnClock",
    "com.astrovm.crosstune.LyricsSyncTest.aLineTimedWordByWordMovesWithItsWords",
)
STEPS = (
    "OK: words: they come, and follow the music",
    "OK: an ad: it isn't looked up, and the words stay",
)


def android(root: Path, runner: str) -> None:
    filters = [arg for case in CASES for arg in ("--tests", case)]
    start = time.time_ns()
    subprocess.run([runner, ":app:testDebugUnitTest", "--rerun", *filters], cwd=root, check=True)
    end = time.time_ns()
    results = []
    for report in (root / "app/build/test-results/testDebugUnitTest").glob("TEST-*.xml"):
        if start < report.stat().st_mtime_ns <= end:
            results.extend(ET.parse(report).iter("testcase"))
    for name in CASES:
        matches = [case for case in results if (case.get("classname"), case.get("name")) == tuple(name.rsplit(".", 1))]
        # In Gradle's XML, a skipped, failed or errored test has a child element.
        if len(matches) != 1 or len(matches[0]):
            raise SystemExit(f"Expected one fresh pass for {name}")
        print(f"PASS {name}")


def panel(root: Path) -> None:
    def npm(*args: str) -> str:
        try:
            return subprocess.run(["npm", *args], cwd=root / "extension", check=True, stdout=subprocess.PIPE, text=True).stdout
        except subprocess.CalledProcessError as error:
            print(error.stdout, file=sys.stderr)
            raise

    # First, as the tests run on the core the build compiles.
    npm("run", "build")
    # Node's spec and TAP reporters use different prefixes for the same totals.
    units = npm("test")
    counts = [(key, int(value)) for key, value in re.findall(r"^[ℹ#] (tests|pass|skipped) (\d+)$", units, re.MULTILINE)]
    passed = dict(counts).get("pass")
    if not passed or counts != [("tests", passed), ("pass", passed), ("skipped", 0)]:
        raise SystemExit("Expected a nonempty extension unit run with every test passing")
    steps = [line for line in npm("run", "e2e:panel").splitlines() if line.startswith("OK: ")]
    count = len(steps) - 1
    if not steps or steps[-1] != f"OK: {count} states" or any(steps.count(step) != 1 for step in STEPS):
        raise SystemExit("Missing or inconsistent panel steps")
    print(f"PASS {passed} unit tests, {count} panel states")


def main(root: Path, args: list[str]) -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=["android", "box", "panel"])
    target = parser.parse_args(args).target
    if target == "panel":
        panel(root)
    else:
        android(root, "./gradlew" if target == "android" else "scripts/gradle-box/gradle-box.sh")


if __name__ == "__main__":
    main(Path(__file__).resolve().parents[2], sys.argv[1:])
