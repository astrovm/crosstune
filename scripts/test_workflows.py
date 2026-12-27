"""Checks on the GitHub workflows that actionlint doesn't make.

Each checkout leaves the job's token out of .git/config, so the code and pages a job runs or opens can't
read it there. Only a job that pushes with git keeps it, and it's named below with what it pushes.

Each script's tests run in a workflow, so a script that makes what the app's tests read is held to its own. CI runs
every folder's with scripts/unittests.py.

CI / Required waits on every other job in ci.yml, so a job added there can't fail and still let a pull request merge.

CodeQL scans a pull request in every language or in none, by the files it changed, so the step that decides is run
here on some.
"""

import fnmatch
import json
import os
import re
import subprocess
import sys
import tempfile
import textwrap
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import unittests

ROOT = Path(__file__).resolve().parent.parent
WORKFLOWS = ROOT / ".github" / "workflows"

# (file, job): what it pushes with git.
KEEPS_TOKEN = {
    ("jmdict.yml", "propose"): "the branch of the pull request it proposes",
    ("extension-release.yml", "release"): "the release's tag",
}

JOB = re.compile(r"^  ([A-Za-z0-9_-]+):\s*$")
# A checkout, as a step's first key ("- uses: …") or after its name ("- name: …", then "uses: …").
CHECKOUT = re.compile(r"^(\s*)(- )?uses: actions/checkout@")
STEP = re.compile(r"^(\s*)- ")


def checkouts_with_token(text):
    """The (job, line) of each checkout in a workflow's text that keeps the token."""
    found = []
    job = None
    in_jobs = False
    lines = text.split("\n")
    for number, line in enumerate(lines, 1):
        if line.startswith("jobs:"):
            in_jobs = True
            continue
        if not line.startswith(" ") and line.strip():
            in_jobs = False
        name = JOB.match(line)
        if in_jobs and name:
            job = name.group(1)
        checkout = CHECKOUT.match(line)
        if not checkout:
            continue
        # The step's own keys sit two past its dash, before and after the checkout's line.
        inside = len(checkout.group(1)) + (2 if checkout.group(2) else 0)
        start = number - 1
        while not checkout.group(2) and start > 0:
            step = STEP.match(lines[start])
            if step and len(step.group(1)) + 2 == inside:
                break
            start -= 1
        block = [lines[start].strip().removeprefix("- ")]
        for after in lines[start + 1:]:
            if after.strip() and len(after) - len(after.lstrip()) < inside:
                break
            block.append(after.strip())
        if "persist-credentials: false" not in block:
            found.append((job, number))
    return found


def unrun(tests, workflows, every=()):
    """Each of [tests], paths from the repo's root, that no `unittest` line in [workflows]' text runs, alone or by
    `discover -s` of its folder, and that isn't in one of the folders [every] when a line runs unittests.py alone."""
    run = set(re.findall(r"python3 -m unittest (\S+\.py)", workflows))
    folders = set(re.findall(r"python3 -m unittest discover -s (\S+) -p \"test_\*\.py\"", workflows))
    if re.search(r"^\s*python3 scripts/unittests\.py\s*$", workflows, re.MULTILINE):
        folders |= set(every)
    return [test for test in tests if test not in run and test.rsplit("/", 1)[0] not in folders]


def unrequired(text, required="required-ci"):
    """Each job in a workflow's text that the [required] job doesn't list in its `needs`."""
    jobs, needs, job, in_jobs, in_needs = [], [], None, False, False
    for line in text.split("\n"):
        if line.startswith("jobs:"):
            in_jobs = True
            continue
        if not line.startswith(" ") and line.strip():
            in_jobs = False
        name = JOB.match(line)
        if in_jobs and name:
            job = name.group(1)
            jobs.append(job)
            in_needs = False
            continue
        if job != required:
            continue
        if line.strip() == "needs:":
            in_needs = True
        elif in_needs and line.strip().startswith("- "):
            needs.append(line.strip()[2:].strip())
        elif in_needs and line.strip():
            in_needs = False
    return [found for found in jobs if found != required and found not in needs]


