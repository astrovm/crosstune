import contextlib
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import coverage


def lines(*counts):
    """The lines of a file as xccov says them, None for one that can't run."""
    return [
        {"line": at, "isExecutable": count is not None, "executionCount": count or 0} for at, count in enumerate(counts, 1)
    ]


class CoverageTest(unittest.TestCase):
    def said(self, *reports, absent=()):
        """What it says of an app with the files of the reports, and those `absent` from them."""
        with tempfile.TemporaryDirectory() as folder:
            app = Path(folder, "app")
            reported = [path.partition(coverage.APP)[2] for report in reports for path in report if coverage.APP in path]
            for name in [*coverage.ONLY_IOS, *absent, *reported]:
                file = app / name
                file.parent.mkdir(parents=True, exist_ok=True)
                file.touch()
            paths = []
            for at, report in enumerate(reports):
                paths.append(str(Path(folder, f"{at}.json")))
                exempt = {f"/a/apps/ios/{name}": lines(0) for name in coverage.ONLY_IOS}
                Path(paths[-1]).write_text(json.dumps({**exempt, **report}))
            said = io.StringIO()
            with contextlib.redirect_stdout(said), mock.patch.object(coverage, "ROOT", app):
                code = coverage.main(paths)
        self.in_all = next(line for line in said.getvalue().split("\n") if line.startswith("In all"))
        return code, [line for line in said.getvalue().split("\n") if line and "only compiled" not in line]

    def test_a_line_no_test_ran_is_named(self):
        code, said = self.said({"/a/apps/ios/App/A.swift": lines(None, 1, 0)})
        self.assertEqual(1, code)
        self.assertEqual(["App/A.swift: 1 of 2 lines", "::error file=apps/ios/App/A.swift,line=3::No test runs line 3 of App/A.swift"], said)

    def test_a_line_counts_wherever_it_ran(self):
        name = "/a/apps/ios/Shared/A.swift"
        self.assertEqual((0, ["Shared/A.swift: 2 of 2 lines"]), self.said({name: lines(1, 0)}, {name: lines(0, 1)}))

    def test_all_the_files_are_counted_together(self):
        self.said({"/a/apps/ios/App/A.swift": lines(1, 1, 0), "/a/apps/ios/Share/B.swift": lines(None, 5)})
        left_out = len(coverage.ONLY_IOS)
        self.assertEqual(f"In all: 3 of 4 lines, and 0 of {left_out} lines of the files only compiled", self.in_all)

    def test_what_a_view_starts_with_is_never_counted(self):
        with tempfile.TemporaryDirectory() as folder:
            view = Path(folder, "apps/ios/App/View.swift")
            view.parent.mkdir(parents=True)
            view.write_text(
                "  @State private var isWide = false\n  @State private var held = Held()\n  @ScaledMetric private var tile = 150.0\n"
                "  @State private var made = make { 1 }\n  private var own = 1\n"
            )
            code, said = self.said({str(view): lines(0, 0, 0, 0, 0)})
        self.assertEqual(1, code)
        self.assertEqual("App/View.swift: 0 of 2 lines", said[0])
        self.assertEqual([4, 5], [int(line.split("line=")[1].split("::")[0]) for line in said[1:]])

    def test_only_the_apps_own_files_are_read(self):
        others = ["/a/apps/ios/Tests/T.swift", "/a/apps/ios/App/Pretend/P.swift", "/a/bridge/target/ios/swift/b.swift", "/App/A.swift"]
        self.assertEqual((0, []), self.said({name: lines(0) for name in others}))

    def test_a_file_that_is_not_reported_is_named(self):
        report = {"/a/apps/ios/App/A.swift": lines(1)}
        others = ["App/Pretend/P.swift", "Tests/T.swift", "App/notes.txt"]
        self.assertEqual(0, self.said(report, absent=others)[0])
        for name in ["App/Screens/New.swift", "Share/New.swift", "Shared/New.swift"]:
            code, said = self.said(report, absent=[*others, name])
            self.assertEqual(1, code)
            self.assertEqual([f"::error::{name} has no line in the reports: test it, or name it in NO_LINES"], said[1:])

    def test_a_file_reported_with_no_line_is_named(self):
        name = "App/Types.swift"
        code, said = self.said({f"/a/apps/ios/{name}": lines(None)})
        self.assertEqual((1, f"::error::{name} has no line in the reports: test it, or name it in NO_LINES"), (code, said[-1]))

    def test_a_file_with_nothing_to_run_can_be_left_out(self):
        name = "App/Types.swift"
        with mock.patch.object(coverage, "NO_LINES", {name}):
            self.assertEqual((0, []), self.said({}, absent=[name]))
            self.assertEqual(0, self.said({f"/a/apps/ios/{name}": lines(None)})[0])
            code, said = self.said({f"/a/apps/ios/{name}": lines(1)})
        self.assertEqual((1, [f"{name}: 1 of 1 lines", f"::error::{name} has lines that run, so it can leave NO_LINES"]), (code, said))

    def test_a_file_left_out_that_is_gone_is_named(self):
        for of in ["ONLY_IOS", "NO_LINES"]:
            with tempfile.TemporaryDirectory() as folder, mock.patch.object(coverage, "ROOT", Path(folder)):
                with mock.patch.object(coverage, "ONLY_IOS", set()), mock.patch.object(coverage, of, {"App/Gone.swift"}):
                    path = Path(folder, "none.json")
                    path.write_text("{}")
                    told = io.StringIO()
                    with contextlib.redirect_stdout(told):
                        code = coverage.main([str(path)])
                    said = told.getvalue().split("\n")[1:-1]
            self.assertEqual((1, ["::error::App/Gone.swift isn't in the app, so it can leave ONLY_IOS or NO_LINES"]), (code, said))

    def test_the_apps_own_files_are_found(self):
        app = coverage.of_the_app()
        self.assertLessEqual(coverage.ONLY_IOS | coverage.NO_LINES | {"App/CrosstuneMain.swift", "Shared/OpenLink.swift"}, app)
        self.assertFalse([name for name in app if "Pretend" in name or "Tests" in name])


if __name__ == "__main__":
    unittest.main()
