---
name: verify-crosstune
description: Verify Android playback, ad transitions, lyrics timing and the browser extension in Crosstune. Choose a fixture and distinguish a replay from a live player check.
---

# Verify Crosstune

Start at the checkout root. Pick the affected rows below. For a regression, use the same input on the base and the fix. Record the revision, test name, expected and observed behavior and any skips. Keep recordings, lyrics and personal playback data out of the report.

## Android playback and lyrics

Follow [Android setup](../../../CONTRIBUTING.md#building). Run the focused tests before the [full checks](../../../CONTRIBUTING.md#checks).

```sh
./gradlew :app:testDebugUnitTest --tests '*PlaybackTest' --tests '*LyricsSyncTest'
```

Read the current run's XML in `app/build/test-results/testDebugUnitTest/`. Check that the relevant cases ran and passed. A second filter can still match when the first misses.

| Change | Case to check | Expected result |
| --- | --- | --- |
| Pause while the queue changes | `PlaybackTest.aPauseDuringTheQueueWindowDoesNotMoveAfterItStopped` | The clock stays still after a repeated pause and advances on resume. |
| Skipping a YouTube Music ad | `PlaybackTest.skippingAYouTubeMusicAdForgetsItsLengthAndStartsFromTheSongsOwnClock` | Buffering keeps the ad flag. Playback clears it, starts on the song clock and retains only the song's duration. |
| Moving a timed line | `LyricsSyncTest.aLineTimedWordByWordMovesWithItsWords` | Moving the line three seconds later shifts both words by three seconds and preserves their spacing. |

For a bug in **Android session selection or controls**, use the [device fixture](../../../scripts/playcheck/README.md#sessions-without-an-artist) on a dedicated test device. Check the matching and nonmatching sessions. These fixtures simulate metadata. Report a specific music app as unverified until tested with that app.

For **drift against singing**, use a prepared recording from [Replaying songs](../../../CONTRIBUTING.md#replaying-songs). Run `python3 scripts/syncreplay/syncreplay.py run ID` with its recording ID. Compare the same sung lines and offsets. Without prepared data, report replay pending. Running `SyncReplayTest` alone can skip its only case. Use the dev log for phone timing because screenshots can lag.

## Browser extension

Keep the full checkout. Store disclosure tests read the root README and site translations. Use [the extension's Node version](../../../extension/README.md). In a fresh checkout install the locked packages and Playwright's Chromium. Rebuild before checking the panel.

```sh
cd extension &&
npm ci --ignore-scripts && npx playwright install chromium &&
npm test && npm run build && npm run e2e:panel
```

1. Check the unit test totals and the final panel state count. Require the affected steps to pass. Screenshots in `dist/panel-shots/` can survive a failed run.
2. For sync, the simulated player advances to 15.4 seconds and the panel highlights line two. During an ad, the title stays on the song and no new lyrics lookup starts.
3. The [panel harness](../../../extension/scripts/e2e-panel.mjs) supplies recorded responses and toggles connectivity. Chromium must start online. In an isolated container use an internal bridge with no external access. Loopback alone can make the first lookup appear offline.
4. For link routing, `npm run e2e` and `npm run e2e:firefox` need internet access. Firefox also needs geckodriver. Check that the Spotify link opens a YouTube Music song and Back stays on Spotify. Confirm the recording separately if matching changed. The scripts check the URL pattern, not the song identity.

When a command, fixture or observable changes, rerun that path and update its row with the same change.
