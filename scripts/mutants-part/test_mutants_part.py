import contextlib
import io
import itertools
import shutil
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

import mutants_part


class Parts(unittest.TestCase):
    def test_every_line_is_in_exactly_one_part(self):
        with tempfile.TemporaryDirectory() as root:
            sources = Path(root)
            (sources / "com/astrovm/crosstune/ui").mkdir(parents=True)
            (sources / "com/astrovm/crosstune/B.kt").write_text("b1\nb2\n")
            (sources / "com/astrovm/crosstune/A.kt").write_text("a1\na2\na3\n")
            (sources / "com/astrovm/crosstune/ui/C.kt").write_text("c1\n")
            (sources / "com/astrovm/crosstune/Ab.java").write_text("j1\n")
            (sources / "com/astrovm/crosstune/notes.txt").write_text("not code\n")
            lines = mutants_part.all_lines(sources)
        self.assertEqual(
            lines,
            [
                "com/astrovm/crosstune/A.kt:1",
                "com/astrovm/crosstune/A.kt:2",
                "com/astrovm/crosstune/A.kt:3",
                "com/astrovm/crosstune/Ab.java:1",
                "com/astrovm/crosstune/B.kt:1",
                "com/astrovm/crosstune/B.kt:2",
                "com/astrovm/crosstune/ui/C.kt:1",
            ],
        )
        for n in (1, 4, 6, 9):
            parts = [mutants_part.part(lines, k, n) for k in range(n)]
            self.assertEqual(list(itertools.chain.from_iterable(parts)), lines, n)
            self.assertLessEqual(max(map(len, parts)) - min(map(len, parts)), 1, n)

    def test_a_part_out_of_range_is_refused(self):
        for k in (-1, 4):
            with self.assertRaises(ValueError):
                mutants_part.part(["a"], k, 4)


