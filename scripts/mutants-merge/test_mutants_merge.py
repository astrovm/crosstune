import contextlib
import io
import runpy
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from unittest import mock

import mutants_merge


def change(status, line=3, index=1, method="read"):
    return (
        f"<mutation status='{status}'><sourceFile>Fit.kt</sourceFile><mutatedClass>com.astrovm.crosstune.Fit</mutatedClass>"
        f"<mutatedMethod>{method}</mutatedMethod><methodDescription>()V</methodDescription><lineNumber>{line}</lineNumber>"
        f"<mutator>Negate</mutator><indexes><index>{index}</index></indexes><blocks><block>0</block></blocks>"
        "<description>negated conditional</description></mutation>"
    )


class Merge(unittest.TestCase):
    def merged(self, *statuses):
        """What one change comes to when each job says one of [statuses] of it."""
        reports = [list(ET.fromstring(f"<mutations>{change(status)}</mutations>")) for status in statuses]
        (found,) = mutants_merge.merge(reports)
        return found.get("status")

    def test_a_change_any_job_caught_is_caught(self):
        for others in (["NO_COVERAGE", "NO_COVERAGE"], ["SURVIVED", "NO_COVERAGE"], ["TIMED_OUT", "SURVIVED"]):
            for at in range(3):
                statuses = [*others[:at], "KILLED", *others[at:]]
                self.assertEqual(self.merged(*statuses), "KILLED", statuses)

    def test_a_change_no_job_caught_is_listed_as_the_job_that_says_the_most_has_it(self):
        self.assertEqual(self.merged("NO_COVERAGE", "NO_COVERAGE", "NO_COVERAGE"), "NO_COVERAGE")
        self.assertEqual(self.merged("NO_COVERAGE", "SURVIVED", "NO_COVERAGE"), "SURVIVED")
        for broken in ("TIMED_OUT", "MEMORY_ERROR", "RUN_ERROR"):
            self.assertEqual(self.merged("SURVIVED", broken, "NO_COVERAGE"), broken)

    def test_jobs_that_made_other_changes_cant_be_merged(self):
        first = list(ET.fromstring(f"<mutations>{change('KILLED')}</mutations>"))
        other = list(ET.fromstring(f"<mutations>{change('KILLED', index=2)}</mutations>"))
        with self.assertRaisesRegex(SystemExit, "Job 2 made 1 changes and job 1 made 1, not the same ones"):
            mutants_merge.merge([first, other])


class Main(unittest.TestCase):
    def run_main(self, jobs, count=None):
        """Runs it on [jobs], the files of each by their path."""
        with tempfile.TemporaryDirectory() as root:
            for number, files in enumerate(jobs, 1):
                (Path(root) / f"mutants-report-{number}").mkdir()
                for name, text in files.items():
                    file = Path(root) / f"mutants-report-{number}" / name
                    file.parent.mkdir(parents=True, exist_ok=True)
                    file.write_text(text)
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                status = mutants_merge.main([root, str(len(jobs) if count is None else count)])
        self.assertEqual(status, 0)
        return out.getvalue()

    def job(self, *changes, shapes=None):
        files = {"tally.txt": "PIT's log\n", "pitest/debug/mutations.xml": f"<mutations>{''.join(changes)}</mutations>"}
        return files if shapes is None else {**files, "mutants/shapes.tsv": shapes}

    def test_what_lived_in_every_job_is_listed_by_line_then_the_tally(self):
        out = self.run_main([
            self.job(change("SURVIVED", line=9, index=1), change("KILLED", line=5, index=2), change("NO_COVERAGE", line=2, index=3)),
            self.job(change("NO_COVERAGE", line=9, index=1), change("NO_COVERAGE", line=5, index=2), change("NO_COVERAGE", line=2, index=3)),
        ])
        rows = out.splitlines()
        self.assertEqual([row.split(": ")[0] for row in rows[:2]], ["Fit.kt:2  no coverage", "Fit.kt:9  survived"])
        self.assertEqual(rows[2:], ["1 of 3 changes caught by a test."])

    def test_a_compose_shape_is_named_as_in_one_run(self):
        shapes = "com.astrovm.crosstune.Fit\tread\t()V\tNegate\t1\tREMEMBER\tsong\n"
        for jobs in ([self.job(change("SURVIVED"), shapes=shapes), self.job(change("NO_COVERAGE"))], [self.job(change("SURVIVED"), shapes=shapes)]):
            self.assertIn("(Compose remember keys song: change one key alone", self.run_main(jobs))
        self.assertNotIn("Compose", self.run_main([self.job(change("SURVIVED"))]))

    def test_a_pull_request_with_no_lines_of_code_says_so(self):
        nothing = {"tally.txt": "No lines of code changed in the app.\n"}
        self.assertEqual(self.run_main([nothing, nothing]), "No lines of code changed in the app.\n")

    def test_the_command_line_names_the_folder(self):
        with tempfile.TemporaryDirectory() as root:
            (Path(root) / "mutants-report-1").mkdir()
            (Path(root) / "mutants-report-1/tally.txt").write_text(f"{mutants_merge.NOTHING}\n")
            out = io.StringIO()
            with mock.patch.object(sys, "argv", ["mutants_merge.py", root, "1"]), contextlib.redirect_stdout(out), self.assertRaises(SystemExit) as done:
                runpy.run_path(mutants_merge.__file__, run_name="__main__")
        self.assertEqual((done.exception.code, out.getvalue()), (0, f"{mutants_merge.NOTHING}\n"))

    def test_its_help_says_what_it_takes(self):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), self.assertRaises(SystemExit):
            mutants_merge.main(["--help"])
        lines = [line.strip() for line in out.getvalue().splitlines()]
        self.assertIn("One tally of a pull request's changes from CI's jobs of the Mutants workflow.", lines)
        self.assertIn("results     a folder with one for each job", lines)
        self.assertIn("count       how many jobs there were", lines)

    def test_a_job_whose_results_are_lost_stops_it(self):
        caught = self.job(change("KILLED"))
        with self.assertRaisesRegex(SystemExit, r"Expected the results of 3 jobs, found 2: mutants-report-1, mutants-report-2\."):
            self.run_main([caught, caught], count=3)
        with self.assertRaisesRegex(SystemExit, r"mutants-report-2 has 0 files called mutations\.xml, expected 1\."):
            self.run_main([caught, {"tally.txt": "PIT's log\n"}])
        with self.assertRaisesRegex(SystemExit, r"mutants-report-1 has 0 files called tally\.txt, expected 1\."):
            self.run_main([{"other.txt": ""}])


if __name__ == "__main__":
    unittest.main()
