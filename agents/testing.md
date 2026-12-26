# Testing

[Checks](../CONTRIBUTING.md#checks) explains each check. This page gives the shortest route and the traps.

Status: each command and path here was resolved against the source of `main` at `bb3fcd490`. "inspected" means read in the source, not run. No command on this page was executed for this guide.

## Entry point

- `./gradlew` is the Gradle wrapper. It needs the Android SDK and a JDK. See [building](../CONTRIBUTING.md#building).
- [`scripts/gradle-box/gradle-box.sh`](../scripts/gradle-box/gradle-box.sh) is the container wrapper. It takes the same arguments as `./gradlew`. It needs Podman, Python 3 and an Android SDK. `tools/` holds two Gradle projects, not a wrapper.
- Fetch the submodules first: `git submodule update --init --recursive`.

Gradle Box facts from its header:

- Builds wait in line for memory. A wait is normal and is not a hang.
- With no Android SDK it prints `gradle-box: no Android SDK at PATH` and exits with 1.
- `GRADLE_BOX_MEMORY` sets the GiB for one build. The default is 16. A few test classes need 7. `:app:ci` holds about 13.

## Fast check

Run the check for the part you changed.

| Part | Command | Status |
| --- | --- | --- |
| Android, one test class | `scripts/gradle-box/gradle-box.sh :app:testDebugUnitTest --tests '*MusicLinksTest'` | inspected |
| Extension | `cd extension && npm ci && npm run typecheck && npm test` | inspected |
| Report Worker | `node --test "report/*.test.mjs"` | inspected |
| Scripts | `python3 scripts/unittests.py` | inspected |
| Website | `python3 scripts/build-site.py`, then `git diff --exit-code -- docs/` | inspected |

## Full check

| Scope | Command | Status |
| --- | --- | --- |
| All Android checks | `scripts/gradle-box/gradle-box.sh :app:ci` | inspected |
| The full matcher matrix | add `-PmatcherFull` to `:app:testDebugUnitTest` | inspected |
| The full fuzz tests | add `-PfuzzFull` to `:app:testDebugUnitTest` | inspected |
| Growth of work with input length | `scripts/gradle-box/gradle-box.sh :app:growthTests` | inspected |
| Mutation tests on changed lines | `python3 scripts/mutants.py --gradle scripts/gradle-box/gradle-box.sh` | inspected |
| Python lint and ShellCheck | see [checks](../CONTRIBUTING.md#checks) | inspected |

`:app:ci` runs the unit tests with the coverage gate (100% lines, 88% branches), the growth tests, the notices check, lint, detekt, and the debug and release builds. It does not run the full matcher matrix or the full fuzz tests. CI runs those in separate jobs.

## Expected observations

- JUnit results: `app/build/test-results/testDebugUnitTest/TEST-CLASS.xml`, where CLASS is the full class name.
- Coverage: `app/build/reports/kover/reportDebug.xml`.
- The console shows failed tests only. It does not show a skipped test.
- A thread that dies on an exception fails the Gradle task, even when each test passed.

## Skipped-test traps

A green run does not prove that these ran. Read the `skipped` count of the `testsuite` element in the result file.

| Test | Runs only when | A green run without it proves |
| --- | --- | --- |
| `MatchReplayTest.replay` ([line 104](../app/src/test/java/com/astrovm/crosstune/MatchReplayTest.kt)) | `MATCHCHECK_DIR` names a folder with `replay.json` | Nothing about matching |
| `SyncReplayTest.replay`, `SyncSetTest.findTheSet` | `scripts/syncreplay/syncreplay.py` asks for a replay | Nothing about lyrics timing |
| `LiveChordSweepTest.sweep` | `LIVE_CHORDS=1`. It uses the live network. | Nothing about live chord sites |
| `MatcherCasesTest`, matrix and made-up searches | One case in 20 by default. All with `-PmatcherFull`. Skipped in a mutation run. | A sample only |
| Fuzz tests (`Fuzz.kt`), `TitlesAgainstMainTest` | One case in 20 by default. All with `-PfuzzFull`. | A sample only |
| `LongTitlesTest`, `LongPagesTest`, `LongSheetsTest` | Growth is judged in `:app:growthTests` only | Nothing about growth |
| File descriptor checks in `UniDicTest` and `HttpTest` | `/proc/self/fd` exists, as on Linux and in Gradle Box | Nothing about open files elsewhere |
| Tests in `shots`, `songcheck`, `notices` | Their own tasks: `:app:shots`, `:app:songCheck`, `:app:notices` | Nothing about them |

### MatchReplayTest: a skip or a real run

No workflow sets `MATCHCHECK_DIR`. So `replay` skips in CI and in a plain `:app:ci` run, and the run is still green.

The fixtures are service answers kept outside Git. Make them with `scripts/matchcheck/collect.py`, then run:

```bash
python3 scripts/matchcheck/replay.py prepare OUT
python3 scripts/matchcheck/replay.py run OUT LABEL
python3 scripts/matchcheck/replay.py table OUT LABEL --against main
```

Status: inspected. `run` sets `MATCHCHECK_DIR` and starts the test through Gradle Box with `--rerun`.

Signs of a skip:

- `TEST-com.astrovm.crosstune.MatchReplayTest.xml` has `skipped="1"` on its `testsuite` element. No other test in the class can skip.
- `OUT` has no new `replay-LABEL.json`.

Signs of a real run:

- The same file has `skipped="0"`.
- `OUT/replay-LABEL.json` is new. With `--both`, the files are `replay-LABEL-up.json` and `replay-LABEL-down.json`.
- `OUT/missing-proofs.json` and `OUT/missing-aliases.json` are new.

Three more traps:

- The test writes what each song opens. It does not judge it. The result is the `table` output against `main`.
- A probe run (`--probe`) with queries that differ from the app's stops early. It writes `app-queries.json` only and passes.
- Without `--rerun`, Gradle can reuse an old result, because it does not see the fixtures change.

## Checks that CI cannot make

- A pull request that changes only docs, the site, the store text, the report Worker, the extension or some scripts skips the app's jobs. The `CI / Required` check accepts skipped jobs. Green then says nothing about the app.
- The **Mutants** workflow is outside the required checks. It can pass with live mutants. Read its comment.
- CI cannot run `readingsaudit.py lines`, because the songs' lines are not in Git. The `golden: lines checked` line in a pull request body is the author's word. See [Japanese readings](../CONTRIBUTING.md#japanese-readings).
- The extension tests in CI use recorded answers. `npm run e2e` and `npm run e2e:firefox` need the network and run by hand. See [extension/README.md](../extension/README.md).

## Device-only checks

No CI job starts an emulator or a device. These need one:

| Check | Needs | Guide |
| --- | --- | --- |
| Runners in `app/src/androidTest/`, built by `scripts/device-check-build.sh RUNNER NAME` | A phone or an emulator | [Device checks](../CONTRIBUTING.md#device-checks) |
| `:app:generateBaselineProfile` and `StartupBenchmark` in `baselineprofile/` | An English device with Android 9 or newer | [Checks](../CONTRIBUTING.md#checks) |
| `scripts/titlefuzz/baseline.py`, which makes main's title readings | The `crosstune-phone` emulator | [Checks](../CONTRIBUTING.md#checks) |
| `scripts/regextable/regextable.py probe` and `patterns` | The newest emulator and Android 8 | [Checks](../CONTRIBUTING.md#checks) |
| `scripts/perf/perf.py`, `scripts/contrast/contrast.py` | A phone | [Checks](../CONTRIBUTING.md#checks), [recording the app](../CONTRIBUTING.md#recording-the-app) |
| `scripts/syncreplay/syncreplay.py phone ID` | A phone with the dev app | [Replaying songs](../CONTRIBUTING.md#replaying-songs) |
| Screen states, font size, themes, TV remote focus | A phone and a TV device | [Device checks](../CONTRIBUTING.md#device-checks) |
| Practice clock evidence in real music apps | A phone with the real apps. A made-up media session does not count. | [Practice clock evidence](../CONTRIBUTING.md#practice-clock-evidence) |

The emulator profiles are in [`scripts/emulator/`](../scripts/emulator/README.md). `python3 scripts/emulator/emulator.py check` shows what each profile still needs (inspected).

The screenshots are not device-only. `scripts/shots/shots.py` draws them with Robolectric.