class Lived(unittest.TestCase):
    def test_same_line_mutants_remain_distinct(self):
        report = """<mutations>
          <mutation status="SURVIVED"><sourceFile>A.kt</sourceFile><mutatedClass>pkg.A</mutatedClass><mutatedMethod>read</mutatedMethod><methodDescription>()V</methodDescription><lineNumber>10</lineNumber><indexes><index>2</index></indexes><blocks><block>0</block></blocks><description>changed boundary</description></mutation>
          <mutation status="SURVIVED"><sourceFile>A.kt</sourceFile><mutatedClass>pkg.A</mutatedClass><mutatedMethod>read</mutatedMethod><methodDescription>()V</methodDescription><lineNumber>10</lineNumber><indexes><index>4</index></indexes><blocks><block>0</block></blocks><description>changed boundary</description></mutation>
        </mutations>"""
        with tempfile.NamedTemporaryFile("w", suffix=".xml") as file:
            file.write(report)
            file.flush()
            rows, total = mutants_part.lived(Path(file.name))
        self.assertEqual(total, 2)
        self.assertEqual(len(set(rows)), 2)

    def test_a_compose_shape_says_what_kills_it(self):
        report = """<mutations>
          <mutation status="SURVIVED"><sourceFile>A.kt</sourceFile><mutatedClass>pkg.AKt</mutatedClass><mutatedMethod>Row</mutatedMethod><methodDescription>(ILandroidx/compose/runtime/Composer;II)V</methodDescription><mutator>Math</mutator><lineNumber>3</lineNumber><indexes><index>7</index></indexes><description>Replaced bitwise AND with OR</description></mutation>
          <mutation status="SURVIVED"><sourceFile>A.kt</sourceFile><mutatedClass>pkg.AKt</mutatedClass><mutatedMethod>Row</mutatedMethod><methodDescription>(ILandroidx/compose/runtime/Composer;II)V</methodDescription><mutator>Math</mutator><lineNumber>4</lineNumber><indexes><index>9</index></indexes><description>Replaced bitwise OR with AND</description></mutation>
          <mutation status="SURVIVED"><sourceFile>A.kt</sourceFile><mutatedClass>pkg.AKt</mutatedClass><mutatedMethod>Row</mutatedMethod><methodDescription>(ILandroidx/compose/runtime/Composer;II)V</methodDescription><mutator>Negate</mutator><lineNumber>5</lineNumber><indexes><index>11</index></indexes><description>negated conditional</description></mutation>
          <mutation status="KILLED"><sourceFile>A.kt</sourceFile><mutatedClass>pkg.AKt</mutatedClass><mutatedMethod>Row</mutatedMethod><methodDescription>(ILandroidx/compose/runtime/Composer;II)V</methodDescription><mutator>Negate</mutator><lineNumber>6</lineNumber><indexes><index>12</index></indexes><description>negated conditional</description></mutation>
          <mutation status="NO_COVERAGE"><sourceFile>A.kt</sourceFile><mutatedClass>pkg.AKt</mutatedClass><mutatedMethod>Row</mutatedMethod><methodDescription>(ILandroidx/compose/runtime/Composer;II)V</methodDescription><mutator>Void</mutator><lineNumber>6</lineNumber><indexes><index>13</index></indexes><description>removed call to updateScope</description></mutation>
          <mutation status="SURVIVED"><sourceFile>A.kt</sourceFile><mutatedClass>pkg.AKt</mutatedClass><mutatedMethod>Row</mutatedMethod><methodDescription>(ILandroidx/compose/runtime/Composer;II)V</methodDescription><mutator>Void</mutator><lineNumber>7</lineNumber><indexes><index>15</index></indexes><description>removed call to updateScope</description></mutation>
          <mutation status="SURVIVED"><sourceFile>A.kt</sourceFile><mutatedClass>pkg.AKt</mutatedClass><mutatedMethod>Row</mutatedMethod><methodDescription>(ILandroidx/compose/runtime/Composer;II)V</methodDescription><mutator>Negate</mutator><lineNumber>8</lineNumber><indexes><index>17</index></indexes><description>negated conditional</description></mutation>
          <mutation status="SURVIVED"><sourceFile>A.kt</sourceFile><mutatedClass>pkg.AKt</mutatedClass><mutatedMethod>Row</mutatedMethod><methodDescription>(ILandroidx/compose/runtime/Composer;II)V</methodDescription><mutator>Negate</mutator><lineNumber>9</lineNumber><indexes><index>19</index></indexes><description>negated conditional</description></mutation>
        </mutations>"""
        desc = "(ILandroidx/compose/runtime/Composer;II)V"
        shapes = "".join(
            f"pkg.AKt\tRow\t{desc}\t{mutator}\t{index}\t{shape}\t{names}\n"
            for mutator, index, shape, names in [
                ("Math", 7, "DEFAULT", "count"),
                ("Math", 9, "REMEMBER", "text,count"),
                ("Negate", 11, "BITS", "text"),
                ("Negate", 12, "RESTART", ""),
                ("Void", 13, "RESTART", ""),
                ("Void", 15, "RESTART", ""),
                ("Negate", 17, "BITS", ""),
            ]
        )
        with tempfile.TemporaryDirectory() as folder:
            (Path(folder) / "mutations.xml").write_text(report)
            (Path(folder) / "shapes.tsv").write_text(shapes)
            rows, total = mutants_part.lived(Path(folder) / "mutations.xml", Path(folder) / "shapes.tsv")
        self.assertEqual(total, 8)
        self.assertEqual(
            [row.split(" [class=")[0] for row in rows],
            [
                "A.kt:3  survived: Replaced bitwise AND with OR (Compose $default mask of count: test a call that passes it and one that leaves the default)",
                "A.kt:4  survived: Replaced bitwise OR with AND (Compose remember keys text, count: change one key alone and check the result is worked out again)",
                "A.kt:5  survived: negated conditional (Compose $dirty/$changed bits of text: change it alone and check the screen follows)",
                "A.kt:6  no coverage: removed call to updateScope (Compose restart bookkeeping: the composable reads no state, so the call never runs)",
                "A.kt:7  survived: removed call to updateScope (Compose restart: change a state it reads alone and check the screen follows)",
                "A.kt:8  survived: negated conditional (Compose $dirty/$changed bits of its parameters: change it alone and check the screen follows)",
                "A.kt:9  survived: negated conditional",
            ],
        )

    def test_a_restart_no_test_reached_is_not_said_to_read_no_state(self):
        # Row's check of its scope ran (and was killed), so its updateScope not running means Row reads no state.
        # No test composed Column: its restart says nothing of what Column reads.
        def mutation(method, line, status, index, description):
            return f"<mutation status=\"{status}\"><sourceFile>A.kt</sourceFile><mutatedClass>pkg.AKt</mutatedClass><mutatedMethod>{method}</mutatedMethod><methodDescription>{desc}</methodDescription><mutator>M{index}</mutator><lineNumber>{line}</lineNumber><indexes><index>{index}</index></indexes><description>{description}</description></mutation>"

        desc = "(Landroidx/compose/runtime/Composer;I)V"
        report = "<mutations>" + "".join([
            mutation("Row", 2, "KILLED", 1, "negated conditional"),
            mutation("Row", 2, "NO_COVERAGE", 2, "removed call to updateScope"),
            mutation("Column", 3, "NO_COVERAGE", 3, "negated conditional"),
            mutation("Column", 3, "NO_COVERAGE", 4, "removed call to updateScope"),
        ]) + "</mutations>"
        shapes = "".join(f"pkg.AKt\t{method}\t{desc}\tM{index}\t{index}\tRESTART\t\n" for method, index in [("Row", 1), ("Row", 2), ("Column", 3), ("Column", 4)])
        with tempfile.TemporaryDirectory() as folder:
            (Path(folder) / "mutations.xml").write_text(report)
            (Path(folder) / "shapes.tsv").write_text(shapes)
            rows, _ = mutants_part.lived(Path(folder) / "mutations.xml", Path(folder) / "shapes.tsv")
        self.assertEqual(
            [row.split(" [class=")[0] for row in rows],
            [
                "A.kt:2  no coverage: removed call to updateScope (Compose restart bookkeeping: the composable reads no state, so the call never runs)",
                "A.kt:3  no coverage: negated conditional (Compose restart: no test reaches this path, so compose it in one first)",
                "A.kt:3  no coverage: removed call to updateScope (Compose restart: no test reaches this path, so compose it in one first)",
            ],
        )

    def test_an_early_return_reached_does_not_mark_another_restart_composed(self):
        # Reaching an early return's restart at line 10 does not mean any test reached the closing brace at line 25.
        def mutation(line, status, index, description):
            return f"<mutation status=\"{status}\"><sourceFile>A.kt</sourceFile><mutatedClass>pkg.AKt</mutatedClass><mutatedMethod>Banner</mutatedMethod><methodDescription>{desc}</methodDescription><mutator>M{index}</mutator><lineNumber>{line}</lineNumber><indexes><index>{index}</index></indexes><description>{description}</description></mutation>"

        desc = "(ZLandroidx/compose/runtime/Composer;I)V"
        report = "<mutations>" + "".join([
            mutation(10, "KILLED", 1, "negated conditional"),
            mutation(10, "NO_COVERAGE", 2, "removed call to updateScope"),
            mutation(25, "NO_COVERAGE", 3, "negated conditional"),
            mutation(25, "NO_COVERAGE", 4, "removed call to updateScope"),
        ]) + "</mutations>"
        shapes = "".join(f"pkg.AKt\tBanner\t{desc}\tM{index}\t{index}\tRESTART\t\n" for index in (1, 2, 3, 4))
        with tempfile.TemporaryDirectory() as folder:
            (Path(folder) / "mutations.xml").write_text(report)
            (Path(folder) / "shapes.tsv").write_text(shapes)
            rows, _ = mutants_part.lived(Path(folder) / "mutations.xml", Path(folder) / "shapes.tsv")
        self.assertEqual(
            [row.split(" [class=")[0] for row in rows],
            [
                "A.kt:10  no coverage: removed call to updateScope (Compose restart bookkeeping: the composable reads no state, so the call never runs)",
                "A.kt:25  no coverage: negated conditional (Compose restart: no test reaches this path, so compose it in one first)",
                "A.kt:25  no coverage: removed call to updateScope (Compose restart: no test reaches this path, so compose it in one first)",
            ],
        )

    def test_names_left_out_are_said_plainly(self):
        self.assertEqual(mutants_part.label("DEFAULT", [], "SURVIVED"), "$default mask of a parameter: test a call that passes it and one that leaves the default")
        self.assertEqual(mutants_part.label("REMEMBER", [], "SURVIVED"), "remember keys unnamed: change one key alone and check the result is worked out again")

    def test_with_no_shapes_written_rows_are_as_before(self):
        self.assertEqual(mutants_part.shapes(Path("/nonexistent/shapes.tsv")), {})

    def test_what_no_test_caught_is_listed_by_file_and_line(self):
        report = """<mutations>
          <mutation status='KILLED'><sourceFile>A.kt</sourceFile><lineNumber>3</lineNumber><description>killed</description></mutation>
          <mutation status='SURVIVED'><sourceFile>B.kt</sourceFile><lineNumber>10</lineNumber><description>negated conditional</description></mutation>
          <mutation status='NO_COVERAGE'><sourceFile>A.kt</sourceFile><lineNumber>12</lineNumber><description>removed call</description></mutation>
          <mutation status='TIMED_OUT'><sourceFile>A.kt</sourceFile><lineNumber>2</lineNumber><description>loop</description></mutation>
        </mutations>"""
        with tempfile.NamedTemporaryFile("w", suffix=".xml") as file:
            file.write(report)
            file.flush()
            rows, total = mutants_part.lived(Path(file.name))
        self.assertEqual(total, 4)
        self.assertEqual(
            rows,
            [
                "A.kt:2  timed out: loop [class=None method=NoneNone mutator=None index= block=]",
                "A.kt:12  no coverage: removed call [class=None method=NoneNone mutator=None index= block=]",
                "B.kt:10  survived: negated conditional [class=None method=NoneNone mutator=None index= block=]",
            ],
        )

    def test_every_change_that_was_not_killed_is_listed(self):
        # A change that ran out of memory or broke the run isn't killed either: it must not vanish.
        statuses = ["MEMORY_ERROR", "RUN_ERROR", "NON_VIABLE", "NOT_STARTED", "STARTED"]
        report = "<mutations><mutation status='KILLED'><sourceFile>A.kt</sourceFile><lineNumber>1</lineNumber><description>k</description></mutation>"
        report += "".join(f"<mutation status='{s}'><sourceFile>B.kt</sourceFile><lineNumber>{i + 1}</lineNumber><description>d</description></mutation>" for i, s in enumerate(statuses))
        with tempfile.NamedTemporaryFile("w", suffix=".xml") as file:
            file.write(report + "</mutations>")
            file.flush()
            rows, total = mutants_part.lived(Path(file.name))
        self.assertEqual(total, 6)
        self.assertEqual([row.split(": ")[0] for row in rows], [f"B.kt:{i + 1}  {s.lower().replace('_', ' ')}" for i, s in enumerate(statuses)])