class WorkflowsTest(unittest.TestCase):
    def test_each_scripts_tests_run_in_a_workflow(self):
        tests = sorted(str(path.relative_to(ROOT)) for path in (ROOT / "scripts").rglob("test_*.py"))
        every = [str(folder) for folder in unittests.folders()]
        self.assertEqual([], unrun(tests, "\n".join(path.read_text(encoding="utf-8") for path in WORKFLOWS.glob("*.yml")), every))

    def test_ci_runs_every_folders_tests(self):
        self.assertRegex((WORKFLOWS / "ci.yml").read_text(encoding="utf-8"), r"(?m)^ +python3 scripts/unittests\.py$")

    def test_a_test_runs_alone_or_with_its_folder(self):
        text = 'python3 -m unittest discover -s scripts/a -p "test_*.py"\npython3 -m unittest scripts/test_b.py\n'
        tests = ["scripts/a/test_x.py", "scripts/test_b.py", "scripts/c/test_y.py", "scripts/a/d/test_z.py"]
        self.assertEqual(["scripts/c/test_y.py", "scripts/a/d/test_z.py"], unrun(tests, text))

    def test_the_runner_alone_runs_the_folders_it_finds(self):
        tests = ["scripts/a/test_x.py", "scripts/c/test_y.py"]
        self.assertEqual([], unrun(tests, "          python3 scripts/unittests.py\n", ["scripts/a", "scripts/c"]))
        # Named folders aren't read for what they run, so they count for none.
        self.assertEqual(tests, unrun(tests, "python3 scripts/unittests.py scripts/a\n", ["scripts/a", "scripts/c"]))

    def test_ci_required_waits_on_every_job(self):
        self.assertEqual([], unrequired((WORKFLOWS / "ci.yml").read_text(encoding="utf-8")))

    def test_a_job_the_required_job_doesnt_need_is_named(self):
        lines = [
            "jobs:",
            "  a:",
            "    steps: []",
            "  b:",
            "    needs: a",
            "  c:",
            "    needs:",
            "      - a",
            "  required-ci:",
            "    needs:",
            "      - a",
            "      - c",
            "    steps:",
            "      - run: true",
        ]
        text = "\n".join(lines)
        self.assertEqual(["b"], unrequired(text))

    def test_only_a_job_that_pushes_keeps_its_token(self):
        kept = [
            f"{path.name}:{line} {job}"
            for path in sorted(WORKFLOWS.glob("*.yml"))
            for job, line in checkouts_with_token(path.read_text(encoding="utf-8"))
            if (path.name, job) not in KEEPS_TOKEN
        ]
        self.assertEqual([], kept)

    def test_each_job_named_here_still_keeps_it(self):
        for (name, job), pushes in KEEPS_TOKEN.items():
            with self.subTest(name=name):
                self.assertIn(job, [kept for kept, _ in checkouts_with_token((WORKFLOWS / name).read_text(encoding="utf-8"))], pushes)

    def test_a_checkout_is_read_with_what_it_is_given(self):
        lines = [
            "on:",
            "  push:",
            "jobs:",
            "  plain:",
            "    steps:",
            "      - uses: actions/checkout@abc # v1",
            "      - run: echo persist-credentials: false",
            "  given:",
            "    steps:",
            "      - uses: actions/checkout@abc # v1",
            "        with:",
            "          fetch-depth: 0",
            "          persist-credentials: false",
            "      - run: true",
            "  other:",
            "    steps:",
            "      - uses: actions/checkout@abc # v1",
            "        with:",
            "          persist-credentials: true",
            "  named:",
            "    steps:",
            "      - name: Check out",
            "        uses: actions/checkout@abc # v1",
            "      - name: Check out without the token",
            "        with:",
            "          persist-credentials: false",
            "        uses: actions/checkout@abc # v1",
            "      - run: true",
        ]
        text = "\n".join(lines)
        self.assertEqual([("plain", 6), ("other", 17), ("named", 23)], checkouts_with_token(text))


class DependencyCacheTest(unittest.TestCase):
    def test_the_key_changes_with_the_workflows_that_save_the_cache_and_no_others(self):
        # What a workflow saves depends on the tasks it runs first. One that only restores changes nothing in it.
        action = (ROOT / ".github" / "actions" / "jdk" / "action.yml").read_text(encoding="utf-8")
        key = re.search(r"^ +key: gradle-.*dependencies-v.*hashFiles\((.*?)\)", action, re.MULTILINE).group(1)
        patterns = re.findall(r"'([^']+)'", key)
        workflows = sorted(WORKFLOWS.glob("*.yml"))
        hashed = [path.name for path in workflows if any(fnmatch.fnmatchcase(f".github/workflows/{path.name}", pattern) for pattern in patterns)]
        savers = [path.name for path in workflows if re.search(r"outputs\.dependencies-key|caches/modules-2", path.read_text(encoding="utf-8"))]
        self.assertEqual(savers, hashed)


