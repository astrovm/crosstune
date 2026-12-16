import contextlib
import io
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import mutants

GATHERING = "8:45:58 AM PIT >> INFO : MINION : 8:45:58 AM PIT >> FINE : Gathering coverage for test Description [testClass={}, name=fits[de](x)]"


class ChangedLines(unittest.TestCase):
    def test_play_and_main_sources_keep_the_package_path(self):
        diff = '''+++ b/app/src/main/java/com/example/Main.kt
@@ -1 +2,2 @@
+++ b/app/src/play/java/com/example/Cast.kt
@@ -0,0 +1 @@
'''
        with mock.patch.object(mutants.subprocess, 'run', side_effect=[
            subprocess.CompletedProcess([], 0, stdout='abc\n'),
            subprocess.CompletedProcess([], 0, stdout=diff),
        ]) as run:
            self.assertEqual(mutants.changed_lines('origin/main'), [
                'com/example/Main.kt:2', 'com/example/Main.kt:3', 'com/example/Cast.kt:1',
            ])
        self.assertIn('app/src/play/java/', run.call_args.args[0])


class Parameterized(unittest.TestCase):
    def test_each_class_run_once_for_each_case_is_named_with_its_package(self):
        with tempfile.TemporaryDirectory() as root:
            tests = Path(root)
            (tests / "com/astrovm/crosstune").mkdir(parents=True)
            (tests / "com/astrovm/crosstune/FitTest.kt").write_text(
                "package com.astrovm.crosstune\n\n"
                "@RunWith(ParameterizedRobolectricTestRunner::class)\n"
                "@GraphicsMode(GraphicsMode.Mode.NATIVE)\n"
                '@Config(qualifiers = "w411dp")\n'
                "internal class FitTest(private val language: String) {\n"
                "    private inner class Helper\n"
                "}\n"
            )
            (tests / "com/astrovm/crosstune/PlainTest.kt").write_text(
                "package com.astrovm.crosstune\n\n@RunWith(RobolectricTestRunner::class)\nclass PlainTest {\n}\n"
            )
            (tests / "Loose.kt").write_text("@RunWith(Parameterized::class)\nclass LooseTest(val n: Int)\n")
            self.assertEqual(mutants.parameterized(tests), ["LooseTest", "com.astrovm.crosstune.FitTest"])

    def test_the_apps_own_are_found(self):
        self.assertIn("com.astrovm.crosstune.LyricsNarrowWindowTest", mutants.parameterized())


class Gradle(unittest.TestCase):
    def test_it_passes_the_output_on_and_names_the_classes_pit_ran(self):
        lines = ["> Task :app:pitestPlayDebug", GATHERING.format("com.astrovm.crosstune.FitTest"), GATHERING.format("com.astrovm.crosstune.Fit$Inner")]
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            ran = mutants.gradle([sys.executable, "-c", f"print({chr(10).join(lines)!r})"])
        self.assertEqual(ran, {"com.astrovm.crosstune.FitTest", "com.astrovm.crosstune.Fit$Inner"})
        self.assertEqual(out.getvalue().splitlines(), lines)

    def test_a_byte_that_isnt_utf8_neither_ends_the_run_nor_hides_the_classes_on_its_line(self):
        line = GATHERING.format("com.astrovm.crosstune.FitTest")
        script = f"import sys; sys.stdout.buffer.write(b'9:42:32\\xa0AM ' + {line.encode()!r} + b'\\n')"
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            ran = mutants.gradle([sys.executable, "-c", script])
        self.assertEqual(ran, {"com.astrovm.crosstune.FitTest"})
        self.assertTrue(out.getvalue().startswith("9:42:32\ufffdAM "))

    def test_a_failed_run_fails(self):
        with contextlib.redirect_stdout(io.StringIO()), self.assertRaises(subprocess.CalledProcessError):
            mutants.gradle([sys.executable, "-c", "import sys; print('BUILD FAILED'); sys.exit(3)"])

    def test_a_cached_or_up_to_date_pit_task_is_reported_as_cached(self):
        for outcome in ("FROM-CACHE", "UP-TO-DATE"):
            lines = [f"> Task :app:pitestPlayDebug {outcome}"]
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                ran = mutants.gradle([sys.executable, "-c", f"print({lines[0]!r})"])
            self.assertIsNone(ran, outcome)


