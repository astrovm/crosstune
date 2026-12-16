import contextlib
import io
import itertools
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import xml.etree.ElementTree as ET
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
            self.assertEqual(sorted(itertools.chain.from_iterable(parts), key=lines.index), lines, n)
            self.assertLessEqual(max(map(len, parts)) - min(map(len, parts)), 1, n)
            for job in parts:
                self.assertEqual(job, sorted(job, key=lines.index), n)

    def test_every_job_takes_each_nth_line_of_all_the_code_when_no_line_costs_more(self):
        # A few lines of one Compose screen took up most of the time in three adjacent jobs, and later
        # one week's 16 jobs held both of the largest screens. Now each of the 64 takes from all of the code.
        for size in (0, 1, 63, 64, 65, 1077, 68001):
            lines = list(range(size))
            jobs = mutants_part.parts(lines, 64)
            self.assertEqual(len(jobs), 64)
            for index, job in enumerate(jobs):
                self.assertEqual(job, lines[index::64], (index, size))
                self.assertEqual(job, mutants_part.part(lines, index, 64))

    def test_a_week_samples_all_of_the_code_not_one_quarter(self):
        lines = list(range(6400))
        for week in range(4):
            jobs = [mutants_part.part(lines, k, 64) for k in range(16 * week, 16 * (week + 1))]
            taken = sorted(itertools.chain.from_iterable(jobs))
            for quarter in range(4):
                self.assertEqual(sum(1 for line in taken if quarter * 1600 <= line < (quarter + 1) * 1600), 400, (week, quarter))

    def test_a_part_out_of_range_is_refused(self):
        for k in (-1, 4):
            with self.assertRaises(ValueError):
                mutants_part.part(["a"], k, 4)

    def test_the_body_line_carries_the_cost_of_checking_a_composables_inputs(self):
        with tempfile.TemporaryDirectory() as root:
            src = Path(root)
            (src / "ui").mkdir()
            (src / "ui/A.kt").write_text(
                "@Composable\ninternal fun Header() {}\n"
                "@Composable\nprivate fun Row(\n    text: String,\n    onTap: () -> Unit = {},\n) =\n    Header()\n"
                "@NonRestartableComposable\n@Composable\nfun Small() {}\n"
                "@Composable\n@NonRestartableComposable\nfun Other() {}\n"
                "val one = remember(text) { 1 }\n"
                "LaunchedEffect(a, b) { run() }\n"
                "rememberSaveable(a) {} + remember(b) {}\n"
                "@Composable fun Body(text: String) { remember(text) {} }\n"
            )
            (src / "A.java").write_text("remember(a, b)\n")
            (src / "B.kt").write_bytes(b"\n@Composable\nfun Header() {}\n")
            (src / "C.kt").write_bytes(b"\r\n@Composable\r\nfun Header() {}\r\n")
            self.assertEqual(mutants_part.weights(src), {
                "B.kt:3": 62, "C.kt:3": 62,
                "ui/A.kt:2": 62, "ui/A.kt:8": 182,
                "ui/A.kt:15": 25, "ui/A.kt:16": 50, "ui/A.kt:17": 50, "ui/A.kt:18": 137,
            })

    def test_a_composable_with_a_return_type_does_not_swallow_the_next_one(self):
        with tempfile.TemporaryDirectory() as root:
            src = Path(root)
            (src / "A.kt").write_text(
                "@Composable\n"
                "private fun Modifier.tap(a: String, b: () -> Unit): Modifier {\n"
                "    val x = 1\n"
                "    return this\n"
                "}\n"
                "@Composable\n"
                "private fun Line(text: String, style: Int) {\n"
                "}\n"
                "@NonSkippableComposable\n"
                "@Composable\n"
                "private fun <T> Choice(\n"
                "    label: String,\n"
                "    onTap: (() -> Unit)? = null,\n"
                "    mark: (@Composable (choice: T, inList: Boolean) -> Unit)? = null\n"
                ") = Unit\n"
                "interface Face {\n"
                "    @Composable\n"
                "    fun Abstract(a: Int)\n"
                "    fun other() = Unit\n"
                "}\n"
                "@Composable\n"
                "private fun After(x: Int) {}\n"
            )
            self.assertEqual(
                mutants_part.weights(src),
                {"A.kt:2": 162, "A.kt:7": 162, "A.kt:15": 352, "A.kt:22": 112},
            )

    def test_heavy_lines_go_to_the_lightest_job_of_all_weeks_and_the_rest_follow_in_turn(self):
        lines = list(range(40))
        weights = {1: 9, 22: 2, 24: 5, 26: 3, 30: 100}
        jobs = mutants_part.parts(lines, 8, weights)
        # Heaviest first, each to the job with the lowest cost so far: 30, 1, 24, 26 and 22 go to jobs 0 to 4.
        # The other lines go in turn, starting with the jobs that took none, then the cheapest.
        self.assertEqual(jobs[0], [8, 16, 27, 30, 36])
        self.assertEqual(jobs[1], [1, 7, 15, 25, 35])
        self.assertEqual(jobs[2], [6, 14, 23, 24, 34])
        self.assertEqual(jobs[3], [5, 13, 21, 26, 33])
        self.assertEqual(jobs[4], [4, 12, 20, 22, 32])
        self.assertEqual(jobs[5], [0, 9, 17, 28, 37])
        self.assertEqual(jobs[7], [3, 11, 19, 31, 39])
        self.assertEqual(sorted(itertools.chain.from_iterable(jobs)), lines)

    def test_at_equal_cost_the_job_with_fewer_lines_gets_the_next_one(self):
        lines = list(range(24))
        # The first job gets one line costing two. The rest start with the other jobs, which cost nothing yet.
        jobs = mutants_part.parts(lines, 8, {1: 1})
        self.assertEqual(jobs[0], [1, 8, 16])
        self.assertEqual(jobs[1], [0, 9, 17])
        self.assertEqual(jobs[7], [7, 15, 23])

    def test_every_job_takes_its_share_of_each_compose_file_wherever_it_is_in_the_code(self):
        # All the screens sit in the first quarter, as A..F did, and one file has costly headers.
        lines = [f"Screen{s}.kt:{n}" for s in range(3) for n in range(1, 401)] + [f"Z{z}.kt:{n}" for z in range(4) for n in range(1, 901)]
        ui = {"Screen0.kt", "Screen1.kt", "Screen2.kt"}
        weights = {f"Screen0.kt:{n}": 62 + 50 * (n % 5) for n in range(1, 401, 9)}
        jobs = mutants_part.parts(lines, 64, weights, ui)
        self.assertEqual(sorted(itertools.chain.from_iterable(jobs), key=lines.index), lines)
        screen = [sum(line.startswith("Screen") for line in job) for job in jobs]
        self.assertLessEqual(max(screen) - min(screen), 1)
        for name in ui:
            per_file = [sum(line.startswith(name + ":") for line in job) for job in jobs]
            self.assertLessEqual(max(per_file), -(-400 // 64) + 1, name)
        headers = [sum(weights.get(line, 0) for line in job) for job in jobs]
        self.assertLessEqual(max(headers) - min(headers), max(weights.values()))
        # Each week holds a quarter of the screen lines, give or take one a job, where the old weekly quarters
        # put them all in week 0.
        for week in range(4):
            self.assertLessEqual(abs(sum(screen[16 * week : 16 * (week + 1)]) - 1200 / 4), 16, week)
        costs = [sum(1 + weights.get(line, 0) + mutants_part.UI_LINE * (line.split(":")[0] in ui) for line in job) for job in jobs]
        self.assertLessEqual(max(costs) - min(costs), max(weights.values()) + 1 + mutants_part.UI_LINE)

    def test_a_compose_file_line_counts_more_so_the_other_job_takes_the_next_plain_line(self):
        lines = ["S.kt:1", "P.kt:1", "P.kt:2", "P.kt:3", "P.kt:4"]
        weights = {"S.kt:1": 2, "P.kt:1": 4}
        # In a Compose file the header costs 1 + 2 + UI_LINE, more than the plain header's 1 + 4.
        self.assertEqual(mutants_part.parts(lines, 2, weights, {"S.kt"}), [["S.kt:1", "P.kt:3"], ["P.kt:1", "P.kt:2", "P.kt:4"]])
        # With no Compose file the plain header costs more, and its job takes the next plain line last.
        self.assertEqual(mutants_part.parts(lines, 2, weights), [["P.kt:1", "P.kt:3"], ["S.kt:1", "P.kt:2", "P.kt:4"]])

    def test_the_lines_of_compose_files_are_dealt_in_turn_before_the_rest(self):
        lines = ["P.kt:1", "S.kt:1", "S.kt:2", "S.kt:3", "P.kt:2", "P.kt:3", "P.kt:4"]
        # The three screen lines go to three jobs, and the fourth job takes the first plain line.
        self.assertEqual(mutants_part.parts(lines, 4, None, {"S.kt"}),
                         [["S.kt:1", "P.kt:2"], ["S.kt:2", "P.kt:3"], ["S.kt:3", "P.kt:4"], ["P.kt:1"]])
        self.assertEqual(mutants_part.parts(lines, 4), [["P.kt:1", "P.kt:2"], ["S.kt:1", "P.kt:3"], ["S.kt:2", "P.kt:4"], ["S.kt:3"]])

    def test_files_with_compose_code_are_the_ui_files(self):
        with tempfile.TemporaryDirectory() as root:
            src = Path(root)
            (src / "ui").mkdir()
            (src / "ui/Screen.kt").write_text("// 音楽\n@Composable\nfun Screen() {}\n", encoding="utf-8")
            (src / "Plain.kt").write_text("fun plain() = 1\n")
            (src / "Java.java").write_text("// @Composable\n")
            self.assertEqual(mutants_part.ui_files(src), {"ui/Screen.kt"})

    def test_the_same_lines_give_the_same_parts_whatever_order_the_costs_were_found_in(self):
        lines = [f"F{f}.kt:{n}" for f in range(5) for n in range(1, 300)]
        weights = {line: 25 * (i % 4 + 1) for i, line in enumerate(lines) if i % 7 == 0}
        backwards = dict(reversed(list(weights.items())))
        ui = {"F1.kt", "F3.kt"}
        self.assertEqual(mutants_part.parts(lines, 64, weights, ui), mutants_part.parts(lines, 64, backwards, frozenset(ui)))

    def test_a_runner_with_an_ascii_locale_counts_non_ascii_headers_too(self):
        with tempfile.TemporaryDirectory() as root:
            (Path(root) / "Song.kt").write_text("// 音楽\n@Composable fun Song() {}\n", encoding="utf-8")
            code = "from pathlib import Path; import mutants_part as m, sys; print(m.weights(Path(sys.argv[1])))"
            result = subprocess.check_output(
                [sys.executable, "-c", code, root], cwd=Path(mutants_part.__file__).parent,
                env={"LC_ALL": "C", "PYTHONUTF8": "0", "PYTHONCOERCECLOCALE": "0"}, text=True,
            )
            self.assertEqual(result.strip(), "{'Song.kt:2': 62}")

    def test_the_64_jobs_cover_every_line_once_with_unequal_weeks_and_duplicate_costs(self):
        lines = list(range(801))
        # The costly lines sit in the first half, as the screens do.
        weights = {k: 62 + 50 * (k % 11) for k in range(1, 400, 5)}
        jobs = mutants_part.parts(lines, 64, weights)
        self.assertEqual(sorted(itertools.chain.from_iterable(jobs)), lines)
        costs = [sum(1 + weights.get(n, 0) for n in job) for job in jobs]
        old = [lines[len(lines) * k // 64 : len(lines) * (k + 1) // 64] for k in range(64)]
        previous = [sum(1 + weights.get(n, 0) for n in job) for job in old]
        self.assertLess(max(costs), max(previous) / 2)
        self.assertEqual(sum(costs), sum(previous))
        self.assertLessEqual(max(costs) - min(costs), max(weights.values()))

    def test_the_apps_own_code_gives_every_job_the_same_share_of_compose_work(self):
        # 0e71153f8 put the two largest screens' weeks at 34,677 and 38,909 header weight, and weeks 2 and 3 at
        # 15,510 and 18,232: part 0 got 185 lines of CrosstuneScreen.kt and ran out of time.
        sources = mutants_part.SOURCES
        lines = mutants_part.all_lines(sources)
        weights = mutants_part.weights(sources)
        ui = mutants_part.ui_files(sources)
        jobs = mutants_part.parts(lines, 64, weights, ui)
        self.assertEqual(sorted(itertools.chain.from_iterable(jobs)), sorted(lines))
        self.assertEqual(sum(map(len, jobs)), len(lines))
        heaviest = max(weights.values())
        headers = [sum(weights.get(line, 0) for line in job) for job in jobs]
        # 0e71153f8 ranged from 948 to 2,440. Giving each costly line to the cheapest job keeps them within one line.
        self.assertLessEqual(max(headers) - min(headers), heaviest)
        screen = [sum(line.rpartition(":")[0] in ui for line in job) for job in jobs]
        self.assertLessEqual(max(screen) - min(screen), 6)
        costs = [sum(1 + weights.get(line, 0) + mutants_part.UI_LINE * (line.rpartition(":")[0] in ui) for line in job) for job in jobs]
        self.assertLessEqual(max(costs) - min(costs), heaviest + 1 + mutants_part.UI_LINE)
        sizes = list(map(len, jobs))
        self.assertLessEqual(max(sizes) - min(sizes), 8)
        # A job can take a few of a file's costly lines on top of its share of the others.
        for name in ui:
            total = sum(line.rpartition(":")[0] == name for line in lines)
            self.assertLessEqual(max(sum(line.rpartition(":")[0] == name for line in job) for job in jobs), -(-total // 64) + 3, name)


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

    def test_a_completed_report_reads_even_the_last_shape_without_a_line_break(self):
        with tempfile.TemporaryDirectory() as directory:
            shapes = Path(directory) / "shapes.tsv"
            shapes.write_text("pkg.A\tread\t([I)V\torg.pitest.Negate\t7\tREMEMBER\tclock")
            change = mutants_part.logged(mutants_part.DETAILS.search(Run.VERBOSE.splitlines()[0]), "SURVIVED")
            rows, total = mutants_part.tally([change], shapes)
        self.assertEqual(total, 1)
        self.assertIn("Compose remember keys clock", rows[0])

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

    def run_part(self, writes_failing, prints="", extra=(), failing=True, part=("0", "1"), size=2, code=None):
        root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, root, ignore_errors=True)
        sources = root / "src/com/astrovm/crosstune"
        sources.mkdir(parents=True)
        (sources / "A.kt").write_text("a\n" * size if code is None else code)
        reports = root / "reports"
        script = (
            f"echo \"$@\" > {root}/args\n{prints}"
            f"mkdir -p {reports} && cat > {reports}/mutations.xml <<'EOF'\n"
            "<mutations><mutation status='SURVIVED'><sourceFile>A.kt</sourceFile><lineNumber>2</lineNumber><description>negated conditional</description></mutation>"
            "<mutation status='KILLED'><sourceFile>A.kt</sourceFile><lineNumber>1</lineNumber><description>k</description></mutation></mutations>\nEOF\n"
        )
        if writes_failing:
            script += f"printf 'com.astrovm.crosstune.SomeTest.flaky\\ncom.astrovm.crosstune.OtherTest.slow\\n' > {reports}/failing-tests.txt\n"
        (root / "gradle.sh").write_text(script)
        names = ("ROOT", "SOURCES", "LINES", "REPORT", "SHAPES", "FAILING")
        saved = tuple(getattr(mutants_part, name) for name in names)
        self.addCleanup(lambda: [setattr(mutants_part, name, value) for name, value in zip(names, saved)])
        mutants_part.ROOT = root
        mutants_part.SOURCES, mutants_part.LINES = root / "src", root / "lines.txt"
        mutants_part.REPORT, mutants_part.SHAPES, mutants_part.FAILING = reports / "mutations.xml", reports / "shapes.tsv", reports / "failing-tests.txt"
        # One left from an earlier run is never read.
        reports.mkdir()
        mutants_part.FAILING.write_text("com.astrovm.crosstune.OldTest.gone\n")
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            asked = ["--failing", str(root / "failing.txt")] if failing else []
            status = mutants_part.main([*part, "--gradle", "sh gradle.sh", "--lived", str(root / "lived.txt"), *asked, *extra])
        return root, status, out.getvalue()

    def test_a_test_that_failed_before_any_change_is_left_out_and_named(self):
        root, status, out = self.run_part(writes_failing=True)
        self.assertEqual(status, 0)
        self.assertIn("Part 0 of 1: 2 lines, first com/astrovm/crosstune/A.kt:1, last com/astrovm/crosstune/A.kt:2.", out.splitlines())
        # PIT on the part's lines, verbose so the log says why a test failed, and with that test left out rather than
        # stopping the part.
        self.assertEqual((root / "args").read_text().split(),
                         [":app:pitestDebug", f"-PmutateLines={root / 'lines.txt'}", "-PmutateVerbose=true", "-PmutateSkipFailing=true"])
        self.assertEqual((root / "failing.txt").read_text(), "com.astrovm.crosstune.SomeTest.flaky\ncom.astrovm.crosstune.OtherTest.slow\n")
        self.assertIn("Left out, as it failed before any change: com.astrovm.crosstune.SomeTest.flaky", out.splitlines())
        self.assertIn("Left out, as it failed before any change: com.astrovm.crosstune.OtherTest.slow", out.splitlines())
        self.assertEqual((root / "lived.txt").read_text().split(" [")[0], "A.kt:2  survived: negated conditional")
        self.assertIn("1 of 2 changes caught by a test.", out)

    def test_with_no_file_asked_for_the_tests_left_out_are_named_in_the_log_alone(self):
        root, status, out = self.run_part(writes_failing=True, failing=False)
        self.assertEqual(status, 0)
        self.assertIn("Left out, as it failed before any change: com.astrovm.crosstune.SomeTest.flaky", out.splitlines())
        self.assertFalse((root / "failing.txt").exists())

    def test_two_slow_screens_go_to_different_pit_runs_even_if_they_were_the_same_distance_apart(self):
        code = "@Composable\nfun One() {}\n@Composable\nfun Two() {}\n" + "a\n" * 12
        # Both headers cost more than the rest, so the two jobs that take them get the other lines last.
        for k, expected in enumerate([[2, 9], [4, 10]]):
            root, status, _ = self.run_part(writes_failing=True, part=(str(k), "8"), code=code)
            self.assertEqual(status, 0)
            self.assertEqual((root / "lines.txt").read_text().splitlines(), [f"com/astrovm/crosstune/A.kt:{i}" for i in expected])

    def test_the_log_names_the_ends_of_the_lines_actually_sent_to_pit(self):
        root, status, out = self.run_part(writes_failing=True, part=("4", "8"), size=22)
        self.assertEqual(status, 0)
        lines = [f"com/astrovm/crosstune/A.kt:{n}" for n in (5, 13, 21)]
        self.assertEqual((root / "lines.txt").read_text().splitlines(), lines)
        self.assertIn(f"Part 4 of 8: 3 lines, first {lines[0]}, last {lines[-1]}.", out.splitlines())

    def test_an_empty_part_runs_nothing_and_says_so(self):
        # Two lines in three parts: the last is empty.
        root, status, out = self.run_part(writes_failing=True, part=("2", "3"))
        self.assertEqual(status, 0)
        self.assertFalse((root / "args").exists())
        self.assertIn("Part 2 of 3 is empty.", out.splitlines())
        self.assertIn("0 of 0 changes caught by a test.", out.splitlines())
        # Nothing lived, and no test from an earlier run's file is named.
        self.assertEqual((root / "lived.txt").read_text(), "")
        self.assertEqual((root / "failing.txt").read_text(), "")
        self.assertFalse(mutants_part.FAILING.exists())

    def test_with_no_word_of_the_tests_that_failed_the_part_is_broken(self):
        with self.assertRaises(SystemExit) as raised:
            self.run_part(writes_failing=False)
        self.assertEqual(str(raised.exception), "PIT wrote no failing-tests.txt: the FailingTests plugin in tools/pitest-changed-lines didn't run.")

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

    def test_uncovered_changes_are_named_even_when_stopped_in_the_first_class_before_pit_writes_xml(self):
        details = ("PIT >> FINE : No coverage for mutation MutationDetails [id=MutationIdentifier [location=Location "
                   "[clazz=song.Lyrics, method=notCalled, methodDesc=(I)I], indexes=[5], mutator=org.pitest.Math], "
                   "filename=Words.java, block=[0], lineNumber=3, description=replaced addition, testsInOrder=[]]")
        progress = mutants_part.Progress()
        progress.read(details)
        progress.read(details)
        progress.read(details.replace("indexes=[5]", "indexes=[5, 6]"))
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "mutations.xml"
            report.touch()
            shapes = report.with_suffix(".tsv")
            shapes.write_text("song.Lyrics\tnotCalled\t(I)I\torg.pitest.Math\t5\tRESTART\t\n")
            with mock.patch.multiple(mutants_part, REPORT=report, SHAPES=shapes):
                rows, total = progress.lived()
        self.assertEqual(total, 2)
        self.assertEqual(len(rows), 2)
        self.assertIn("Words.java:3  no coverage: replaced addition", rows[0])
        self.assertIn("index=5 block=0]", rows[0])
        self.assertIn("index=5,6 block=0]", rows[1])
        for row in rows:
            self.assertIn("Compose restart: no test reaches this path", row)

    def test_logged_changes_round_trip_through_the_xml_report(self):
        details = self.VERBOSE.splitlines()[0].replace("[7]", "[7, 11]").replace("[0]", "[0, 2]")
        item = mutants_part.logged(mutants_part.DETAILS.search(details), "SURVIVED")
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "mutations.xml"
            report.write_bytes(b"<mutations>" + ET.tostring(item) + b"<mutation")
            recovered, = mutants_part.completed(report)
            rows, total = mutants_part.tally([recovered], report.with_suffix(".tsv"))
        self.assertEqual(total, 1)
        self.assertEqual(rows, [
            "A.kt:2  survived: negated conditional [class=pkg.A method=read([I)V mutator=org.pitest.Negate index=7,11 block=0,2]"
        ])

    def test_either_process_can_supply_the_result_before_the_xml_arrives(self):
        start, minion, pit = self.VERBOSE.splitlines()[:3]
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "mutations.xml"
            with mock.patch.multiple(mutants_part, REPORT=report, SHAPES=report.with_suffix(".tsv")):
                for entries in ((start, minion), (start, pit), (pit, start)):
                    progress = mutants_part.Progress()
                    for line in entries:
                        progress.read(line)
                    rows, total = progress.lived()
                    self.assertEqual(total, 1)
                    self.assertIn("A.kt:2  survived: negated conditional", rows[0])

    def test_a_retry_stopped_before_its_result_does_not_inherit_an_earlier_kill(self):
        start, killed = self.VERBOSE.splitlines()[3:5]
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "mutations.xml"
            with mock.patch.multiple(mutants_part, REPORT=report, SHAPES=report.with_suffix(".tsv")):
                progress = mutants_part.Progress()
                # A start can also be repeated before there is any result to replace.
                for line in (start, killed, start, start):
                    progress.read(line)
                rows, total = progress.lived()
                self.assertEqual(total, 1)
                self.assertEqual(len(rows), 1)
                self.assertIn("A.kt:1  no result: Replaced integer addition", rows[0])
                progress.read(killed)
                self.assertEqual(progress.lived(), ([], 1))

    def test_a_stopped_part_includes_uncovered_changes_and_combines_the_report_with_its_last_log_entries(self):
        progress = mutants_part.Progress()
        # A minion first reported a kill for index 7. PIT's final answer in the XML wins.
        for line in self.VERBOSE.replace("SURVIVED", "KILLED").splitlines():
            progress.read(line)
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "mutations.xml"
            shapes = Path(directory) / "shapes.tsv"
            # No minion starts index 17. Both the XML and the minion name index 7. Stop in the next record.
            report.write_text("""<?xml version="1.0" encoding="UTF-8"?>
<mutations partial="true">
<mutation status="NO_COVERAGE"><sourceFile>A.kt</sourceFile><mutatedClass>pkg.A</mutatedClass>
<mutatedMethod>read</mutatedMethod><methodDescription>([I)V</methodDescription><mutator>org.pitest.Remove</mutator>
<lineNumber>4</lineNumber><indexes><index>17</index></indexes><blocks><block>2</block></blocks>
<description>removed call to updateScope</description></mutation>
<mutation status="SURVIVED"><sourceFile>A.kt</sourceFile><mutatedClass>pkg.A</mutatedClass>
<mutatedMethod>read</mutatedMethod><methodDescription>([I)V</methodDescription><mutator>org.pitest.Negate</mutator>
<lineNumber>2</lineNumber><indexes><index>7</index></indexes><blocks><block>0</block></blocks>
<description>negated conditional</description></mutation>
<mutation status="KILLED"><sourceFile>A.kt</sourceFi""")
            shapes.write_text("pkg.A\tread\t([I)V\torg.pitest.Remove\t17\tRESTART\t\n"
                              "pkg.A\tread\t([I)V\torg.pitest.Boundary\t5\tREMEMBER\tclock\n")
            with shapes.open("ab") as output:
                output.write(b"pkg.A\tread\t\xe3")
            with self.assertRaises(UnicodeDecodeError):
                mutants_part.shapes(shapes)
            with mock.patch.object(mutants_part, "REPORT", report), mock.patch.object(mutants_part, "SHAPES", shapes):
                rows, total = progress.lived()
        self.assertEqual(total, 4)
        self.assertEqual(len(rows), 3)
        self.assertIn("A.kt:1  no result: changed conditional boundary (Compose remember keys clock", rows[0])
        self.assertIn("index=5 block=0]", rows[0])
        self.assertIn("A.kt:2  survived: negated conditional", rows[1])
        self.assertIn("A.kt:4  no coverage: removed call to updateScope (Compose restart: no test reaches this path", rows[2])
        self.assertIn("index=17 block=2]", rows[2])

    def test_stopping_while_the_failed_tests_are_being_written_keeps_whole_names_and_the_mutations(self):
        def stop(command, seconds, progress):
            self.assertEqual(seconds, 270 * 60)
            mutants_part.FAILING.write_bytes("One.olé\n\nTwo.fail\nThree.é".encode()[:-1])
            progress.read(self.VERBOSE.splitlines()[0].replace("Running", "No coverage for"))
            return progress

        with mock.patch.object(mutants_part, "run_for", side_effect=stop):
            root, status, out = self.run_part(False, extra=("--stop-after", "270"))
        self.assertEqual(status, 0)
        self.assertIn("0 of 1 changes caught by a test.", out)
        self.assertIn("stopped at its time limit of 270 minutes", out)
        self.assertIn("A.kt:2  no coverage: negated conditional", (root / "lived.txt").read_text())
        self.assertEqual((root / "failing.txt").read_text(), "One.olé\nTwo.fail\n")
        # A completed run must still report a broken file.
        with self.assertRaises(UnicodeDecodeError):
            mutants_part.failing(mutants_part.FAILING)

    def rerun(self, root, script, error, timed=True):
        (root / "gradle.sh").write_text(script)
        files = [root / name for name in ("lived.txt", "failing.txt", "unfinished.txt")]
        limit = ["--stop-after", "270"] if timed else []
        with contextlib.redirect_stdout(io.StringIO()), self.assertRaises(error) as raised:
            mutants_part.main(["0", "1", "--gradle", "sh gradle.sh", *limit,
                               "--lived", str(files[0]), "--failing", str(files[1]), "--unfinished", str(files[2])])
        if error is subprocess.CalledProcessError:
            self.assertEqual(raised.exception.returncode, 3)
            self.assertEqual(raised.exception.cmd[:2], ["sh", "gradle.sh"])
        return files

    def test_a_failed_rerun_cannot_upload_the_previous_parts_results(self):
        root, _, _ = self.run_part(True)
        (root / "unfinished.txt").touch()
        mutants_part.SHAPES.write_text("old shape\n")
        files = self.rerun(root, "exit 3\n", subprocess.CalledProcessError)
        files.extend([mutants_part.SHAPES, mutants_part.REPORT, mutants_part.FAILING])
        self.assertEqual([path.name for path in files if path.exists()], [])

    def test_a_failure_after_logging_changes_keeps_them_and_still_fails(self):
        root, _, _ = self.run_part(True)
        uncovered = self.VERBOSE.splitlines()[0].replace("Running", "No coverage for")
        for ending, error in (("exit 3", subprocess.CalledProcessError),
                              ("touch reports/failing-tests.txt", FileNotFoundError),
                              ("echo '<mutations><mutation' > reports/mutations.xml", ET.ParseError),
                              ("echo '<mutations/>' > reports/mutations.xml", SystemExit)):
            with self.subTest(ending=ending):
                lived, failing, unfinished = self.rerun(root, uncovered + "\n" + ending + "\n", error)
                self.assertIn("A.kt:2  no coverage: negated conditional", lived.read_text())
                self.assertEqual(failing.read_text(), "")
                self.assertEqual(unfinished.read_text(), "Part 0 of 1 failed. PIT started or reported 1 change. "
                                                        "The list may miss other changes, including ones no test reached.\n")

    def test_even_an_untimed_failure_keeps_whole_xml_records_and_skipped_tests(self):
        root, _, _ = self.run_part(True)
        # An XML file cut before its closing tag still has one whole mutation.
        script = ("printf 'One.fail\\nTwo.par' > reports/failing-tests.txt\n"
                  "echo '<mutations><mutation status=\"SURVIVED\"><sourceFile>A.kt</sourceFile><lineNumber>1</lineNumber>"
                  "<description>retry</description></mutation><mutation' > reports/mutations.xml\nexit 3\n")
        lived, failing, unfinished = self.rerun(root, script, subprocess.CalledProcessError, timed=False)
        self.assertIn("A.kt:1  survived: retry", lived.read_text())
        self.assertEqual(failing.read_text(), "One.fail\n")
        self.assertIn("Part 0 of 1 failed.", unfinished.read_text())

    def test_a_failure_before_the_first_change_keeps_tests_already_left_out(self):
        root, _, _ = self.run_part(True)
        script = "echo One.fail > reports/failing-tests.txt\nexit 3\n"
        lived, failing, unfinished = self.rerun(root, script, subprocess.CalledProcessError)
        self.assertEqual(lived.read_text(), "")
        self.assertEqual(failing.read_text(), "One.fail\n")
        self.assertIn("Part 0 of 1 failed. PIT started or reported 0 changes.", unfinished.read_text())

    def test_a_part_at_its_time_limit_is_stopped_and_lists_what_it_got_to(self):
        unfinished = Path(tempfile.mkdtemp()) / "unfinished.txt"
        self.addCleanup(shutil.rmtree, unfinished.parent, ignore_errors=True)
        started = time.monotonic()
        root, status, out = self.run_part(writes_failing=False, prints=self.VERBOSE + "sleep 60\n",
                                          extra=("--stop-after", "0.03", "--unfinished", str(unfinished)))
        self.assertLess(time.monotonic() - started, 30)
        self.assertEqual(status, 0)
        # What it printed still shows in the job's log, and so does why it stopped.
        self.assertIn("detected = SURVIVED", out)
        self.assertIn("Stopping PIT at the part's time limit, 0.03 minutes.", out.splitlines())
        self.assertEqual((root / "lived.txt").read_text().splitlines(), [
            "A.kt:1  no result: changed conditional boundary [class=pkg.A method=read([I)V mutator=org.pitest.Boundary index=5 block=0]",
            "A.kt:2  survived: negated conditional [class=pkg.A method=read([I)V mutator=org.pitest.Negate index=7 block=0]",
        ])
        self.assertIn("1 of 3 changes caught by a test.", out)
        # Stopped before PIT said which tests failed before any change, it names none.
        self.assertEqual((root / "failing.txt").read_text(), "")
        said = unfinished.read_text()
        self.assertIn("Part 0 of 1 stopped at its time limit of 0.03 minutes. PIT started or reported 3 changes", said)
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

    def test_a_byte_pit_prints_that_is_no_utf8_is_shown_replaced(self):
        # A test's own output can hold any byte: the part shows it replaced and goes on.
        _, status, out = self.run_part(writes_failing=True, prints="printf 'caf\\351\\n'\n", extra=("--stop-after", "5"))
        self.assertEqual(status, 0)
        self.assertIn("caf\ufffd", out.splitlines())

    def test_a_broken_run_that_ends_in_time_still_fails(self):
        with self.assertRaises(subprocess.CalledProcessError):
            self.run_part(writes_failing=True, prints="exit 3\n", extra=("--stop-after", "5"))

    def test_a_broken_run_with_no_time_limit_fails(self):
        with self.assertRaises(subprocess.CalledProcessError):
            self.run_part(writes_failing=True, prints="exit 3\n")

    def test_the_job_captures_standard_error_and_runs_the_command_in_its_own_session(self):
        out = io.StringIO()
        command = [sys.executable, "-c", "import os, sys; print(os.getsid(0) == os.getpid(), file=sys.stderr)"]
        with contextlib.redirect_stdout(out):
            self.assertIsNone(mutants_part.run_for(command, 60))
        self.assertEqual(out.getvalue(), "True\n")

    def test_the_time_limit_signals_the_whole_group_even_if_it_exits_during_the_grace_period(self):
        # Advance both timers immediately. The group can be gone by the time the kill reaches it.
        timers, signals, flushed = [], [], []
        out = mock.Mock(wraps=io.StringIO())
        out.flush.side_effect = lambda: flushed.append(out.getvalue())

        def fire(timer):
            timers.append(timer)
            self.assertTrue(timer.daemon)
            timer.function(*timer.args, **timer.kwargs)

        def send(pid, sent):
            self.assertIn("Stopping PIT at the part's time limit", flushed[-1])
            signals.append((pid, sent))
            if sent == signal.SIGKILL:
                raise ProcessLookupError

        with mock.patch.object(mutants_part.subprocess, "Popen") as popen, \
                mock.patch.object(threading.Timer, "start", fire), mock.patch.object(mutants_part.os, "killpg", send), \
                contextlib.redirect_stdout(out):
            process = popen.return_value.__enter__.return_value
            process.pid, process.poll.return_value = 1234, None
            process.stdout = ["last line\n"]
            progress = mutants_part.run_for(["pit"], 120)
        self.assertIsInstance(progress, mutants_part.Progress)
        self.assertEqual([timer.interval for timer in timers], [120, 30])
        self.assertTrue(all(timer.finished.is_set() for timer in timers))
        self.assertEqual(signals, [(1234, signal.SIGTERM), (1234, signal.SIGKILL)])
        self.assertEqual(flushed[-1], "Stopping PIT at the part's time limit, 2 minutes.\nlast line\n")

    def test_a_pit_that_ignores_the_stop_is_killed_and_the_log_says_why_at_once(self):
        # PIT ignores SIGTERM here, so the part waits out the grace and kills it. The log says the part is stopping as
        # it stops, not only when the part ends: a job watched live, or cut off, still shows it.
        root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, root, ignore_errors=True)
        (root / "src").mkdir()
        (root / "src/A.kt").write_text("a1\n")
        (root / "gradle.sh").write_text("trap '' TERM\necho started\nsleep 60\n")
        code = (
            "import sys; from pathlib import Path; import mutants_part as m\n"
            f"root = Path({str(root)!r}); m.GRACE_SECONDS = 2\n"
            "m.SOURCES, m.LINES = root / 'src', root / 'lines.txt'\n"
            "m.REPORT, m.SHAPES, m.FAILING = root / 'mutations.xml', root / 'shapes.tsv', root / 'failing-tests.txt'\n"
            "sys.exit(m.main(['0', '1', '--gradle', f'sh {root}/gradle.sh', '--stop-after', '0.01']))\n"
        )
        started = time.monotonic()
        with subprocess.Popen([sys.executable, "-c", code], cwd=Path(mutants_part.__file__).parent, stdout=subprocess.PIPE,
                              text=True) as part:
            said = {}
            for line in part.stdout:
                said.setdefault(line.strip(), time.monotonic())
            ended = time.monotonic()
        self.assertEqual(part.returncode, 0)
        stopping = said["Stopping PIT at the part's time limit, 0.01 minutes."]
        self.assertLess(stopping, ended - 1, "the stop was said only when the part ended")
        # Killed after the grace, long before PIT's own minute.
        self.assertGreater(ended - stopping, 1.5)
        self.assertLess(ended - started, 30)
        self.assertIn("Part 0 of 1 stopped at its time limit of 0.01 minutes. PIT started or reported 0 changes. "
                      "The list may miss other changes, including ones no test reached.", said)

    def test_a_part_that_breaks_while_pit_runs_leaves_no_timer_to_hold_the_job_open(self):
        # A line PIT prints that the part can't read ends it with an error. A timer still waiting must not keep the job
        # open after that: the one that stops PIT, before the time runs out, and the one that kills it, after.
        def broken(line):
            if line.startswith("unreadable"):
                raise RuntimeError("unreadable line")

        for command, seconds in ((["sh", "-c", "echo unreadable"], 60),
                                 (["sh", "-c", "trap '' TERM; echo started; sleep 0.5; echo unreadable"], 0.05)):
            with self.subTest(command=command[-1]):
                before = set(threading.enumerate())
                with mock.patch.object(mutants_part.Progress, "read", side_effect=broken), \
                        contextlib.redirect_stdout(io.StringIO()), self.assertRaises(RuntimeError):
                    mutants_part.run_for(command, seconds)
                waiting = [thread for thread in set(threading.enumerate()) - before if isinstance(thread, threading.Timer)]
                self.addCleanup(lambda timers=waiting: [timer.cancel() for timer in timers])
                self.assertTrue(waiting)
                self.assertTrue(all(timer.daemon is True for timer in waiting))


class Setup(unittest.TestCase):
    def test_the_failing_tests_are_read_where_the_plugin_writes_them(self):
        plugin = (mutants_part.ROOT / "tools/pitest-changed-lines/src/main/java/com/astrovm/crosstune/pitest/FailingTests.java").read_text()
        name = re.search(r'static final String FILE = "([^"]+)";', plugin).group(1)
        # PIT writes a plugin's file in its report folder, next to mutations.xml.
        self.assertEqual(mutants_part.FAILING, mutants_part.REPORT.parent / name)

    def test_a_part_stopped_at_its_limit_ends_before_its_job_does(self):
        workflow = (mutants_part.ROOT / ".github/workflows/mutants-weekly.yml").read_text()
        job = re.split(r"\n  [a-z]+:\n", workflow.split("\n  part:\n", 1)[1], maxsplit=1)[0]
        limit = int(re.search(r"timeout-minutes: (\d+)", job).group(1))
        stop_after = float(re.search(r"--stop-after (\S+)", job).group(1))
        # The job's own steps before and after PIT took under a minute in run 49118678951: five minutes leaves room
        # for a slow runner.
        self.assertLessEqual(stop_after + mutants_part.GRACE_SECONDS / 60 + 5, limit)

    def test_the_help_says_what_each_option_is_for(self):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), self.assertRaises(SystemExit):
            mutants_part.main(["--help"])
        said = " ".join(out.getvalue().split())
        for option in ("--failing FAILING where to write the tests that failed before any change",
                       "--stop-after MINUTES stop PIT after this long and list what it got to",
                       "--unfinished UNFINISHED where to say if the part timed out or failed (empty when it finished)"):
            self.assertIn(option, said)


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