class CiTest(unittest.TestCase):
    ci = (WORKFLOWS / "ci.yml").read_text(encoding="utf-8")

    def test_main_downloads_what_each_task_of_a_release_needs(self):
        # A release builds from the dependencies main saves. What a task needs is downloaded as it runs.
        def tasks(text):
            return set(re.findall(r"(?<=\s):[\w-]+:\w+", text))

        build = self.ci.split("\n  build:\n", 1)[1].split("\n  required-ci:\n", 1)[0]
        release = tasks((WORKFLOWS / "release.yml").read_text(encoding="utf-8"))
        self.assertIn(":app:bundleRelease", release)
        # The first needs nothing. The second would fail for the coverage of one test class, and needs what the report does.
        self.assertEqual({":app:checkTestForks", ":app:koverVerifyDebug"}, release - tasks(build))
        self.assertIn(":app:koverXmlReportDebug", tasks(build))

    def test_the_test_classes_ci_names_are_there(self):
        # Those of main's own steps run in no pull request, so a class renamed would only fail there.
        named = re.findall(r"--tests com\.astrovm\.crosstune\.(\w+)", self.ci)
        self.assertIn("HexTest", named)
        tests = ROOT / "app/src/test/java/com/astrovm/crosstune"
        self.assertEqual([], [name for name in named if not (tests / f"{name}.kt").is_file()])

    def picked(self, *files, moved=None):
        """What the changes job says to run for a pull request that changed [files], or for main with none given. [moved]
        says where the ones that moved were."""
        step = self.ci.split("      - id: filter\n", 1)[1].split("\n\n", 1)[0]
        script = textwrap.dedent(step.split("        run: |\n", 1)[1])
        with tempfile.TemporaryDirectory() as temporary:
            gh = Path(temporary, "gh")
            # What gh does with -q, which is the last it's given.
            gh.write_text('#!/bin/sh\nfor last; do :; done\nprintf "%s" "$FILES" | jq -r "$last"\n', encoding="utf-8")
            gh.chmod(0o755)
            output = Path(temporary, "output")
            listed = [{"filename": file, **({"previous_filename": moved[file]} if file in (moved or {}) else {})} for file in files]
            env = {"PATH": f"{temporary}:{os.environ['PATH']}", "FILES": json.dumps(listed), "PR": "7" if files else "",
                   "EVENT": "pull_request" if files else "push", "MATCHER": "", "GITHUB_REPOSITORY": "o/r", "GITHUB_OUTPUT": str(output)}
            subprocess.run(["bash", "-eo", "pipefail", "-c", script], env=env, check=True, stdout=subprocess.DEVNULL)
            picked = dict(line.split("=") for line in output.read_text(encoding="utf-8").splitlines())
        self.assertEqual({"app", "extension", "matcher", "play"}, set(picked))
        return {name for name, runs in picked.items() if runs == "true"}

    def test_the_google_play_tests_run_when_what_they_read_changes(self):
        self.assertEqual({"app", "extension", "play"}, self.picked())
        for file in (".github/play/play.sh", ".github/play/test/fake_play.rb", ".github/play/Gemfile.lock", ".github/workflows/ci.yml"):
            self.assertIn("play", self.picked("README.md", file), file)
        for file in ("docs/index.html", "app/build.gradle.kts", ".github/workflows/release.yml", ".github/player.md", "site/.github/play/a", ".github/workflows/ci.yml.md"):
            self.assertNotIn("play", self.picked(file), file)
        self.assertEqual(set(), self.picked("docs/index.html", "site/a.html", "report/worker.mjs"))

    def test_a_file_that_moved_counts_where_it_was(self):
        self.assertEqual({"play", "app"}, self.picked("docs/guard.rb", moved={"docs/guard.rb": ".github/play/guard.rb"}))
        self.assertEqual({"app"}, self.picked("docs/A.kt", "docs/b.md", moved={"docs/A.kt": "app/src/main/A.kt"}))
        self.assertEqual(set(), self.picked("docs/new.md", moved={"docs/new.md": "docs/old.md"}))

    def test_the_other_apps_and_their_core_leave_this_app_alone(self):
        others = ("apps/desktop/src/app.rs", "apps/ios/project.yml", "scripts/ios/texts.py", "bridge/src/lib.rs",
                  ".github/workflows/apps.yml", ".github/workflows/desktop-packages.yml", ".github/actions/desktop-headers/action.yml")
        self.assertEqual(set(), self.picked(*others))
        # The extension runs the core.
        self.assertEqual({"extension"}, self.picked("core/Cargo.lock", "core/src/names.rs", "core/data/languages.txt"))
        # Both are held to the same answers.
        self.assertEqual({"app", "extension"}, self.picked("core/tests/answers/links.tsv.gz"))
        # Nothing the app's tests name in the core's folders is left out.
        read = set()
        for test in (ROOT / "app/src/test/java/com/astrovm/crosstune").glob("*.kt"):
            read.update(re.findall(r'File\("\.\./((?:core|apps|bridge)/[^"]*)', test.read_text(encoding="utf-8")))
        self.assertGreater(len(read), 1)
        for file in read:
            self.assertIn("app", self.picked(file), file)

    def test_the_play_job_reads_only_what_its_filter_names(self):
        play = self.ci.split("\n  play:\n", 1)[1].split("\n  extension:\n", 1)[0]
        self.assertIn("    if: needs.changes.outputs.play == 'true'\n", play)
        self.assertIn("          sparse-checkout: .github/play\n", play)


