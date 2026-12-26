# Architecture

This page describes `main`. The app's design rules are in [design and privacy](../CONTRIBUTING.md#design-and-privacy).

## Parts

| Part | Path | Entry point | Guide |
| --- | --- | --- | --- |
| Android app | `app/` | `MainActivity` builds `MainViewModel`, which owns `UiState`. Screens call `ScreenActions`. | [Building](../CONTRIBUTING.md#building) |
| Baseline profile | `baselineprofile/` | `BaselineProfileGenerator`, on a device | [Checks](../CONTRIBUTING.md#checks) |
| Gradle test tools | `tools/pitest-changed-lines/`, `tools/work-count/` | Gradle projects `:pitest-changed-lines` and `:work-count` | [Checks](../CONTRIBUTING.md#checks) |
| Browser extension | `extension/` | `extension/src/background.ts`, `extension/src/content.ts`, `extension/src/panel.ts` | [extension/README.md](../extension/README.md) |
| Report Worker | `report/` | `worker.js`. `forward.js` is a second Worker for old app versions. | [Reports](../CONTRIBUTING.md#reports) |
| Website | `site/` | `scripts/build-site.py` writes `docs/` | [Releasing](../CONTRIBUTING.md#releasing) |
| Store listing | `fastlane/metadata/android/` | `.github/play/play.sh` sends it to Google Play | [Releasing](../CONTRIBUTING.md#releasing) |
| Scripts | `scripts/` | Each folder has a header or a README | [Other tools](../CONTRIBUTING.md#other-tools) |
| Native code | `third_party/` | Git submodules, built by Gradle | [Native dependencies](../CONTRIBUTING.md#native-dependencies-and-licenses) |

## Who decides what in the app

All files are in `app/src/main/java/com/astrovm/crosstune/`.

| Decision | Owner |
| --- | --- |
| What a pasted or shared text points at | `MusicLinks.kt` |
| The name and artist of a linked item | `LinkResolver.kt` |
| Whether two names are the same song | `SongNames.kt` |
| The direct match in a destination, or none | `ExactMatcher.kt` |
| Where an item opens | `Destinations.kt`, `Frontend.kt` |
| The lyrics of a song | `LyricsFinder.kt` |
| Translations and readings | `Translator.kt`, `Readings.kt` |
| Which screen shows | `CrosstuneScreen.kt` |

## Cross-client impact

The extension has its own copy of the app's logic in TypeScript. A change to one side needs a check of the other side. Keep the differences that each file header lists.

| App | Extension |
| --- | --- |
| `MusicLinks.kt` | `extension/src/links.ts` |
| `LinkResolver.kt` | `extension/src/resolver.ts` |
| `MetadataParsers.kt` | `extension/src/parsers.ts` |
| `SongNames.kt` | `extension/src/names.ts` |
| `ExactMatcher.kt` | `extension/src/matcher.ts` |
| `Destinations.kt` | `extension/src/destination.ts` |
| `LyricsFinder.kt` | `extension/src/lyrics.ts` |
| `Translator.kt` | `extension/src/translation.ts` |
| `Readings.kt` | `extension/src/readings.ts` |

Other places that must change together:

- Privacy text: the README, each `site/strings/` file, each `fastlane/` description and the extension's store disclosures. The list is in [design and privacy](../CONTRIBUTING.md#design-and-privacy).
- The app's service logos: the website reads them from `app/src/main/res/drawable/`. Run `python3 scripts/build-site.py` after a change.
- Regex behavior: tests run on the JVM and the app runs on Android's ICU. See `phoneRegex` in [checks](../CONTRIBUTING.md#checks).

## Generated and external files

- `docs/` is build output. Do not edit it by hand. CI fails when it differs from what `scripts/build-site.py` makes.
- `app/src/main/generated/baselineProfiles/` comes from a device run.
- `third_party/projectm` and `third_party/whisper.cpp` stay untouched. `app/src/main/cpp/patch.cmake` patches a copy in the build folder.
- Many tables in `app/src/main/resources/` and `app/src/test/resources/` come from scripts. Find the script in [CONTRIBUTING.md](../CONTRIBUTING.md) before you edit a table.

## Merges that publish

These changes have an effect outside the repository when they reach `main`.

| Change on `main` | Effect |
| --- | --- |
| A change in `docs/` or `.github/workflows/pages.yml` | The Pages workflow publishes the website. |
| A new `version` in `extension/package.json` | The extension release workflow sends it to each store with configured keys. |
| A tag `vX.Y.Z` | The Release workflow signs and publishes the app. See [releasing](../CONTRIBUTING.md#releasing). |

The report Worker deploys by hand only. See [reports](../CONTRIBUTING.md#reports).
