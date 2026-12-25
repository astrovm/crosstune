#!/usr/bin/env python3
"""Runs the Python tests of every folder under scripts/, as CI's site job does.

  python3 scripts/unittests.py                          # every folder with a test_*.py in it
  python3 scripts/unittests.py scripts/perf scripts/lib # only these
  python3 scripts/unittests.py matchcheck               # a folder under scripts/, by its name

Each folder runs in a process of its own, as `python3 -m unittest discover -s FOLDER -p "test_*.py"` from the
checkout, so its tests import the folder's own modules, and two folders' modules of the same name never meet. A few
run at once: a line says when each starts, so one that hangs is known, and what it prints comes whole once it's done.
Every folder runs, and then it names the ones that failed.
"""
import os
import subprocess
import sys
import time
import unittest
from collections.abc import Iterator
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
# As many as the CPUs of CI's runners. More on a bigger machine would leave less for what else runs there.
AT_ONCE = min(4, os.cpu_count() or 1)
# A folder whose tests take longer than the rest of the folders together runs in this many processes, each with its share
# of the tests. gradle-box's wait on made-up builds for most of their 100 seconds.
PARTS = {ROOT / "scripts" / "gradle-box": 4}


def folders() -> list[Path]:
    """Each folder under scripts/ with a test_*.py in it, from the checkout's root."""
    return sorted({test.parent.relative_to(ROOT) for test in (ROOT / "scripts").rglob("test_*.py")})


def named_folder(name: str) -> Path:
    """The folder [name] says: a path, or else a folder under scripts/ by its name, as "matchcheck"."""
    path = Path(name).resolve()
    under_scripts = ROOT / "scripts" / name
    return under_scripts if not path.is_dir() and under_scripts.is_dir() else path


def commands(folder: Path) -> list[list[str]]:
    """What runs the tests of [folder]: one command, or one for each of its parts."""
    count = PARTS.get(ROOT / folder, 1)
    if count == 1:
        return [[sys.executable, "-m", "unittest", "discover", "-s", str(folder), "-p", "test_*.py"]]
    return [[sys.executable, __file__, "--part", str(number), str(count), str(folder)] for number in range(count)]


def size(folder: Path) -> int:
    """How big the tests of [folder] are, which says about how long they take."""
    return sum(test.stat().st_size for test in (ROOT / folder).glob("test_*.py"))


def each_test(suite: unittest.TestSuite) -> Iterator[unittest.TestCase]:
    for test in suite:
        if isinstance(test, unittest.TestSuite):
            yield from each_test(test)
        else:
            yield test


def run_part(number: int, count: int, folder: str) -> int:
    """Runs every [count]th test of [folder] from the [number]th, so its parts together run each test once."""
    tests = list(each_test(unittest.defaultTestLoader.discover(folder, "test_*.py")))
    result = unittest.TextTestRunner().run(unittest.TestSuite(tests[number::count]))
    return 0 if result.testsRun and result.wasSuccessful() else 1


def say(text: str) -> None:
    """Prints [text] in one write, so lines of folders that run at once never mix."""
    print(f"{text}\n", end="", flush=True)


def run(folder: Path, command: list[str]) -> tuple[int, str, float]:
    """The exit code of [command], one that runs tests of [folder], all it printed and its seconds."""
    say(f"-- {folder} starts")
    start = time.monotonic()
    done = subprocess.run(command, cwd=ROOT, check=False, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
    return done.returncode, done.stdout, time.monotonic() - start


def main(named: list[str]) -> int:
    if named[:1] == ["--part"]:
        number, count, folder = named[1:]
        return run_part(int(number), int(count), folder)
    failed = set()
    # The biggest first, so a long one isn't left to run alone at the end.
    chosen = sorted([named_folder(name) for name in named] or folders(), key=size, reverse=True)
    with ThreadPoolExecutor(AT_ONCE) as pool:
        running = {pool.submit(run, folder, command): folder for folder in chosen for command in commands(folder)}
        for done in as_completed(running):
            code, output, seconds = done.result()
            say(f"== {running[done]}, {seconds:.0f} s\n{output}")
            if code:
                failed.add(str(running[done]))
    if failed:
        print("Failed: " + ", ".join(sorted(failed)), file=sys.stderr)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