class ReleaseTest(unittest.TestCase):
    """The apps' own releases, which only go out when no one released their version yet."""

    def asked(self, name, answer):
        """What [name]'s step says of its version, and to the steps after it, when git ends with [answer]."""
        step = (WORKFLOWS / name).read_text(encoding="utf-8").split("      - name: Is this version new?\n", 1)[1].split("\n\n", 1)[0]
        script = textwrap.dedent(step.split("        run: |\n", 1)[1])
        with tempfile.TemporaryDirectory() as directory:
            for tool, does in (("git", f'echo "$@" >> "$ASKED"; exit {answer}'), ("node", "echo 1.2.3"), ("python3", "echo 1.2.3")):
                (Path(directory) / tool).write_text(f"#!/bin/sh\n{does}\n")
                (Path(directory) / tool).chmod(0o755)
            output, asked = Path(directory) / "output", Path(directory) / "asked"
            env = {**os.environ, "PATH": f"{directory}:{os.environ['PATH']}", "GITHUB_OUTPUT": str(output), "ASKED": str(asked)}
            ran = subprocess.run(["bash", "-eo", "pipefail", "-c", script], env=env, capture_output=True, text=True, check=False)
            return ran.returncode, output.read_text().split() if output.exists() else [], asked.read_text().split()[-1]

    def test_a_version_goes_out_once_and_only_when_git_can_tell(self):
        # git says 0 for a tag that's there, 2 for none, and anything else when it couldn't ask.
        for answer, desktop, extension in (
            (0, (1, []), (0, ["version=1.2.3", "new=false"])),
            (2, (0, ["version=1.2.3"]), (0, ["version=1.2.3", "new=true"])),
            (128, (1, []), (1, ["version=1.2.3"])),
        ):
            with self.subTest(answer=answer):
                self.assertEqual(self.asked("desktop-release.yml", answer), (*desktop, "refs/tags/desktop-1.2.3"))
                self.assertEqual(self.asked("extension-release.yml", answer), (*extension, "refs/tags/extension-1.2.3"))

    def test_only_the_android_app_is_ever_the_latest_release(self):
        # The app's update check and the site's download button take the latest one.
        text = (WORKFLOWS / "desktop-release.yml").read_text(encoding="utf-8")
        created = re.findall(r"gh release create (?:.*\\\n)*.*", text)
        self.assertEqual(len(created), 1)
        self.assertIn("--latest=false", created[0])


LANGUAGES = ["actions", "c-cpp", "java-kotlin", "javascript-typescript", "python"]