class Main(unittest.TestCase):
    def run_main(self, ran, gradle_arg="./gradlew"):
        with tempfile.TemporaryDirectory() as root:
            report = Path(root) / "mutations.xml"

            def pit(command):
                """PIT, as far as main reads it: the report it writes and the classes it ran."""
                self.assertIn(f"-PmutateLines={Path(root) / 'changed-lines.txt'}", command)
                report.write_text(
                    "<mutations><mutation status='KILLED'><sourceFile>Fit.kt</sourceFile><lineNumber>3</lineNumber></mutation></mutations>"
                )
                return ran

            out, err = io.StringIO(), io.StringIO()
            with (
                mock.patch.object(mutants, "changed_lines", return_value=["com/astrovm/crosstune/Fit.kt:3"]),
                mock.patch.object(mutants, "parameterized", return_value=["com.astrovm.crosstune.FitTest", "com.astrovm.crosstune.SyncTest"]),
                mock.patch.object(mutants, "gradle", side_effect=pit),
                mock.patch.object(mutants, "LINES", Path(root) / "changed-lines.txt"),
                mock.patch.object(mutants, "REPORT", report),
                mock.patch.object(sys, "argv", ["mutants.py", "--gradle", gradle_arg]),
                contextlib.redirect_stdout(out),
                contextlib.redirect_stderr(err),
            ):
                status = mutants.main()
        return status, out.getvalue(), err.getvalue()

    def test_when_pit_ran_every_parameterized_class_the_tally_counts(self):
        status, out, err = self.run_main({"com.astrovm.crosstune.FitTest", "com.astrovm.crosstune.SyncTest", "com.astrovm.crosstune.PlainTest"})
        self.assertEqual(status, 0)
        self.assertIn("1 of 1 changes caught by a test.", out)
        self.assertEqual(err, "")

    def test_when_pit_ran_none_of_one_there_is_no_tally(self):
        status, out, err = self.run_main({"com.astrovm.crosstune.FitTest", "com.astrovm.crosstune.PlainTest"})
        self.assertEqual(status, 2)
        self.assertNotIn("caught by a test", out)
        self.assertIn("PIT ran none of the tests of com.astrovm.crosstune.SyncTest:", err)

    def test_when_mutate_tests_filters_the_run_only_matching_parameterized_classes_are_required(self):
        status, out, err = self.run_main({"com.astrovm.crosstune.FitTest"}, gradle_arg="./gradlew -PmutateTests=*FitTest*")
        self.assertEqual(status, 0)
        self.assertIn("1 of 1 changes caught by a test.", out)
        self.assertEqual(err, "")

        status, out, err = self.run_main(set(), gradle_arg="./gradlew -P mutateTests=*FitTest*,com.astrovm.crosstune.Other*")
        self.assertEqual(status, 2)
        self.assertNotIn("caught by a test", out)
        self.assertIn("PIT ran none of the tests of com.astrovm.crosstune.FitTest:", err)
        self.assertNotIn("SyncTest", err)

        status, out, err = self.run_main(set(), gradle_arg="./gradlew -PmutateTests=*PlainTest*")
        self.assertEqual(status, 0)
        self.assertIn("1 of 1 changes caught by a test.", out)

    def test_when_gradle_reuses_a_cached_pit_task_the_tally_still_counts(self):
        status, out, err = self.run_main(None)
        self.assertEqual(status, 0)
        self.assertIn("1 of 1 changes caught by a test.", out)
        self.assertEqual(err, "")


if __name__ == "__main__":
    unittest.main()
