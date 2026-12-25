"""Checks on the GitHub workflows that actionlint doesn't make.

Each checkout leaves the job's token out of .git/config, so the code and pages a job runs or opens can't
read it there. Only a job that pushes with git keeps it, and it's named below with what it pushes.

Each script's tests run in a workflow, so a script that makes what the app's tests read is held to its own. CI runs
every folder's with scripts/unittests.py.

CI / Required waits on every other job in ci.yml, so a job added there can't fail and still let a pull request merge.

CodeQL scans a pull request's languages by the files it changed, so the step that picks them is run here on some.
"""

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


LANGUAGES = ["actions", "c-cpp", "java-kotlin", "javascript-typescript", "python"]


class CodeqlTest(unittest.TestCase):
    def picked(self, event, answer, weekday=2):
        """The languages codeql.yml's step picks when gh prints [answer], on the [weekday] `date +%u` gives."""
        workflow = (WORKFLOWS / "codeql.yml").read_text(encoding="utf-8")
        script = textwrap.dedent(workflow.split("        id: pick\n", 1)[1].split("        run: |\n", 1)[1].split("\n\n", 1)[0])
        with tempfile.TemporaryDirectory() as directory:
            for name, body in (("gh", 'printf "%s" "$ANSWER"'), ("date", f'case "$*" in *%u*) echo {weekday};; *) echo 2026-01-01T00:00:00Z;; esac')):
                command = Path(directory) / name
                command.write_text(f"#!/bin/sh\n{body}\n")
                command.chmod(0o755)
            output = Path(directory) / "output"
            env = {**os.environ, "PATH": f"{directory}:{os.environ['PATH']}", "EVENT": event, "PR": "1", "SHA": "abc", "ANSWER": answer,
                   "GITHUB_REPOSITORY": "o/r", "GITHUB_OUTPUT": str(output)}
            subprocess.run(["bash", "-e", "-c", script], check=True, env=env, stdout=subprocess.DEVNULL)
            return json.loads(output.read_text().removeprefix("languages="))

    def test_a_pull_request_scans_the_languages_it_changed(self):
        for file, languages in {
            "app/src/main/java/com/astrovm/crosstune/Lyrics.kt": ["java-kotlin"],
            "app/src/main/AndroidManifest.xml": ["java-kotlin"],
            "app/src/debug/res/xml/network_security_config.xml": ["java-kotlin"],
            "tools/work-count/src/main/java/com/astrovm/crosstune/workcount/Work.java": ["java-kotlin"],
            "build.gradle.kts": ["java-kotlin"],
            "gradle/wrapper/gradle-wrapper.properties": ["java-kotlin"],
            ".github/actions/jdk/action.yml": ["actions", "java-kotlin"],
            ".github/workflows/ci.yml": ["actions"],
            "app/src/main/cpp/CMakeLists.txt": ["c-cpp"],
            "scripts/syncreplay/heard.cpp": ["c-cpp"],
            "extension/src/popup.ts": ["javascript-typescript"],
            "docs/es/index.html": ["javascript-typescript"],
            "scripts/mutants.py": ["python"],
            ".github/workflows/codeql.yml": LANGUAGES,
            # Tests, which its scan of a pull request leaves out, and what no language reads.
            "app/src/test/java/com/astrovm/crosstune/LyricsTest.kt": [],
            "app/src/sharedTest/kotlin/com/astrovm/crosstune/Shared.kt": [],
            "extension/test/panel.test.ts": [],
            "report/worker.test.mjs": [],
            "scripts/test-site-media.cjs": [],
            "scripts/test_mutants.py": [],
            "README.md": [],
            "third_party/projectm": [],
        }.items():
            with self.subTest(file=file):
                self.assertEqual(self.picked("pull_request", f"{file}\n"), languages)
        self.assertEqual(self.picked("pull_request", "README.md\nscripts/test_mutants.py\nscripts/mutants.py\nreport/worker.js\n"), ["javascript-typescript", "python"])

    def test_main_is_scanned_in_full_on_a_monday_and_each_day_it_changed(self):
        self.assertEqual(self.picked("schedule", "1"), LANGUAGES)
        self.assertEqual(self.picked("schedule", "0"), [])
        self.assertEqual(self.picked("schedule", "0", weekday=1), LANGUAGES)
        self.assertEqual(self.picked("workflow_dispatch", ""), LANGUAGES)

    def test_the_tests_a_pull_requests_scan_leaves_out_are_the_ones_that_pick_no_language(self):
        ignored = json.loads(re.search(r"'(\{\"paths-ignore\".*?\})'", (WORKFLOWS / "codeql.yml").read_text(encoding="utf-8")).group(1))["paths-ignore"]
        tracked = subprocess.run(["git", "ls-files"], cwd=ROOT, check=True, capture_output=True, text=True).stdout.splitlines()
        # CodeQL's ** stands for any folders, none too, and its * for part of a name.
        patterns = [re.compile(re.escape(one).replace(r"\*\*/", "(?:.*/)?").replace(r"\*", "[^/]*") + "(?:/.*)?") for one in ignored]
        code = [file for file in tracked if re.search(r"\.(py|[cm]?[jt]s|[jt]sx|html)$", file)]
        left_out = [file for file in code if any(pattern.fullmatch(file) for pattern in patterns)]
        self.assertGreater(len(left_out), 90)
        self.assertEqual([], self.picked("pull_request", "\n".join(left_out)))
        for file in ("scripts/mutants.py", "extension/scripts/build.mjs", "report/worker.js"):
            self.assertNotIn(file, left_out)


if __name__ == "__main__":
    unittest.main()
