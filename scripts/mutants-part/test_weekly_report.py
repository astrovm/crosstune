import json
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


LOST_32 = '**No results from part 32, so its mutants are not listed.** Rerun the failed jobs of the run.'


class WeeklyReport(unittest.TestCase):
    def test_the_pull_request_fails_when_its_one_part_skips_a_test_or_stops_early(self):
        # Only non-PR runs have a report job to check these files. Run the PR step itself.
        workflow = (ROOT / '.github/workflows/mutants-weekly.yml').read_text()
        step = workflow.split('      - name: Check the pull request finished its part\n', 1)
        self.assertEqual(len(step), 2)
        check = step[1].split('\n\n', 1)[0]
        self.assertIn("if: github.event_name == 'pull_request'", check)
        script = check.split('        run: |\n', 1)[1]
        with tempfile.TemporaryDirectory() as directory:
            env = {**os.environ, 'RUNNER_TEMP': directory}
            for lived, failing, unfinished in (('', '', ''), ('A.kt:1  survived', '', ''), ('', 'A.test', ''),
                                                ('', '', 'Part 0 stopped'), (None, '', ''), ('', None, ''), ('', '', None)):
                with self.subTest(lived=lived, failing=failing, unfinished=unfinished):
                    for file, content in [('lived.txt', lived), ('failing.txt', failing), ('unfinished.txt', unfinished)]:
                        path = Path(directory) / file
                        if content is None:
                            path.unlink(missing_ok=True)
                        else:
                            path.write_text(content)
                    result = subprocess.run(['bash', '-e', '-o', 'pipefail', '-c', script], env=env, capture_output=True, text=True, check=False)
                    self.assertEqual(result.returncode == 0, lived is not None and failing == unfinished == '', result.stderr)
                    for name, value in [('lived', lived), ('failing', failing), ('unfinished', unfinished)]:
                        if value is None or (name != 'lived' and value):
                            self.assertIn(f'{name}.txt', result.stderr)

    def run_report(self, present, contents="", jobs="success", parts=(32,), matcher="success", failing="", post="true", unfinished="", extra_files=()):
        workflow = (ROOT / '.github/workflows/mutants-weekly.yml').read_text()
        step = workflow.split('      - name: List what lived in the open issue\n', 1)[1]
        script = step.split('        run: |\n', 1)[1]
        script = '\n'.join(line[10:] for line in script.splitlines()) + '\n'
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / 'scripts').mkdir()
            shutil.copy(ROOT / 'scripts/mutants-post.sh', root / 'scripts/mutants-post.sh')
            (root / 'bin').mkdir()
            if shutil.which('jq') is None:
                jq = root / 'bin/jq'
                jq.write_text('''#!/usr/bin/env python3
import json, sys
parts = json.load(sys.stdin)
print("\\n".join(map(str, parts)) if sys.argv[-1] == ".[]" else ", ".join(map(str, parts)))
''')
                jq.chmod(0o755)
            gh = root / 'bin/gh'
            gh.write_text('''#!/usr/bin/env python3
import sys
args = sys.argv[1:]
if args[:2] == ["issue", "create"]:
    print("https://example.invalid/issues/1")
if args[:2] in (["issue", "create"], ["issue", "comment"]):
    with open(args[args.index("--body-file") + 1]) as body, open("posted.md", "a") as posted:
        posted.write(body.read())
''')
            gh.chmod(0o755)
            for part in parts:
                if not present or part not in present:
                    continue
                file = root / f'results/mutants-part-{part}/_temp/lived.txt'
                file.parent.mkdir(parents=True)
                if contents is not None:
                    file.write_text(contents)
                if failing is not None:
                    (file.parent / 'failing.txt').write_text(failing)
                if unfinished is not None:
                    (file.parent / 'unfinished.txt').write_text(unfinished)
                for name, data in extra_files:
                    (file.parent.parent / name).write_text(data)
            env = {**os.environ, 'PATH': f"{root / 'bin'}:{os.environ['PATH']}",
                   'PARTS': json.dumps(list(parts)), 'JOBS': jobs, 'MATCHER': matcher, 'RUN': 'https://example.invalid/run',
                   'GITHUB_STEP_SUMMARY': str(root / 'summary'), 'GH_REPO': 'example/repo',
                   'POST': post, 'REF': 'main' if post == 'true' else 'a-branch'}
            result = subprocess.run(['bash', '-e', '-o', 'pipefail', '-c', script], cwd=root, env=env, capture_output=True, text=True, check=False)
            self.posted = (root / 'posted.md').read_text() if (root / 'posted.md').exists() else ''
            return result, (root / 'summary').read_text() if (root / 'summary').exists() else ''

    def test_nested_empty_lived_file_is_a_clean_part(self):
        result, summary = self.run_report((32,))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('Every change in these parts was caught', summary)

    def test_nested_lived_rows_appear_in_the_report(self):
        result, summary = self.run_report((32, 33), 'Example.kt:3  survived: boundary\n', parts=(32, 33))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('### Lived (1)', summary)
        self.assertEqual(summary.count('Example.kt:3  survived: boundary'), 1)
        self.assertEqual(summary, self.posted)

    def test_missing_file_still_fails_when_another_part_failed(self):
        result, summary = self.run_report((), jobs='failure')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(LOST_32, summary)
        self.assertNotIn('Every change in these parts was caught', summary)

    def test_missing_lived_file_cannot_report_a_clean_part(self):
        result, summary = self.run_report(())
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('expected one', result.stderr)
        self.assertIn(LOST_32, self.posted)
        self.assertNotIn('Every change in these parts was caught', summary)

    def test_lost_part_reaches_the_issue_even_with_no_rows(self):
        result, summary = self.run_report((), jobs='failure')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(LOST_32, summary)
        self.assertIn(LOST_32, self.posted)

    def test_only_the_lost_part_is_named_next_to_other_parts_rows(self):
        result, _ = self.run_report((33,), 'Example.kt:3  survived: boundary\n', parts=(32, 33))
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.posted.count('No results from part'), 1)
        self.assertIn(LOST_32, self.posted)
        self.assertIn('Example.kt:3  survived: boundary', self.posted)

    def test_a_failed_matcher_run_reaches_the_issue(self):
        result, summary = self.run_report((32,), matcher='failure')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('The full MatcherCasesTest run ended failure', summary)
        self.assertIn('The full MatcherCasesTest run ended failure', self.posted)

    def test_a_test_left_out_is_named_reaches_the_issue_and_fails_the_report(self):
        result, summary = self.run_report((32,), failing='com.astrovm.crosstune.SomeTest.flaky\n')
        self.assertNotEqual(result.returncode, 0)
        named = '**Part 32 left out tests that failed before any change**'
        self.assertIn(named, summary)
        self.assertIn('- `com.astrovm.crosstune.SomeTest.flaky`\n\n', summary)
        self.assertIn(named, self.posted)
        self.assertNotIn('Every change in these parts was caught', summary)

    def test_a_part_stopped_at_its_time_limit_reaches_the_issue_and_fails_the_report(self):
        stopped = 'Part 32 of 64 stopped at its time limit of 270 minutes, after PIT started 40 of its changes: the rest have no result.'
        result, summary = self.run_report((32,), 'Example.kt:3  no result: boundary\n', unfinished=stopped + '\n')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(f'**{stopped}**', summary)
        self.assertIn(f'**{stopped}**', self.posted)
        self.assertIn('Example.kt:3  no result: boundary', self.posted)

    def test_a_part_stopped_with_nothing_lived_still_reaches_the_issue(self):
        stopped = 'Part 32 of 64 stopped at its time limit of 270 minutes, after PIT started 0 of its changes.'
        result, summary = self.run_report((32,), unfinished=stopped + '\n')
        self.assertNotEqual(result.returncode, 0)
        self.assertNotIn('Every change in these parts was caught', summary)
        self.assertIn(f'**{stopped}**', self.posted)

    def test_a_part_that_ended_in_time_is_clean(self):
        result, summary = self.run_report((32,), unfinished='')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('Every change in these parts was caught', summary)
        self.assertEqual(self.posted, '')

    def test_a_part_without_its_failing_file_is_lost(self):
        result, summary = self.run_report((32,), failing=None)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(LOST_32, summary)

    def test_a_part_needs_exactly_one_file_that_says_whether_it_finished(self):
        for missing in (True, False):
            with self.subTest(missing=missing):
                row = 'Example.kt:3  survived: boundary'
                extras = () if missing else [('unfinished.txt', '')]
                result, summary = self.run_report((32,), row + '\n', unfinished=None if missing else '', extra_files=extras)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('Cannot tell whether part 32 finished', summary)
                self.assertIn('Run this part again.\n\n### Lived', summary)
                self.assertIn('Cannot tell whether part 32 finished', self.posted)
                self.assertIn(row, self.posted)
                self.assertNotIn('Every change in these parts was caught', summary)

    def test_partial_artifacts_keep_every_distinct_row_and_still_fail(self):
        first = 'A.kt:1  no coverage: boundary [index=5]'
        second = 'A.kt:1  no coverage: boundary [index=5,6]'
        for failing, extra_files, expected in ((None, (), '### Lived (1)'),
                                                ('', [('failing.txt', 'A.test\n')], '- `A.test`'),
                                                ('', [('lived.txt', first + '\n' + second + '\n')], second)):
            with self.subTest(failing=failing, extra_files=extra_files):
                result, summary = self.run_report((32,), first + '\n', failing=failing, unfinished='Part 32 stopped.\n',
                                                  extra_files=extra_files)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('expected one of each', result.stderr)
                self.assertEqual(summary, self.posted)
                self.assertIn('Incomplete results from part 32', summary)
                self.assertNotIn('its mutants are not listed', summary)
                self.assertIn('**Part 32 stopped.**', summary)
                self.assertEqual(summary.count(first), 1)
                self.assertIn(expected, summary)

    def test_duplicate_files_fail_but_each_warning_appears_once(self):
        extra = [('failing.txt', 'A.test\nB.test\n'), ('unfinished.txt', 'Part 32 stopped.\n')]
        result, summary = self.run_report((32,), failing='A.test\n', unfinished='Part 32 stopped.\n', extra_files=extra)
        self.assertNotEqual(result.returncode, 0)
        for warning in ('A.test', 'B.test', 'Part 32 stopped.'):
            self.assertEqual(summary.count(warning), 1, warning)
        self.assertEqual(summary, self.posted)

    def test_lost_rows_do_not_hide_the_skipped_tests_or_the_stop(self):
        result, summary = self.run_report((32,), None, failing='A.test\n', unfinished='Part 32 stopped.\n')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(LOST_32, summary)
        self.assertIn('A.test', summary)
        self.assertIn('**Part 32 stopped.**', summary)
        self.assertEqual(summary, self.posted)

    def test_a_skipped_or_cancelled_job_cannot_pass(self):
        for status in ('skipped', 'cancelled'):
            for job in ('matcher', 'jobs'):
                with self.subTest(status=status, job=job):
                    result, summary = self.run_report((32,), **{job: status})
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(status, summary)
                    self.assertEqual(summary, self.posted)

    def test_a_branch_rerun_with_missing_results_fails_without_posting(self):
        result, summary = self.run_report((33,), 'B.kt:1  survived: change\n', parts=(32, 33), post='false')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(LOST_32, summary)
        self.assertIn('B.kt:1  survived: change', summary)
        self.assertEqual(self.posted, '')

    def test_a_failed_job_with_empty_result_files_still_reaches_the_issue(self):
        result, summary = self.run_report((32,), jobs='failure')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('At least one part failed', summary)
        self.assertIn('At least one part failed', self.posted)
        self.assertNotIn('Every change in these parts was caught', summary)

    def test_a_branch_run_reports_in_its_summary_alone(self):
        result, summary = self.run_report((32,), 'Example.kt:3  survived: boundary\n', post='false')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('Example.kt:3  survived: boundary', summary)
        self.assertEqual(self.posted, '')
        self.assertIn('A run on a-branch, not main', result.stdout)

    def test_a_clean_run_posts_nothing(self):
        result, _ = self.run_report((32,))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.posted, '')


