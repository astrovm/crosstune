# Issue tracker

Status: read from GitHub with read-only `gh` commands on 2026-12-26. "observed" means seen in a sample, not a written rule.

## Tracker

- The tracker is GitHub Issues in `astrovm/crosstune`. Discussions and Projects are off.
- There is no issue template and no pull request template in `.github/`.
- The guides write "Issue #991" and "PR #931". Do the same.

## Search before you open an issue

```bash
gh issue list -R astrovm/crosstune --state all --search "WORDS in:title"
```

Status: executed. Search closed issues too. Most issues are closed.

Duplicate policy:

- Observed: a duplicate is closed with the reason "duplicate". The `duplicate` label is not used.
- A written policy: unknown.

## Issue shape

Observed in three sampled issues (Issue #396, Issue #692, Issue #1679):

1. All three start with a status or a problem statement that names files and lines.
2. Two of the three have a `## Done when` section with checks that can be verified.

Any rule beyond this sample: unknown.

## Issues that automation writes

A workflow opens and updates these. Do not rewrite them by hand.

| Issue | Writer | Notes |
| --- | --- | --- |
| "Missed mutants" | `scripts/mutants-post.sh`, run by the weekly mutants workflow | The script finds the open issue by its title and adds comments. Do not rename it. Observed: a pull request that kills the listed mutants closes it with `Fixes #N`. |
| Live matcher links that do not match | `.github/workflows/live-matcher.yml` | The workflow finds the issue by a marker in the body. It replaces the body, comments, and closes the issue when all links match. |
| Songs that lost sung readings | `.github/workflows/live-sung-readings.yml` | The same as the live matcher issue. |
| "Dependency Dashboard", Issue #159 | Renovate | Renovate rewrites the body. |

## Dependency links

Observed in merged pull requests:

- `Fixes #N` closes the issue on merge.
- `Part of #N` links a larger issue and keeps it open.

Sub-issues and blocked-by links: unknown.

## Pull requests

- Titles use Conventional Commits with an optional scope, such as `fix(matcher): ...`. Observed in the last 25 commits on `main`.
- The repository allows squash merges only. The pull request title becomes the commit subject.
- Observed: bodies have a `## Done when` section with the evidence.
- A pull request that changes how readings are made needs `golden:` lines in its body. CI reads them. See [Japanese readings](../CONTRIBUTING.md#japanese-readings).
- A pull request that changes what the matcher opens shows the counts that `MatcherCasesTest` prints, before and after. See [checks](../CONTRIBUTING.md#checks).

Labels are in [triage-labels.md](triage-labels.md).
