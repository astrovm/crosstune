import contextlib
import io
import re
import unittest
from datetime import UTC, datetime
from pathlib import Path
from unittest import mock

import warm_caches
from warm_caches import DEPENDENCIES, missing, waits_for

ROOT = Path(__file__).resolve().parent.parent.parent
MAIN = "refs/heads/main"
NOW = datetime(2026, 12, 1, 0, 23, tzinfo=UTC)


def cache(ref, key):
    return {"ref": ref, "key": key}


def run(id, status, created, event="push"):
    return {"id": id, "status": status, "created_at": created, "event": event}


class MissingTest(unittest.TestCase):
    def test_both_kinds_saved_on_main_this_month_leave_nothing_missing(self):
        caches = [
            cache(MAIN, "gradle-mirror-dependencies-v3-Linux-2026-12-aa"),
            cache(MAIN, "gradle-central-dependencies-v3-Linux-2026-12-bb"),
        ]
        self.assertEqual(missing(caches, MAIN, "2026-12"), [])

    def test_a_kind_main_has_no_cache_of_is_missing(self):
        caches = [cache(MAIN, "gradle-mirror-dependencies-v3-Linux-2026-12-aa")]
        self.assertEqual(missing(caches, MAIN, "2026-12"), ["central"])
        self.assertEqual(missing([], MAIN, "2026-12"), ["central", "mirror"])

    def test_last_months_cache_isnt_this_months(self):
        caches = [
            cache(MAIN, "gradle-mirror-dependencies-v3-Linux-2026-11-aa"),
            cache(MAIN, "gradle-central-dependencies-v3-Linux-2026-12-bb"),
        ]
        self.assertEqual(missing(caches, MAIN, "2026-12"), ["mirror"])

    def test_another_refs_cache_isnt_mains(self):
        # A job of a pull request can't restore a cache saved under another pull request or branch.
        caches = [
            cache(
                "refs/pull/1205/merge", "gradle-mirror-dependencies-v3-Linux-2026-12-aa"
            ),
            cache(
                "refs/heads/fix/a", "gradle-central-dependencies-v3-Linux-2026-12-bb"
            ),
        ]
        self.assertEqual(missing(caches, MAIN, "2026-12"), ["central", "mirror"])

    def test_gradles_other_caches_arent_the_dependencies(self):
        caches = [
            cache(MAIN, "gradle-transforms-v2-2026-12-aa"),
            cache(MAIN, "gradle-home-v2|Linux-X64|test[2026-12-]"),
            cache(MAIN, "Linux-jdk21-temurin-gradle-2026-12-aa"),
            cache(MAIN, "codeql-dependencies-1-Linux-java-2026-12-aa"),
        ]
        self.assertEqual(missing(caches, MAIN, "2026-12"), ["central", "mirror"])

    def test_the_key_the_jdk_action_writes_is_the_one_looked_for(self):
        # The action's key, with each expression filled in as a run would. A change to the key that this pattern no
        # longer reads would start CI on main every three hours, for nothing.
        action = (ROOT / ".github/actions/jdk/action.yml").read_text()
        (key,) = re.findall(r"^ +key: (gradle-.*)$", action, re.MULTILINE)
        for kind in ("mirror", "central"):
            written = (
                key.replace(
                    "${{ inputs.gradle == 'central' && 'central' || 'mirror' }}", kind
                )
                .replace("${{ runner.os }}", "Linux")
                .replace("${{ steps.cache-period.outputs.month }}", "2026-12")
            )
            written = re.sub(r"\$\{\{ hashFiles\(.*\) \}\}$", "0a1b2c", written)
            self.assertNotIn("${{", written)
            found = DEPENDENCIES.match(written)
            self.assertIsNotNone(found, written)
            self.assertEqual((found.group(1), found.group(2)), (kind, "2026-12"))
            self.assertEqual(
                missing([cache(MAIN, written)], MAIN, "2026-12"),
                sorted({"mirror", "central"} - {kind}),
            )


class WaitsForTest(unittest.TestCase):
    def test_no_run_or_only_old_ones_start_it(self):
        self.assertIsNone(waits_for([], NOW))
        self.assertIsNone(waits_for([run(1, "completed", "2026-11-30T21:23:00Z")], NOW))

    def test_a_run_that_isnt_over_is_waited_for(self):
        for status in ("queued", "in_progress", "waiting", "requested", "pending"):
            runs = [
                run(2, status, "2026-11-30T10:00:00Z"),
                run(1, "completed", "2026-11-30T09:00:00Z"),
            ]
            self.assertEqual(waits_for(runs, NOW), f"run 2 is {status}")

    def test_a_run_that_began_in_the_last_three_hours_is_waited_for(self):
        runs = [
            run(1, "completed", "2026-11-30T20:00:00Z"),
            run(2, "completed", "2026-11-30T21:23:01Z"),
        ]
        self.assertEqual(waits_for(runs, NOW), "run 2 began at 2026-11-30T21:23:01Z")

    def test_a_forks_pull_request_from_a_branch_of_the_same_name_isnt_mains_run(self):
        # The API's branch filter goes by the head branch's name, so it lists these too.
        runs = [
            run(2, "action_required", "2026-11-30T23:00:00Z", "pull_request"),
            run(3, "completed", "2026-12-01T00:00:00Z", "pull_request_target"),
        ]
        self.assertIsNone(waits_for(runs, NOW))

    def test_three_starts_in_a_day_are_the_last_until_the_oldest_is_a_day_old(self):
        # A broken main, or caches GitHub evicts again, would otherwise start CI every three hours for good.
        started = [
            run(4, "completed", "2026-11-30T20:00:00Z", "workflow_dispatch"),
            run(3, "completed", "2026-11-30T12:00:00Z", "workflow_dispatch"),
            run(2, "completed", "2026-11-30T00:23:01Z", "workflow_dispatch"),
        ]
        self.assertEqual(waits_for(started, NOW), "3 runs were started in the last day")
        self.assertIsNone(waits_for(started[:2], NOW))
        a_day_old = [
            *started[:2],
            run(2, "completed", "2026-11-30T00:23:00Z", "workflow_dispatch"),
        ]
        self.assertIsNone(waits_for(a_day_old, NOW))
        # A push's run is no start: each merge may be followed by one.
        pushes = [*started[:2], run(2, "completed", "2026-11-30T10:00:00Z")]
        self.assertIsNone(waits_for(pushes, NOW))


