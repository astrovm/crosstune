import contextlib
import io
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import shards

PACKAGE = "com.astrovm.crosstune"


class Classes(unittest.TestCase):
    def found(self, **files):
        with tempfile.TemporaryDirectory() as root:
            for name, text in files.items():
                (Path(root) / name.replace("_", ".")).write_text(text)
            return shards.test_classes([Path(root)])

    def test_each_class_with_a_test_is_found_by_its_full_name(self):
        kotlin = (
            f"package {PACKAGE}\n\n"
            "@RunWith(RobolectricTestRunner::class)\n@Config(sdk = [36])\ninternal class FitTest(val n: Int) {\n"
            "    private inner class Helper\n    @Test fun fits() = Unit\n}\n\n"
            "@Ignore class SecondTest {\n    @Test(timeout = 5)\n    fun runs() {}\n}\n\n"
            "class Helper {\n    fun help() = Unit\n}\n\nabstract class Base {\n    @Test fun shared() = Unit\n}\n"
        )
        java = f"package {PACKAGE}.ui;\n\npublic final class JavaTest {{\n    @org.junit.Test public void runs() {{}}\n}}\n"
        self.assertEqual(
            self.found(FitTest_kt=kotlin, JavaTest_java=java, Loose_kt="class Loose {\n    @Test fun a() = Unit\n}\n", notes_txt="class No {\n@Test\n}"),
            ["Loose", f"{PACKAGE}.FitTest", f"{PACKAGE}.SecondTest", f"{PACKAGE}.ui.JavaTest"],
        )

    def test_the_classes_other_tasks_run_are_left_out(self):
        text = "package {}\n\nclass {} {{\n    @Test fun a() = Unit\n}}\n"
        self.assertEqual(
            self.found(
                a_kt=text.format(f"{PACKAGE}.shots", "Shots"),
                b_kt=text.format(f"{PACKAGE}.songcheck", "SongCheck"),
                c_kt=text.format(f"{PACKAGE}.notices", "TextsTest"),
                d_kt=text.format(PACKAGE, "GrowthTest"),
                e_kt=text.format(PACKAGE, "GrowthTestsTest"),
            ),
            [f"{PACKAGE}.GrowthTestsTest"],
        )

    def test_the_patterns_here_are_the_ones_the_build_leaves_out(self):
        build = (shards.ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
        left_out = {line.split('"')[3] for line in build.splitlines() if "filter.excludeTestsMatching(" in line and line.count('"') == 4}
        self.assertEqual(left_out, {f"{PACKAGE}.{name}" for name in ("shots.*", "songcheck.*", "notices.*", "GrowthTest")})
        for name in left_out:
            self.assertTrue(shards.OTHER_TASKS.fullmatch(name.replace("*", "Some")), name)

    def test_the_apps_own_are_found(self):
        self.assertIn(f"{PACKAGE}.MatcherCasesTest", shards.test_classes())


class Split(unittest.TestCase):
    def test_every_class_is_in_exactly_one_job(self):
        classes = shards.test_classes()
        for count, forks in ((1, 2), (2, 1), (3, 1), (4, 2)):
            jobs = shards.split(classes, shards.read_seconds(), count, forks)
            self.assertEqual(len(jobs), count)
            self.assertEqual(sorted(name for job in jobs for name in job), classes)

    def test_the_jobs_ci_runs_take_about_as_long_as_each_other(self):
        classes, seconds = shards.test_classes(), shards.read_seconds()
        for count, forks in ((4, 2), (3, 1)):
            jobs = shards.split(classes, seconds, count, forks)
            perfect = sum(seconds.get(name, shards.UNKNOWN) for name in classes) / count / forks
            self.assertLess(max(shards.slowest(job, seconds, forks) for job in jobs), 1.1 * perfect, (count, forks))

    def test_a_jobs_processes_get_its_classes_in_turn(self):
        seconds = {"A": 10, "B": 1, "C": 10, "D": 1}
        self.assertEqual(shards.slowest(["A", "B", "C", "D"], seconds, 2), 20)
        self.assertEqual(shards.slowest(["A", "B", "C", "D"], seconds, 1), 22)
        self.assertEqual(shards.slowest(["New"], seconds, 2), shards.UNKNOWN)
        # Even by what the jobs add up to, and still 20 seconds in one process: a class moves to even it out.
        jobs = shards.split(["A", "B", "C", "D"], seconds, 1, 2)
        self.assertEqual(jobs, [["A", "B", "C", "D"]])
        self.assertEqual(sorted(shards.slowest(job, seconds, 2) for job in shards.split(["A", "B", "C", "D"], seconds, 2, 2)), [10, 10])

    def test_classes_change_places_when_the_longest_first_leaves_a_process_with_too_much(self):
        # Longest first gives one job D, F, G and B, whose first process then takes 17 seconds of the 46 in all four.
        seconds = {"A": 5, "B": 2, "C": 1, "D": 10, "E": 5, "F": 7, "G": 7, "H": 9}
        jobs = shards.split(sorted(seconds), seconds, 2, 2)
        self.assertEqual(sorted(name for job in jobs for name in job), sorted(seconds))
        self.assertEqual(max(shards.slowest(job, seconds, 2) for job in jobs), 12)

    def test_one_class_longer_than_the_rest_leaves_nothing_to_even_out(self):
        self.assertEqual(shards.split(["A", "B"], {"A": 100, "B": 1}, 2, 2), [["A"], ["B"]])


SUITE = '<testsuite name="{}" tests="{}" skipped="{}" time="{}"/>'


class Check(unittest.TestCase):
    def check(self, jobs, count=2, classes=("A", "B"), coverage=1):
        with tempfile.TemporaryDirectory() as root:
            for number, ran in enumerate(jobs, 1):
                job = Path(root) / f"test-reports-{number}"
                (job / "test-results").mkdir(parents=True)
                for report in range(coverage):
                    (job / f"{report}.ic").write_bytes(b"")
                for name in ran:
                    (job / f"test-results/TEST-{name}.xml").write_text(SUITE.format(name, 3, 1, 2.5))
            (Path(root) / "a-file").write_text("")
            return shards.check(Path(root), count, list(classes))

    def test_each_class_in_one_job_is_right(self):
        self.assertEqual(self.check([["A"], ["B"]]), ([], "6 tests in 2 classes ran in 2 jobs, 2 skipped."))

    def test_a_class_no_job_ran_is_named(self):
        self.assertEqual(self.check([["A"], []])[0], ["B ran in no job"])

    def test_a_class_more_jobs_ran_is_named(self):
        self.assertEqual(self.check([["A", "B"], ["B"]])[0], ["B ran in 2 jobs: test-reports-1, test-reports-2"])

    def test_a_class_the_sources_dont_show_is_named(self):
        self.assertEqual(self.check([["A", "C"], ["B"]])[0], ["C isn't one of the classes test_classes() finds in the sources"])

    def test_a_job_whose_results_or_coverage_are_lost_is_named(self):
        self.assertEqual(self.check([["A", "B"]])[0], ["expected the results of 2 jobs, found 1: test-reports-1"])
        for coverage in (0, 2):
            wrong = [f"test-reports-{number} has {coverage} coverage reports, expected 1" for number in (1, 2)]
            self.assertEqual(self.check([["A"], ["B"]], coverage=coverage)[0], wrong)


class Main(unittest.TestCase):
    def run_main(self, *argv):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            status = shards.main(list(argv))
        return status, out.getvalue()

    def test_a_job_runs_what_no_other_is_told_to(self):
        classes = set(shards.test_classes())
        run = [classes - set(self.run_main("others", f"{number}/4")[1].split()) for number in range(1, 5)]
        self.assertEqual(sum(map(len, run)), len(classes))
        self.assertEqual(set.union(*run), classes)
        own = [set(self.run_main("own", f"{number}/3", "--forks", "1")[1].strip().split(",")) for number in range(1, 4)]
        self.assertEqual(sum(map(len, own)), len(classes))
        self.assertEqual(set.union(*own), classes)

    def test_a_job_that_isnt_one_of_them_stops_it(self):
        for job in ("0/4", "5/4", "4", "a/b"):
            with self.assertRaises(SystemExit), contextlib.redirect_stderr(io.StringIO()) as err:
                shards.main(["others", job])
            self.assertIn(f"{job} isn't a job of some, such as 2/4", err.getvalue())

    def test_the_check_fails_on_a_problem_and_says_it(self):
        for problems, status in (([], 0), (["B ran in no job"], 1)):
            with mock.patch.object(shards, "check", return_value=(problems, "3 tests.")) as check:
                self.assertEqual(self.run_main("check", "results", "4"), (status, "3 tests.\n" + "".join(f"::error::{one}\n" for one in problems)))
            self.assertEqual(check.call_args.args[:2], (Path("results"), 4))

    def test_the_times_written_are_the_middle_of_the_runs(self):
        with tempfile.TemporaryDirectory() as root:
            runs = []
            for number, seconds in enumerate(({"A": 10, "B": 0.2}, {"A": 30, "C": 4.06}, {"A": 14}), 1):
                run = Path(root) / str(number)
                run.mkdir()
                for name, time in seconds.items():
                    (run / f"TEST-{name}.xml").write_text(SUITE.format(name, 1, 0, time))
                runs.append(str(run))
            file = Path(root) / "seconds.tsv"
            with mock.patch.object(shards, "SECONDS", file):
                self.run_main("seconds", *runs)
            self.assertEqual(shards.read_seconds(file), {"A": 14.0, "C": 4.1})


if __name__ == "__main__":
    unittest.main()