class WeeklySteps(unittest.TestCase):
    def test_the_part_passes_all_three_paths_and_always_uploads_them(self):
        workflow = (ROOT / '.github/workflows/mutants-weekly.yml').read_text()
        step = workflow.split('      - name: Mutation testing\n', 1)[1].split('\n\n', 1)[0]
        command = ' '.join(step.split('        run: >-\n', 1)[1].splitlines()).replace('${{ matrix.part }}', '63')
        with tempfile.TemporaryDirectory(prefix='weekly job ') as directory:
            root = Path(directory)
            script = root / 'scripts/mutants-part/mutants_part.py'
            script.parent.mkdir(parents=True)
            script.write_text('import json, sys\nprint(json.dumps(sys.argv[1:]))\n')
            result = subprocess.run(['bash', '-eo', 'pipefail', '-c', command], cwd=root, env={**os.environ, 'RUNNER_TEMP': directory},
                                    capture_output=True, text=True, check=True)
            self.assertEqual(json.loads(result.stdout), [
                '63', '64', '--gradle', './gradlew --build-cache --configuration-cache',
                '--lived', str(root / 'lived.txt'), '--failing', str(root / 'failing.txt'),
                '--stop-after', '270', '--unfinished', str(root / 'unfinished.txt'),
            ])
        upload = workflow.split('      - name: Upload what lived\n', 1)[1].split('\n\n', 1)[0]
        self.assertIn('if: always()', upload)
        self.assertIn('name: mutants-part-${{ matrix.part }}', upload)
        for name in ('lived', 'failing', 'unfinished'):
            self.assertIn('${{ runner.temp }}/' + name + '.txt', upload)

    def test_only_the_default_branch_posts_and_reruns_keep_their_own_parts(self):
        workflow = (ROOT / '.github/workflows/mutants-weekly.yml').read_text()
        self.assertIn('group: mutants-weekly-${{ github.event.pull_request.number || github.ref_name }}', workflow)
        self.assertIn('PARTS: ${{ inputs.parts }}', workflow)
        report = workflow.split('      - name: List what lived in the open issue\n', 1)[1]
        self.assertIn('PARTS: ${{ needs.plan.outputs.parts }}', report)
        self.assertIn("POST: ${{ github.ref == format('refs/heads/{0}', github.event.repository.default_branch) }}", report)
        self.assertIn('REF: ${{ github.ref_name }}', report)


