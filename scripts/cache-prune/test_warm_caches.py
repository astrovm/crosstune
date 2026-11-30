import re
import unittest
from datetime import UTC, datetime
from pathlib import Path

from warm_caches import DEPENDENCIES, missing, waits_for

ROOT = Path(__file__).resolve().parent.parent.parent
MAIN = "refs/heads/main"
NOW = datetime(2026, 12, 1, 0, 23, tzinfo=UTC)


def cache(ref, key):
    return {"ref": ref, "key": key}


def run(id, status, created):
    return {"id": id, "status": status, "created_at": created}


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


if __name__ == "__main__":
    unittest.main()
