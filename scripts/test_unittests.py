"""unittests.py on made-up folders of tests, one that passes and one that fails."""
import io
import os
import re
import runpy
import subprocess
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import unittests


class UnittestsTest(unittest.TestCase):
    def test_every_folder_with_a_test_is_run(self):
        found = unittests.folders()
        tests = {path.parent.relative_to(unittests.ROOT) for path in (unittests.ROOT / "scripts").rglob("test_*.py")}
        self.assertEqual(sorted(tests), found)
        self.assertIn(Path("scripts"), found)
        self.assertIn(Path("scripts/lib"), found)

    def test_a_folder_is_named_by_its_path_or_by_its_name_under_scripts(self):
        matchcheck = unittests.ROOT / "scripts" / "matchcheck"
        self.assertEqual(matchcheck, unittests.named_folder("matchcheck"))
        self.assertEqual(matchcheck, unittests.named_folder(str(matchcheck)))
        with tempfile.TemporaryDirectory() as temporary:
            # A path that is a folder wins over a folder of the same name under scripts/.
            own = Path(temporary, "matchcheck")
            own.mkdir()
            here = Path.cwd()
            os.chdir(temporary)
            try:
                self.assertEqual(own.resolve(), unittests.named_folder("matchcheck"))
            finally:
                os.chdir(here)
        # A name that is neither stays the path it says, so the run names it as failed.
        self.assertEqual(Path("no-such-folder").resolve(), unittests.named_folder("no-such-folder"))

    def made_up(self, **folders):
        """A folder of tests for each of [folders], with its test's lines."""
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        made = []
        for name, lines in folders.items():
            folder = Path(temporary.name).resolve() / name
            folder.mkdir()
            body = "".join(f"        {line}\n" for line in lines)
            (folder / "test_one.py").write_text(f"import unittest\n\nclass T(unittest.TestCase):\n    def test(self):\n{body}")
            made.append(folder)
        return made

    def run_main(self, *folders):
        """Its exit code, what it printed and its errors, for [folders]."""
        with redirect_stdout(io.StringIO()) as output, redirect_stderr(io.StringIO()) as errors:
            code = unittests.main([str(folder) for folder in folders])
        return code, output.getvalue(), errors.getvalue()

    def test_every_folder_runs_and_the_failed_ones_are_named(self):
        # Each folder's own module of the same name, which a shared process would mix up.
        check = ["import same", "self.assertEqual(1, same.ANSWER)"]
        passing, failing, worse = self.made_up(passing=check, failing=check, worse=check)
        (passing / "same.py").write_text("ANSWER = 1\n")
        (failing / "same.py").write_text("ANSWER = 2\n")
        (worse / "same.py").write_text("ANSWER = 3\n")
        code, output, errors = self.run_main(worse, failing, passing)
        self.assertEqual(1, code)
        self.assertEqual(f"Failed: {failing}, {worse}\n", errors)
        self.assertIn("AssertionError: 1 != 2", output)
        self.assertEqual((0, ""), self.run_main(passing)[::2])
        self.assertEqual((1, "Failed: /no/such/folder\n"), self.run_main("/no/such/folder")[::2])

    def test_folders_run_at_once_and_each_ones_output_comes_whole(self):
        # Each waits for the other to have started, so one after the other neither would pass.
        def waits(own, other):
            return [
                "import pathlib, time",
                "here = pathlib.Path(__file__).parent.parent",
                f"print('{own} starts', flush=True)",
                f"(here / '{own}.started').touch()",
                "end = time.monotonic() + 20",
                f"while not (here / '{other}.started').exists():",
                "    self.assertLess(time.monotonic(), end)",
                "    time.sleep(0.01)",
                f"print('{own} ends', flush=True)",
            ]

        with mock.patch.object(unittests, "AT_ONCE", 2):
            code, output, errors = self.run_main(*self.made_up(a=waits("a", "b"), b=waits("b", "a")))
        self.assertEqual((0, ""), (code, errors))
        # One that hangs is named before it prints anything.
        self.assertRegex(output, r"^-- .*/[ab] starts\n-- .*/[ab] starts\n== ")
        for own in "ab":
            self.assertRegex(output, rf"(?m)^== .*/{own}, \d+ s\n{own} starts\n{own} ends\n\.\n-+\nRan 1 test")

    def test_the_biggest_folder_starts_first(self):
        # Neither as given nor by name.
        small, big, middle = self.made_up(a=["pass"], b=["pass"] * 100, c=["pass"] * 50)
        with mock.patch.object(unittests, "AT_ONCE", 1):
            _, output, _ = self.run_main(small, big, middle)
        self.assertEqual([str(big), str(middle), str(small)], re.findall(r"(?m)^== (.*), \d+ s$", output))

    def test_as_many_run_as_there_are_cpus_and_four_at_most(self):
        for cpus, at_once in ((None, 1), (1, 1), (3, 3), (4, 4), (12, 4)):
            with mock.patch.object(os, "cpu_count", return_value=cpus):
                self.assertEqual(at_once, runpy.run_path(unittests.__file__)["AT_ONCE"], cpus)

    def test_a_folders_parts_run_each_of_its_tests_once(self):
        (folder,) = self.made_up(long=["pass"])
        names = [f"test_{number}" for number in range(7)]
        methods = "".join(f"    def {name}(self):\n        print('ran {name}')\n" for name in names)
        for file in ("test_one.py", "test_two.py"):
            (folder / file).write_text(f"import unittest\n\nclass T(unittest.TestCase):\n{methods}")
        with mock.patch.dict(unittests.PARTS, {folder: 3}):
            code, output, errors = self.run_main(folder)
            self.assertEqual((0, ""), (code, errors))
            self.assertEqual(sorted(names * 2), sorted(re.findall(r"ran (\w+)", output)))
            self.assertEqual(["4", "5", "5"], sorted(re.findall(r"Ran (\d) tests", output)))
            # One failure fails the folder, which is named once however many of its parts fail.
            (folder / "test_two.py").write_text(f"import unittest\n\nclass T(unittest.TestCase):\n{methods.replace('print', 'self.fail')}")
            self.assertEqual((1, f"Failed: {folder}\n"), self.run_main(folder)[::2])

    def test_a_part_with_no_test_or_a_broken_file_fails(self):
        (folder,) = self.made_up(long=["pass"])
        run = [sys.executable, unittests.__file__, "--part"]
        codes = [subprocess.run([*run, number, "2", str(folder)], capture_output=True, check=False).returncode for number in "01"]
        self.assertEqual([0, 1], codes)
        (folder / "test_one.py").write_text("import no_such_module\n")
        self.assertEqual(1, subprocess.run([*run, "0", "1", str(folder)], capture_output=True, check=False).returncode)

    def test_the_folders_that_run_in_parts_are_there(self):
        for folder, count in unittests.PARTS.items():
            self.assertIn(folder.relative_to(unittests.ROOT), unittests.folders())
            self.assertEqual(count, len(unittests.commands(folder.relative_to(unittests.ROOT))))


if __name__ == "__main__":
    unittest.main()