class CodeqlTest(unittest.TestCase):
    def picked(self, *files):
        """The languages codeql.yml's plan job picks when a pull request changed [files], or for main with none given."""
        workflow = (WORKFLOWS / "codeql.yml").read_text(encoding="utf-8")
        step = workflow.split("        id: plan\n", 1)[1].split("\n\n", 1)[0]
        patterns = textwrap.dedent(step.split("          LANGUAGES: |\n", 1)[1].split("        run: |\n", 1)[0])
        script = textwrap.dedent(step.split("        run: |\n", 1)[1])
        with tempfile.TemporaryDirectory() as directory:
            gh = Path(directory) / "gh"
            gh.write_text('#!/bin/sh\nprintf "%s\\n" "$FILES"\n')
            gh.chmod(0o755)
            output = Path(directory) / "output"
            env = {**os.environ, "PATH": f"{directory}:{os.environ['PATH']}", "PR": "1" if files else "", "FILES": "\n".join(files),
                   "LANGUAGES": patterns, "GITHUB_REPOSITORY": "o/r", "GITHUB_OUTPUT": str(output)}
            subprocess.run(["bash", "-eo", "pipefail", "-c", script], check=True, env=env, stdout=subprocess.DEVNULL)
            return json.loads(output.read_text().removeprefix("languages="))

    def test_a_pull_request_that_changes_code_is_scanned_in_every_language(self):
        # GitHub compares it with main only when it has results for all the languages main has.
        for file in (
            "app/src/main/java/com/astrovm/crosstune/Lyrics.kt",
            "app/src/main/AndroidManifest.xml",
            "app/src/debug/res/xml/network_security_config.xml",
            "app/src/debug/java/com/astrovm/crosstune/Debug.kt",
            "newmodule/src/main/kotlin/com/astrovm/crosstune/New.kt",
            "baselineprofile/src/main/java/com/astrovm/crosstune/baselineprofile/StartupBenchmark.kt",
            "tools/work-count/src/main/java/com/astrovm/crosstune/workcount/Work.java",
            "build.gradle.kts",
            "gradle/wrapper/gradle-wrapper.properties",
            ".github/actions/jdk/action.yml",
            ".github/workflows/ci.yml",
            "app/src/main/cpp/CMakeLists.txt",
            "scripts/syncreplay/heard.cpp",
            "extension/src/popup.ts",
            "docs/es/index.html",
            "scripts/mutants.py",
            "scripts/test-shards/shards.py",
            ".github/workflows/codeql.yml",
        ):
            with self.subTest(file=file):
                self.assertEqual(self.picked(file), LANGUAGES)
        self.assertEqual(self.picked("README.md", "scripts/test_mutants.py", "scripts/mutants.py", "report/worker.js"), LANGUAGES)

    def test_a_pull_request_that_changes_no_code_is_not_scanned(self):
        # Tests, which a pull request's scan leaves out, and what no language reads.
        for file in (
            "app/src/test/java/com/astrovm/crosstune/LyricsTest.kt",
            "app/src/sharedTest/kotlin/com/astrovm/crosstune/Shared.kt",
            "tools/work-count/src/test/java/com/astrovm/crosstune/workcount/AgentTest.java",
            "extension/test/panel.test.ts",
            "report/worker.test.mjs",
            "scripts/test-site-media.cjs",
            "scripts/test_mutants.py",
            "scripts/test-shards/test_shards.py",
            "README.md",
            "third_party/projectm",
        ):
            with self.subTest(file=file):
                self.assertEqual(self.picked(file), [])
        self.assertEqual(self.picked("README.md", "scripts/test_mutants.py", "report/worker.test.mjs"), [])

    def test_main_is_scanned_in_full(self):
        self.assertEqual(self.picked(), LANGUAGES)

    def test_a_pull_requests_scan_leaves_out_the_files_that_call_for_none(self):
        workflow = (WORKFLOWS / "codeql.yml").read_text(encoding="utf-8")
        ignored = json.loads(re.search(r"paths-ignore: (\[.*?\])", workflow).group(1))
        # CodeQL's ** stands for any folders, none too, or for all of one's files; its * for part of a name. A pattern
        # that matches a folder matches all that's in it.
        patterns = [re.compile(re.escape(one).replace(r"\*\*/", "(?:.*/)?").replace(r"\*\*", ".*").replace(r"\*", "[^/]*") + "(?:/.*)?") for one in ignored]
        tracked = subprocess.run(["git", "ls-files"], cwd=ROOT, check=True, capture_output=True, text=True).stdout.splitlines()
        code = [file for file in tracked if re.search(r"\.(py|[cm]?[jt]s|[jt]sx|html)$", file)]
        left_out = {file for file in code if any(pattern.fullmatch(file) for pattern in patterns)}
        self.assertGreater(len(left_out), 75)
        self.assertEqual([], self.picked(*sorted(left_out)))
        for file in sorted(set(code) - left_out)[::7]:
            self.assertNotEqual([], self.picked(file), file)


if __name__ == "__main__":
    unittest.main()