class Run(unittest.TestCase):
    """A whole part, with Gradle as a script that writes what PIT would."""

    def run_part(self, writes_failing, prints="", extra=(), failing=True):
        root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, root, ignore_errors=True)
        sources = root / "src/com/astrovm/crosstune"
        sources.mkdir(parents=True)
        (sources / "A.kt").write_text("a1\na2\n")
        reports = root / "reports"
        script = (
            f"echo \"$@\" > {root}/args\n{prints}"
            f"mkdir -p {reports} && cat > {reports}/mutations.xml <<'EOF'\n"
            "<mutations><mutation status='SURVIVED'><sourceFile>A.kt</sourceFile><lineNumber>2</lineNumber><description>negated conditional</description></mutation>"
            "<mutation status='KILLED'><sourceFile>A.kt</sourceFile><lineNumber>1</lineNumber><description>k</description></mutation></mutations>\nEOF\n"
        )
        if writes_failing:
            script += f"printf 'com.astrovm.crosstune.SomeTest.flaky\\n' > {reports}/failing-tests.txt\n"
        (root / "gradle.sh").write_text(script)
        names = ("SOURCES", "LINES", "REPORT", "SHAPES", "FAILING")
        saved = tuple(getattr(mutants_part, name) for name in names)
        self.addCleanup(lambda: [setattr(mutants_part, name, value) for name, value in zip(names, saved)])
        mutants_part.SOURCES, mutants_part.LINES = root / "src", root / "lines.txt"
        mutants_part.REPORT, mutants_part.SHAPES, mutants_part.FAILING = reports / "mutations.xml", reports / "shapes.tsv", reports / "failing-tests.txt"
        # One left from an earlier run is never read.
        reports.mkdir()
        mutants_part.FAILING.write_text("com.astrovm.crosstune.OldTest.gone\n")
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            asked = ["--failing", str(root / "failing.txt")] if failing else []
            status = mutants_part.main(["0", "1", "--gradle", f"sh {root}/gradle.sh", "--lived", str(root / "lived.txt"), *asked, *extra])
        return root, status, out.getvalue()

    def test_a_test_that_failed_before_any_change_is_left_out_and_named(self):
        root, status, out = self.run_part(writes_failing=True)
        self.assertEqual(status, 0)
        # Verbose, so the log says why it failed, and left out rather than stopping the part.
        self.assertIn("-PmutateVerbose=true -PmutateSkipFailing=true", (root / "args").read_text())
        self.assertEqual((root / "failing.txt").read_text(), "com.astrovm.crosstune.SomeTest.flaky\n")
        self.assertIn("Left out, as it failed before any change: com.astrovm.crosstune.SomeTest.flaky", out)
        self.assertEqual((root / "lived.txt").read_text().split(" [")[0], "A.kt:2  survived: negated conditional")
        self.assertIn("1 of 2 changes caught by a test.", out)

    def test_with_no_file_asked_for_the_tests_left_out_are_named_in_the_log_alone(self):
        root, status, out = self.run_part(writes_failing=True, failing=False)
        self.assertEqual(status, 0)
        self.assertIn("Left out, as it failed before any change: com.astrovm.crosstune.SomeTest.flaky", out)
        self.assertFalse((root / "failing.txt").exists())

    def test_with_no_word_of_the_tests_that_failed_the_part_is_broken(self):
        with self.assertRaises(SystemExit) as raised:
            self.run_part(writes_failing=False)
        self.assertIn("FailingTests", str(raised.exception))

    # What PIT, run verbose, prints as it goes: a change and where it is, then what came of it, as the minion says it
    # and as PIT's own process does. The second change is killed, and the third never ends.
    VERBOSE = "".join(
        f"echo '{line}'\n" for line in (
            "stderr  : PIT >> FINE : Running mutation MutationDetails [id=MutationIdentifier [location=Location [clazz=pkg.A, method=read, methodDesc=([I)V], indexes=[7], mutator=org.pitest.Negate], filename=A.kt, block=[0], lineNumber=2, description=negated conditional, testsInOrder=[pkg.ATest.reads(pkg.ATest)]]",
            "stderr  : PIT >> FINE : Mutation MutationIdentifier [location=Location [clazz=pkg.A, method=read, methodDesc=([I)V], indexes=[7], mutator=org.pitest.Negate] detected = SURVIVED",
            "PIT >> FINE : MutationIdentifier [location=Location [clazz=pkg.A, method=read, methodDesc=([I)V], indexes=[7], mutator=org.pitest.Negate] SURVIVED",
            "stderr  : PIT >> FINE : Running mutation MutationDetails [id=MutationIdentifier [location=Location [clazz=pkg.A, method=read, methodDesc=([I)V], indexes=[3], mutator=org.pitest.Math], filename=A.kt, block=[0], lineNumber=1, description=Replaced integer addition with subtraction, testsInOrder=[pkg.ATest.reads(pkg.ATest)]]",
            "PIT >> FINE : MutationIdentifier [location=Location [clazz=pkg.A, method=read, methodDesc=([I)V], indexes=[3], mutator=org.pitest.Math] KILLED by [pkg.ATest.reads(pkg.ATest)]",
            "stderr  : PIT >> FINE : Running mutation MutationDetails [id=MutationIdentifier [location=Location [clazz=pkg.A, method=read, methodDesc=([I)V], indexes=[5], mutator=org.pitest.Boundary], filename=A.kt, block=[0], lineNumber=1, description=changed conditional boundary, testsInOrder=[pkg.ATest.reads(pkg.ATest)]]",
        )
    )

    def test_a_part_at_its_time_limit_is_stopped_and_lists_what_it_got_to(self):
        unfinished = Path(tempfile.mkdtemp()) / "unfinished.txt"
        self.addCleanup(shutil.rmtree, unfinished.parent, ignore_errors=True)
        started = time.monotonic()
        root, status, out = self.run_part(writes_failing=False, prints=self.VERBOSE + "sleep 60\n",
                                          extra=("--stop-after", "0.03", "--unfinished", str(unfinished)))
        self.assertLess(time.monotonic() - started, 30)
        self.assertEqual(status, 0)
        # What it printed still shows in the job's log.
        self.assertIn("detected = SURVIVED", out)
        self.assertEqual((root / "lived.txt").read_text().splitlines(), [
            "A.kt:1  no result: changed conditional boundary [class=pkg.A method=read([I)V mutator=org.pitest.Boundary index=5]",
            "A.kt:2  survived: negated conditional [class=pkg.A method=read([I)V mutator=org.pitest.Negate index=7]",
        ])
        self.assertIn("1 of 3 changes caught by a test.", out)
        # Stopped before PIT said which tests failed before any change, it names none.
        self.assertEqual((root / "failing.txt").read_text(), "")
        said = unfinished.read_text()
        self.assertIn("Part 0 of 1 stopped at its time limit of 0.03 minutes, after PIT started 3 of its changes", said)
        self.assertIn(said.strip(), out)

    def test_a_part_that_ends_in_time_is_read_from_its_report_and_not_unfinished(self):
        unfinished = Path(tempfile.mkdtemp()) / "unfinished.txt"
        self.addCleanup(shutil.rmtree, unfinished.parent, ignore_errors=True)
        unfinished.write_text("left from an earlier run\n")
        root, status, out = self.run_part(writes_failing=True, prints=self.VERBOSE,
                                          extra=("--stop-after", "5", "--unfinished", str(unfinished)))
        self.assertEqual(status, 0)
        self.assertEqual((root / "lived.txt").read_text().split(" [")[0], "A.kt:2  survived: negated conditional")
        self.assertIn("1 of 2 changes caught by a test.", out)
        self.assertEqual(unfinished.read_text(), "")

    def test_a_run_that_ended_as_its_time_ran_out_is_not_stopped(self):
        # PIT has ended, and its last lines are still being read when the time runs out: the part ended in time.
        class Ended:
            # Past the largest process ID Linux gives, so no process is ever signalled.
            pid = 4_194_305

            def __init__(self, *args, **kwargs):
                self.stdout = self.lines()

            @staticmethod
            def lines():
                yield "a line\n"
                time.sleep(0.5)
                yield "the last line\n"

            def poll(self):
                return 0

            def wait(self):
                return 0

            def __enter__(self):
                return self

            def __exit__(self, *raised):
                return False

        out = io.StringIO()
        with mock.patch.object(mutants_part.subprocess, "Popen", Ended), contextlib.redirect_stdout(out):
            self.assertIsNone(mutants_part.run_for(["pit"], 0.05))
        self.assertIn("the last line", out.getvalue())
        self.assertNotIn("Stopping PIT", out.getvalue())

    def test_a_broken_run_that_ends_in_time_still_fails(self):
        with self.assertRaises(subprocess.CalledProcessError):
            self.run_part(writes_failing=True, prints="exit 3\n", extra=("--stop-after", "5"))


