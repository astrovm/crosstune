# Crosstune

## Changing a match

- If the recording is uncertain, open a search. A plausible but wrong song is a
  regression. Check the [edition rules](GUIDE.md#how-matching-works) and report
  [before and after counts](CONTRIBUTING.md#checks).
- When lookup results change, raise the effective [match version](app/src/main/java/com/astrovm/crosstune/ExactMatcher.kt)
  for the affected service and item type. A higher service-specific version can
  mask a change to the base version, leaving stale results in **Recent**.
- For [song replays](CONTRIBUTING.md#replaying-songs), confirm that
  [`MatchReplayTest.replay`](app/src/test/java/com/astrovm/crosstune/MatchReplayTest.kt)
  ran. Missing `MATCHCHECK_DIR` or `replay.json` skips the test. Use a fresh
  label and check for `replay-LABEL.json`. With `--both`, check both
  `replay-LABEL-up.json` and `replay-LABEL-down.json`. Compare each mode with
  its baseline on `main`. Keep captured service responses out of Git.

## Before opening a PR

- When data leaves the device or changes destination, check the
  [disclosures for the app, site and extension](CONTRIBUTING.md#design-and-privacy).
- For [Japanese readings](CONTRIBUTING.md#japanese-readings), check which
  `golden:` lines the PR needs. When accepting a changed row, use the old kana.
- Keep the **Missed mutants** title intact. The [weekly report](scripts/mutants-post.sh)
  finds the open issue by title. The [live matcher](.github/workflows/live-matcher.yml)
  and [sung readings](.github/workflows/live-sung-readings.yml) jobs find their
  issues by a marker and replace the body. Put follow-ups in comments.

## Before merging

[Pages](.github/workflows/pages.yml) publishes changes under `docs/` on `main`.
Edit [the site sources](CONTRIBUTING.md#releasing) and rebuild. A new
[extension version](CONTRIBUTING.md#browser-extension) on `main` triggers
store submissions wherever credentials are configured.
