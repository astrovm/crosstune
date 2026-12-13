"""Renovate rules that CI needs. astrovm/repo-settings (config/renovate/astrovm/crosstune.json) writes
.github/renovate.json, so a sync without one of these rules fails here. A sync dropped the Kotlin rule once (PR #1662).

Kotlin waits in a PR of its own, below the version that GitHub's CodeQL can read. Gems move only to releases past
minimumReleaseAge: each gem in .github/play/Gemfile has one version, and Bundler updates the others conservatively.
"""

import fnmatch
import json
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
# What Renovate calls the Compose compiler plugin: its plugin ID and its Maven coordinates.
KOTLIN = ("org.jetbrains.kotlin.plugin.compose", "org.jetbrains.kotlin.plugin.compose:org.jetbrains.kotlin.plugin.compose.gradle.plugin")
# Selectors that limit a rule to some updates, other than the package names.
NARROWING = ("matchManagers", "matchFileNames", "matchDatasources", "matchUpdateTypes", "matchDepTypes", "matchDepNames")


def config() -> dict:
    return json.loads((ROOT / ".github/renovate.json").read_text(encoding="utf-8"))


def matches(pattern: str, name: str) -> bool:
    """Renovate's matchPackageNames: "*" is every name, /.../ a regular expression, anything else a glob."""
    if pattern == "*":
        return True
    if len(pattern) > 2 and pattern.startswith("/") and pattern.endswith("/"):
        return re.search(pattern[1:-1], name) is not None
    return fnmatch.fnmatchcase(name.lower(), pattern.lower())


def version(text: str) -> tuple[int, ...]:
    return tuple(int(part) for part in text.split("."))


class KotlinTest(unittest.TestCase):
    def test_kotlin_waits_in_a_pr_of_its_own_below_what_codeql_reads(self):
        rules = [
            rule for rule in config().get("packageRules", [])
            if all(any(matches(p, name) for p in rule.get("matchPackageNames", [])) for name in KOTLIN)
            and "allowedVersions" in rule
        ]
        self.assertEqual(1, len(rules), "no Renovate rule holds Kotlin back")
        rule = rules[0]
        self.assertEqual([], [key for key in NARROWING if key in rule], "the Kotlin rule leaves some updates out")
        self.assertEqual("kotlin", rule.get("groupName"), "Kotlin updates join the grouped PR")
        cap = re.fullmatch(r"<(\d+(?:\.\d+)+)", rule["allowedVersions"])
        self.assertIsNotNone(cap, f"not an upper limit: {rule['allowedVersions']}")
        built = re.search(r'id\("org\.jetbrains\.kotlin\.plugin\.compose"\) version "([^"]+)"', (ROOT / "build.gradle.kts").read_text(encoding="utf-8"))
        self.assertIsNotNone(built, "build.gradle.kts names no Compose compiler plugin version")
        self.assertLess(version(built.group(1)), version(cap.group(1)), "the app builds with a Kotlin that CodeQL cannot read")


class GemsTest(unittest.TestCase):
    def test_bundler_moves_only_the_gems_an_update_needs(self):
        # A grouped branch updates its lockfiles with the options of its first update, which may be an npm or pip
        # package. So the option has to reach every update: the top level, or a rule for every package.
        found = list(config().get("postUpdateOptions", []))
        for rule in config().get("packageRules", []):
            for_all = rule.get("matchPackageNames") == ["*"] and not any(key.startswith(("match", "exclude")) and key != "matchPackageNames" for key in rule)
            if for_all:
                found += rule.get("postUpdateOptions", [])
        self.assertIn("bundlerConservative", found)

    def test_each_play_gem_has_one_version(self):
        gems = re.findall(r'^\s*gem\s+"([^"]+)"(?:\s*,\s*"([^"]*)")?', (ROOT / ".github/play/Gemfile").read_text(encoding="utf-8"), re.MULTILINE)
        self.assertTrue(gems, "the Gemfile names no gem")
        # Without one, Renovate runs `bundler lock --update GEM`, and Bundler takes the newest release, however new.
        self.assertEqual([], [name for name, pin in gems if not re.fullmatch(r"\d+(\.\d+)+", pin)])


if __name__ == "__main__":
    unittest.main()
