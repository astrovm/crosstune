"""A green process alone must never credit a missing player or panel check."""
import io
import os
import runpy
import subprocess
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from unittest.mock import call, patch

import verify

PAUSE = "com.astrovm.crosstune.PlaybackTest.aPauseDuringTheQueueWindowDoesNotMoveAfterItStopped"
AD = "com.astrovm.crosstune.PlaybackTest.skippingAYouTubeMusicAdForgetsItsLengthAndStartsFromTheSongsOwnClock"
LYRIC = "com.astrovm.crosstune.LyricsSyncTest.aLineTimedWordByWordMovesWithItsWords"
UNITS = "ℹ tests 2\nℹ suites 0\nℹ pass 2\nℹ fail 0\nℹ cancelled 0\nℹ skipped 0\nℹ todo 0\n"
WORDS = "OK: words: they come, and follow the music"
AD_STEP = "OK: an ad: it isn't looked up, and the words stay"
PANEL = f"{WORDS}\n{AD_STEP}\nOK: 2 states\n"


class Verify(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.run = self.enterContext(patch("subprocess.run"))
        self.output = self.enterContext(redirect_stdout(io.StringIO()))

    def android(self, cases, mode="android", stamp=150):
        def run(*args, **kwargs):
            self.assertTrue(kwargs["check"])
            reports = self.root / "app/build/test-results/testDebugUnitTest"
            reports.mkdir(parents=True, exist_ok=True)
            for suite in ["PlaybackTest", "LyricsSyncTest", "other"]:
                report = reports / ("other.xml" if suite == "other" else f"TEST-{suite}.xml")
                report.write_text("<testsuite>" + "".join(
                    f'<testcase classname="{name.rsplit(".", 1)[0]}" name="{name.rsplit(".", 1)[1]}">{result}</testcase>'
                    for name, result in cases if suite == "other" or f".{suite}." in name
                ) + "</testsuite>")
                os.utime(report, ns=(stamp, stamp))

        self.run.side_effect = run
        with patch("time.time_ns", side_effect=[100, 200]):
            verify.main(self.root, [mode])

    def test_replays_the_named_cases(self):
        for mode, runner in [("android", "./gradlew"), ("box", "scripts/gradle-box/gradle-box.sh")]:
            self.android([(PAUSE, ""), (AD, ""), (LYRIC, "")], mode)
            self.run.assert_called_with([runner, ":app:testDebugUnitTest", "--rerun",
                                         "--tests", PAUSE, "--tests", AD, "--tests", LYRIC], cwd=self.root, check=True)
            for name in [PAUSE, AD, LYRIC]:
                self.assertIn(f"PASS {name}\n", self.output.getvalue())

    def test_only_cases_count(self):
        def write_suite(*_, **kwargs):
            reports = self.root / "app/build/test-results/testDebugUnitTest"
            reports.mkdir(parents=True)
            report = reports / "TEST-cases.xml"
            report.write_text('<testsuite classname="com.astrovm.crosstune.PlaybackTest" name="aPauseDuringTheQueueWindowDoesNotMoveAfterItStopped"/>')
            os.utime(report, ns=(150, 150))

        self.run.side_effect = write_suite
        with patch("time.time_ns", side_effect=[100, 200]), self.assertRaisesRegex(SystemExit, PAUSE):
            verify.main(self.root, ["box"])

    def test_incomplete_reports(self):
        for result in ["<skipped/>", "<failure/>", "<error/>"]:
            with self.subTest(result=result), self.assertRaisesRegex(SystemExit, LYRIC):
                self.android([(PAUSE, ""), (AD, ""), (LYRIC, result)])
        for other in [[], [(LYRIC, ""), (LYRIC, "")], [("wrong." + LYRIC, "")], [(LYRIC + "Extra", "")]]:
            with self.subTest(other=other), self.assertRaisesRegex(SystemExit, LYRIC):
                self.android([(PAUSE, ""), (AD, ""), *other])

    def test_rejects_stale_or_future_files(self):
        for stamp in [50, 100, 201]:
            with self.subTest(stamp=stamp), self.assertRaisesRegex(SystemExit, PAUSE):
                self.android([(PAUSE, ""), (AD, ""), (LYRIC, "")], stamp=stamp)
        self.android([(PAUSE, ""), (AD, ""), (LYRIC, "")], stamp=200)

    def panel(self, units=UNITS, panel=PANEL):
        self.run.side_effect = [subprocess.CompletedProcess([], 0, stdout=s) for s in ("", units, panel)]
        verify.main(self.root, ["panel"])

    def test_rebuilds_and_reads_the_current_run(self):
        self.panel("note ℹ tests 9\n" + UNITS, "> npm run panel\n  note OK: launch\n" + PANEL)
        self.assertEqual(self.run.call_args_list, [
            call(["npm", *args], cwd=self.root / "extension", check=True, stdout=subprocess.PIPE, text=True)
            for args in [["run", "build"], ["test"], ["run", "e2e:panel"]]
        ])
        self.assertIn("PASS 2 unit tests, 2 panel states", self.output.getvalue())
        self.panel(UNITS.replace("ℹ", "#").replace("2", "656"), "OK: another\n" + PANEL.replace("2 states", "3 states"))
        self.assertIn("PASS 656 unit tests, 3 panel states", self.output.getvalue())

    def test_incomplete_units(self):
        for units in ["", UNITS * 2, UNITS.replace("skipped 0", "skipped 0 incomplete"),
                      UNITS.replace("2", "0"), UNITS.replace("pass 2", "pass 1"),
                      UNITS.replace("tests 2", "tests 20"), UNITS.replace("skipped 0", "skipped 1"),
                      UNITS.replace("tests", "pass"), UNITS.replace("pass", "tests"), UNITS.replace("skipped", "pass")]:
            with self.subTest(units=units), self.assertRaisesRegex(SystemExit, "^Expected a nonempty extension unit run with every test passing$"):
                self.panel(units=units)

    def test_incomplete_panel(self):
        for panel in ["", PANEL.replace(WORDS, AD_STEP), PANEL.replace(AD_STEP, WORDS), PANEL.replace("2 states", "3 states"),
                      PANEL.replace("2 states", "1 states"), WORDS + "\n" + PANEL.replace("2 states", "3 states"),
                      PANEL.replace("OK: 2 states", ""), PANEL.replace(WORDS, WORDS + " more")]:
            with self.subTest(panel=panel), self.assertRaisesRegex(SystemExit, "^Missing or inconsistent panel steps$"):
                self.panel(panel=panel)

    def test_no_unrecognized_task_falls_through_to_gradle(self):
        with self.assertRaises(SystemExit) as status:
            verify.main(self.root, ["--help"])
        self.assertEqual(status.exception.code, 0)
        self.assertIn("Exercise the Android player", self.output.getvalue())
        with redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as status:
            verify.main(self.root, ["typo"])
        self.assertEqual(status.exception.code, 2)
        self.run.assert_not_called()

    def test_failed_units_stop_before_the_panel_and_report_why(self):
        self.run.side_effect = [
            subprocess.CompletedProcess([], 0, stdout=""),
            subprocess.CalledProcessError(1, ["npm"], output="missing files"),
        ]
        with redirect_stderr(io.StringIO()) as errors, self.assertRaises(subprocess.CalledProcessError):
            verify.main(self.root, ["panel"])
        self.assertEqual(errors.getvalue(), "missing files\n")
        self.assertEqual(self.run.call_count, 2)

    def test_command_line(self):
        self.run.side_effect = subprocess.CalledProcessError(1, ["npm"], output="failed build")
        errors = self.enterContext(redirect_stderr(io.StringIO()))
        with patch.object(sys, "argv", ["verify.py", "panel"]), self.assertRaises(subprocess.CalledProcessError):
            runpy.run_path(verify.__file__, run_name="__main__")
        self.assertEqual(errors.getvalue(), "failed build\n")
        self.assertEqual(self.run.call_args.kwargs["cwd"], Path(verify.__file__).resolve().parents[2] / "extension")
        self.assertEqual(self.run.call_args.args[0], ["npm", "run", "build"])