class Branch(unittest.TestCase):
    """scripts/mutants.py, for a pull request, lists the same changes the weekly run does."""

    def test_a_memory_error_is_listed_and_fails_the_run(self):
        root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, root, ignore_errors=True)
        # A parameterized test, and PIT saying it ran it, as mutants.py checks it did (Issue #1560).
        (root / "tests").mkdir()
        (root / "tests/FitTest.kt").write_text("package com.astrovm.crosstune\n\n@RunWith(ParameterizedRobolectricTestRunner::class)\nclass FitTest(val n: Int)\n")
        (root / "gradle.sh").write_text(
            "echo 'PIT >> FINE : Gathering coverage for test Description [testClass=com.astrovm.crosstune.FitTest, name=fits[1](x)]'\n"
            f"mkdir -p {root}/r && cat > {root}/r/mutations.xml <<'EOF'\n"
            "<mutations><mutation status='MEMORY_ERROR'><sourceFile>M.kt</sourceFile><lineNumber>741</lineNumber><description>oom</description></mutation></mutations>\nEOF\n"
        )
        sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
        import mutants

        names = ("LINES", "REPORT", "TESTS", "changed_lines")
        saved = tuple(getattr(mutants, name) for name in names)
        self.addCleanup(lambda: [setattr(mutants, name, value) for name, value in zip(names, saved)])
        mutants.LINES, mutants.REPORT, mutants.TESTS = root / "lines.txt", root / "r/mutations.xml", root / "tests"
        mutants.changed_lines = lambda base: ["M.kt:741"]
        out = io.StringIO()
        sys.argv = ["mutants.py", "--gradle", f"sh {root}/gradle.sh"]
        with contextlib.redirect_stdout(out):
            status = mutants.main()
        self.assertEqual(status, 1)
        self.assertIn("M.kt:741  memory error: oom", out.getvalue())
        self.assertIn("0 of 1 changes caught by a test.", out.getvalue())

    def test_changed_lines_of_kotlin_and_java_are_listed(self):
        root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, root, ignore_errors=True)
        code = root / "app/src/main/java/com/astrovm/crosstune"
        code.mkdir(parents=True)
        files = {"A.kt": "a1\na2\n", "J.java": "j1\nj2\n", "notes.txt": "n1\n"}
        for name, text in files.items():
            (code / name).write_text(text)
        git = ["git", "-c", "user.name=test", "-c", "user.email=test@example.invalid", "-c", "commit.gpgsign=false"]
        subprocess.run(["git", "init", "-q", "-b", "main"], cwd=root, check=True)
        subprocess.run([*git, "add", "."], cwd=root, check=True)
        subprocess.run([*git, "commit", "-q", "-m", "test: base"], cwd=root, check=True)
        for name in files:
            (code / name).write_text((code / name).read_text() + "new\n")
        sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
        import mutants

        saved = mutants.ROOT
        self.addCleanup(lambda: setattr(mutants, "ROOT", saved))
        mutants.ROOT = root
        self.assertEqual(mutants.changed_lines("main"), ["com/astrovm/crosstune/A.kt:3", "com/astrovm/crosstune/J.java:3"])


if __name__ == "__main__":
    unittest.main()