class MatcherRun(unittest.TestCase):
    def test_every_weekly_pull_request_runs_the_whole_matcher_once_in_required_ci(self):
        weekly = (ROOT / '.github/workflows/mutants-weekly.yml').read_text()
        ci = (ROOT / '.github/workflows/ci.yml').read_text()
        paths = weekly.split('  pull_request:\n    paths:\n', 1)[1].split('\n\n', 1)[0]
        files = [line.strip().removeprefix('- ').replace('**', 'folder/code') for line in paths.splitlines()]
        self.assertIn('scripts/mutants-part/folder/code', files)
        script = ci.split('      - id: filter\n', 1)[1].split('        run: |\n', 1)[1].split('\n\n', 1)[0]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            gh = root / 'gh'
            gh.write_text('#!/bin/sh\nprintf "%s\\n" "$FILES"\n')
            gh.chmod(0o755)
            output = root / 'output'
            env = {**os.environ, 'PATH': f"{root}:{os.environ['PATH']}", 'PR': '1', 'GITHUB_OUTPUT': str(output)}
            matcher = 'app/src/main/java/com/astrovm/crosstune/ExactMatcher.kt'
            for changes in [*files, matcher, matcher + '\n' + files[0], 'README.md']:
                with self.subTest(changes=changes):
                    output.write_text('')
                    subprocess.run(['bash', '-eo', 'pipefail', '-c', script], env={**env, 'FILES': changes}, check=True, capture_output=True)
                    self.assertIn('matcher=false' if changes == 'README.md' else 'matcher=true', output.read_text().splitlines())
        self.assertIn("  matcher:\n    if: github.event_name != 'pull_request'\n    uses: ./.github/workflows/matcher.yml", weekly)