class CiTest(unittest.TestCase):
    def test_a_run_started_on_main_saves_the_dependencies_as_a_push_does(self):
        # If only a push saved them, the run this starts would save nothing, and be started again.
        ci = (ROOT / ".github/workflows/ci.yml").read_text()
        conditions = re.findall(
            r"- name: Save (?:Gradle|Central) dependencies\n +if: (.*)\n", ci
        )
        self.assertEqual(len(conditions), 2, conditions)
        for condition in conditions:
            self.assertIn(
                "github.event_name != 'pull_request' && github.ref == 'refs/heads/main'",
                condition,
            )

    def test_the_start_asks_for_no_matcher_test_by_an_input_ci_has(self):
        # The input is there, on unless asked off, so a start by hand still runs the matcher's test, and the job
        # that decides reads it. Without either, each start of the prune would run that whole test again.
        ci = (ROOT / ".github/workflows/ci.yml").read_text()
        (ask,) = re.findall(r"^  workflow_dispatch:\n((?:    .*\n)+)", ci, re.MULTILINE)
        self.assertIn("      matcher:\n", ask)
        self.assertIn("        type: boolean\n", ask)
        self.assertIn("        default: true\n", ask)
        self.assertIn("MATCHER: ${{ inputs.matcher }}\n", ci)
        self.assertIn('[ "$MATCHER" != false ]', ci)


class MainTest(unittest.TestCase):
    def main(self, argv, caches, runs):
        """What it prints and the commands it runs, with GitHub's answers given."""

        def gh_json(*args):
            if args == ("api", "repos/{owner}/{repo}"):
                return {"default_branch": "main"}
            self.assertEqual(
                args,
                (
                    "api",
                    "-X",
                    "GET",
                    "repos/{owner}/{repo}/actions/workflows/ci.yml/runs",
                    "-f",
                    "branch=main",
                    "-f",
                    "per_page=100",
                ),
            )
            return {"workflow_runs": runs}

        said = io.StringIO()
        with (
            mock.patch.object(warm_caches, "gh_json", gh_json),
            mock.patch.object(warm_caches, "all_caches", lambda: caches),
            mock.patch.object(warm_caches.subprocess, "run") as ran,
            contextlib.redirect_stdout(said),
        ):
            self.assertEqual(warm_caches.main(argv, NOW), 0)
        # A start's output isn't captured, so the log has gh's reason when GitHub refuses.
        for call in ran.call_args_list:
            self.assertEqual(call.kwargs, {"check": True})
        return said.getvalue().splitlines(), [
            call.args[0] for call in ran.call_args_list
        ]

    def test_with_both_kinds_saved_it_starts_nothing_and_asks_for_no_runs(self):
        caches = [
            cache(MAIN, "gradle-mirror-dependencies-v3-Linux-2026-12-aa"),
            cache(MAIN, "gradle-central-dependencies-v3-Linux-2026-12-bb"),
        ]
        said, ran = self.main([], caches, runs=None)
        self.assertEqual(said, ["main has this month's Gradle dependencies"])
        self.assertEqual(ran, [])

    def test_with_one_gone_it_starts_ci_on_main_without_the_matcher_test(self):
        caches = [cache(MAIN, "gradle-mirror-dependencies-v3-Linux-2026-12-aa")]
        said, ran = self.main([], caches, runs=[])
        self.assertEqual(
            said,
            [
                "main has no central Gradle dependencies for this month",
                "starting ci.yml on main",
            ],
        )
        self.assertEqual(
            ran,
            [
                [
                    "gh",
                    "workflow",
                    "run",
                    "ci.yml",
                    "--ref",
                    "main",
                    "-f",
                    "matcher=false",
                ]
            ],
        )

    def test_a_dry_run_says_it_would_and_starts_nothing(self):
        said, ran = self.main(["--dry-run"], [], runs=[])
        self.assertEqual(
            said,
            [
                "main has no central or mirror Gradle dependencies for this month",
                "would start ci.yml on main",
            ],
        )
        self.assertEqual(ran, [])

    def test_a_run_thats_going_is_said_and_nothing_starts(self):
        runs = [run(7, "in_progress", "2026-11-30T10:00:00Z")]
        said, ran = self.main([], [], runs)
        self.assertEqual(said[1], "not starting ci.yml: run 7 is in_progress")
        self.assertEqual(ran, [])


if __name__ == "__main__":
    unittest.main()
