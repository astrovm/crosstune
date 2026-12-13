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
# The Compose compiler plugin as Renovate sees it, by the selector that reads each value.
KOTLIN = {
    "matchPackageNames": "org.jetbrains.kotlin.plugin.compose:org.jetbrains.kotlin.plugin.compose.gradle.plugin",
    "matchDepNames": "org.jetbrains.kotlin.plugin.compose",
    "matchManagers": "gradle",
    "matchDatasources": "maven",
    "matchFileNames": "build.gradle.kts",
}


def config() -> dict:
    return json.loads((ROOT / ".github/renovate.json").read_text(encoding="utf-8"))


def matches_one(pattern: str, name: str) -> bool:
    """One of Renovate's patterns: "*" is every name, /.../ or /.../i a regular expression, anything else a glob."""
    if pattern == "*":
        return True
    regex = re.fullmatch(r"/(.+)/(i?)", pattern)
    if regex:
        return re.search(regex.group(1), name, re.IGNORECASE if regex.group(2) else 0) is not None
    return fnmatch.fnmatchcase(name.lower(), pattern.lower())


def matches(patterns: list[str], name: str) -> bool:
    """Renovate's matchPackageNames: a name some pattern takes and no "!" pattern leaves out. Only "!" takes the rest."""
    left_out = [p[1:] for p in patterns if p.startswith("!")]
    taken = [p for p in patterns if not p.startswith("!")] or (["*"] if left_out else [])
    return any(matches_one(p, name) for p in taken) and not any(matches_one(p, name) for p in left_out)


def only_by_name(rule: dict) -> bool:
    """A rule with no condition but the package name: any other match or exclude leaves some updates out."""
    return not any(k.startswith(("match", "exclude")) and k != "matchPackageNames" for k in rule)


def for_kotlin(rule: dict) -> bool | None:
    """Whether the rule applies to the Compose compiler plugin, or None when that depends on the update itself."""
    if any(k.startswith(("match", "exclude")) and k not in KOTLIN for k in rule):
        return None
    return all(matches(rule[k], value) for k, value in KOTLIN.items() if k in rule)


def last_for_kotlin(rules: list[dict], key: str) -> int | None:
    """The rule that gives Kotlin its `key`: Renovate applies the rules in order, so the last one that may apply."""
    setting = [i for i, rule in enumerate(rules) if key in rule and for_kotlin(rule) is not False]
    return setting[-1] if setting else None


def version(text: str) -> tuple[int, ...]:
    """The numbers a version starts with: 2.4.21-RC is (2, 4, 21)."""
    found = re.match(r"\d+(?:\.\d+)*", text)
    assert found, f"not a version: {text}"
    return tuple(int(part) for part in found.group(0).split("."))


class KotlinTest(unittest.TestCase):
    def test_kotlin_waits_in_a_pr_of_its_own_below_what_codeql_reads(self):
        rules = config().get("packageRules", [])
        # A rule that depends on the update (its type, its current version, ...) leaves some Kotlin updates out.
        hold, group, slug = (last_for_kotlin(rules, key) for key in ("allowedVersions", "groupName", "groupSlug"))
        self.assertIsNotNone(hold, "no Renovate rule holds Kotlin back")
        self.assertIs(True, for_kotlin(rules[hold]), "the Kotlin rule leaves some updates out")
        self.assertIsNotNone(group, "Kotlin updates join the grouped PR")
        self.assertIs(True, for_kotlin(rules[group]), "the Kotlin group leaves some updates out")
        self.assertEqual("kotlin", rules[group]["groupName"], "Kotlin updates join another group")
        # A slug set after the name would put Kotlin's PR on that branch.
        self.assertTrue(slug is None or slug <= group, "a later rule moves Kotlin to another branch")
        rule = rules[hold]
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
        gems = re.findall(r"""^\s*gem[\s(]+(["'])([^"']+)\1(?:\s*,\s*(["'])([^"']*)\3)?""", gemfile, re.MULTILINE)
        self.assertTrue(gems, "the Gemfile names no gem")
        # Without one, Renovate runs `bundler lock --update GEM`, and Bundler takes the newest release, however new.
        self.assertEqual([], [name for _, name, _, pin in gems if not re.fullmatch(r"(=\s*)?\d+(\.\d+)+", pin)])


if __name__ == "__main__":
    unittest.main()