class PickTheParts(unittest.TestCase):
    """The plan's step, with the real jq: a pull request tries part 0, a week its quarter, and a run by hand the parts it names."""

    def plan(self, event='workflow_dispatch', quarter='', parts=''):
        if shutil.which('jq') is None:
            self.skipTest('jq is not installed')
        workflow = (ROOT / '.github/workflows/mutants-weekly.yml').read_text()
        step = workflow.split('      - name: Pick the parts\n', 1)[1]
        script = step.split('        run: |\n', 1)[1].split('\n\n', 1)[0]
        script = '\n'.join(line[10:] for line in script.splitlines()) + '\n'
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / 'output'
            env = {**os.environ, 'EVENT': event, 'QUARTER': quarter, 'PARTS': parts, 'GITHUB_OUTPUT': str(output)}
            result = subprocess.run(['bash', '-e', '-o', 'pipefail', '-c', script], env=env, capture_output=True, text=True, check=False)
            written = output.read_text() if output.exists() else ''
        return result, written

    def test_named_parts_are_run_once_each_in_order(self):
        result, written = self.plan(parts='62,48,54,48,0,63')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(written, 'parts=[0,48,54,62,63]\n')

    def test_named_parts_win_over_a_quarter(self):
        result, written = self.plan(quarter='1', parts='3')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(written, 'parts=[3]\n')

    def test_a_part_past_63_or_not_a_number_is_refused(self):
        for parts in ('64', '1,64', '1,x', '1, 2', '-1', ',0', '1,', '1,,2', '1.5'):
            result, written = self.plan(parts=parts)
            self.assertNotEqual(result.returncode, 0, parts)
            self.assertEqual(written, '', parts)
            self.assertIn('Parts must be 0 to 63' if '64' in parts else 'Parts must be numbers with commas', result.stderr)
            self.assertIn(f'got {parts}', result.stderr)

    def test_a_quarter_is_its_16_parts(self):
        result, written = self.plan(quarter='3')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(written.removeprefix('parts=')), list(range(48, 64)))

    def test_a_pull_request_tries_part_0_whatever_is_named(self):
        result, written = self.plan(event='pull_request', parts='5')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(written, 'parts=[0]\n')


if __name__ == '__main__':
    unittest.main()
