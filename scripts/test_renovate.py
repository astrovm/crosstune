"""Renovate rules that CI needs. astrovm/repo-settings (config/renovate/astrovm/crosstune.json) writes
.github/renovate.json, so a sync without one of these rules fails here. A sync dropped the Kotlin rule once (PR #1662).

Kotlin waits in a PR of its own, below the version that GitHub's CodeQL can read. Each gem in .github/play/Gemfile
has one version, so Renovate moves it only to a release past minimumReleaseAge, and Bundler moves the gems it depends
on only where the new version needs it.
"""

import fnmatch
import json
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
# The Compose compiler plugin's package name, which Renovate's matchPackageNames reads.
KOTLIN = "org.jetbrains.kotlin.plugin.compose:org.jetbrains.kotlin.plugin.compose.gradle.plugin"


def config() -> dict:
    return json.loads((ROOT / ".github/renovate.json").read_text(encoding="utf-8"))


def matches_one(pattern: str, name: str) -> bool:
    """One of Renovate's patterns: "*" is every name, /.../ (with flags) a regular expression, anything else a glob."""
    if pattern == "*":
        return True
    regex = re.fullmatch(r"/(.+)/([a-z]*)", pattern)
    if regex:
        return re.search(regex.group(1), name, re.IGNORECASE if "i" in regex.group(2) else 0) is not None
    return fnmatch.fnmatchcase(name.lower(), pattern.lower())


def matches(patterns: list[str], name: str) -> bool:
    """Renovate's matchPackageNames: a name some pattern takes and no "!" pattern leaves out. Only "!" takes the rest."""
    left_out = [p[1:] for p in patterns if p.startswith("!")]
    taken = [p for p in patterns if not p.startswith("!")] or (["*"] if left_out else [])
    return any(matches_one(p, name) for p in taken) and not any(matches_one(p, name) for p in left_out)


def only_by_name(rule: dict) -> bool:
    """A rule with no condition but the package name: any other match or exclude leaves some updates out."""
    return not any(k.startswith(("match", "exclude")) and k != "matchPackageNames" for k in rule)


def version(text: str) -> tuple[int, ...]:
    """The numbers a version starts with: 2.4.21-RC is (2, 4, 21)."""
    found = re.match(r"\d+(?:\.\d+)*", text)
    assert found, f"not a version: {text}"
    return tuple(int(part) for part in found.group(0).split("."))


class KotlinTest(unittest.TestCase):
    def test_kotlin_waits_in_a_pr_of_its_own_below_what_codeql_reads(self):
        rules = config().get("packageRules", [])
        holds = [i for i, rule in enumerate(rules) if matches(rule.get("matchPackageNames", []), KOTLIN) and "allowedVersions" in rule]
        self.assertEqual(1, len(holds), "no Renovate rule holds Kotlin back")
        rule = rules[holds[0]]
        self.assertTrue(only_by_name(rule), "the Kotlin rule leaves some updates out")
        self.assertEqual("kotlin", rule.get("groupName"), "Kotlin updates join the grouped PR")
        # A later rule that sets a group for Kotlin too would put it back in that group.
        later = [
            r for r in rules[holds[0] + 1:]
            if only_by_name(r) and matches(r.get("matchPackageNames", ["*"]), KOTLIN) and ("groupName" in r or "groupSlug" in r)
        ]
        self.assertEqual([], later, "a later rule moves Kotlin to another group")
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
            if only_by_name(rule) and rule.get("matchPackageNames") == ["*"]:
                found += rule.get("postUpdateOptions", [])
        self.assertIn("bundlerConservative", found)

    def test_each_play_gem_has_one_version(self):
        gemfile = (ROOT / ".github/play/Gemfile").read_text(encoding="utf-8")
        gems = re.findall(r"""^\s*gem\s+(["'])([^"']+)\1(?:\s*,\s*(["'])([^"']*)\3)?""", gemfile, re.MULTILINE)
        self.assertTrue(gems, "the Gemfile names no gem")
        # Without one, Renovate runs `bundler lock --update GEM`, and Bundler takes the newest release, however new.
        self.assertEqual([], [name for _, name, _, pin in gems if not re.fullmatch(r"\d+(\.\d+)+", pin)])


if __name__ == "__main__":
    unittest.main()
