# Session reads per update (Issue #1370)

Branch: `fix/session-reads`, from `main` at d7915a9. Last commit 423ba19. No PR is open.

## Summary

One media session update now costs one read of the sessions for all the app's followers of what plays. Before, each follower read every session again for each update. The cover picture is read only when the session says new metadata.

In `SessionReadsTest`, one Spotify state update with 3 playbacks and 7 flows collecting reads this:

| Call into Android | `main` | `fix/session-reads` |
|---|---|---|
| `getActiveSessions` | 4 | 1 |
| `getMetadata` | 36 | 2 |
| `getPlaybackState` | 45 | 2 |
| `getPlaybackInfo` | 0 | 0 |
| `MediaMetadata.getBitmap` | 4 | 0 |

The 2 metadata and 2 state reads are one for each of the 2 sessions (Spotify and a paused YouTube Music).

A new song (one `onMetadataChanged`, its cover save held until the count) reads this:

| Call into Android | `main` | `fix/session-reads` |
|---|---|---|
| `getActiveSessions` | 4 | 1 |
| `getMetadata` | 37 | 2 |
| `getPlaybackState` | 43 | 2 |
| `getPlaybackInfo` | 0 | 0 |
| `MediaMetadata.getBitmap` | 4 | 1 |

`getPlaybackInfo` is 0 in both because the phone sounds in the test, and a route is read only while it is silent. The `SessionReadsTest` direct test shows that a route is read once in an update too.

## What changed

1. **`SessionReads.kt` (new): `SharedSessions`.** The app has one Android callback for each session, and one sessions listener. Before, each follower registered its own. It tells each follower's own callback, in the order they started to listen. It skips a follower that stopped while another was told, as Android does after `unregisterCallback`. When Android gives a new controller object for the same session, the callback moves to the newest one. There is one per app (`SharedSessions.of(context)`), like `PlaybackCovers.shared`.
2. **`SessionReads.kt` (new): `SessionReads.together`.** Each update is told inside `together`. In it, each session's metadata, playback state, route and queue, the list of sessions, each app's label and each cover are asked of Android once and then shared. The values live only until the update is told, on the thread that asked. So nothing is read any later than before. `metadataNow` and `playbackStateNow` are the shared reads of `metadata` and `playbackState`.
3. **`PlaybackCovers.kt`: `of(said, session, name, picture)`.** It takes the picture out of the metadata only when the session said new metadata since its picture was read last. `SharedSessions.said(token)` numbers the metadata a session says. While no follower listens to a session, it can't tell, so the picture is read as before. Before, each follower took the picture out of each metadata read. On Android 13 and later, that makes the bitmap again (`MediaMetadata.createFromParcel` and `getBitmap` in the trace).
4. **`AppModes.kt`: `SessionModes.lets`** reads `playbackStateNow`.
5. **`MainLatenessCheck.kt` (new)** and **`scripts/latenesscheck/README.md` (new):** the device check (see below). `CONTRIBUTING.md` lists it with the other device checks.
6. **Tests:**
   1. `CountedReads.java` (new) shadows count the calls into Android's session service. Like Binder, each `getMetadata` gives a new copy with a new picture.
   2. `SessionReadsTest.kt` (new) has the two counting tests above. Both fail on `main`. It also has direct tests of `SharedSessions` and `SessionReads`.
   3. `PlaybackTest.kt`: 3 tests took one follower's callbacks out of the controller's callback list, to make one follower miss an update. With one shared callback, that list has only the shared one, so they now get each follower's own callbacks through `SharedSessions.listening(controller)`. These tests are `clockEvidenceKeepsALateCallbacksOriginalSession`, `aFollowerThatHeardNeitherAdEndStillTakesTheSongsOwnStart` and `twoAdEndsRetimingAFollowerThatMissesTheFirstRestart`. What they check did not change.

## Changed functions in `Playback.kt`

This list is for the overlap with PR #1342 (`fix/spotify-ads`).

Most of the changed lines are a rename: `metadata` to `metadataNow` and `playbackState` to `playbackStateNow`, where a controller is read. Code changes are in:

1. `MediaSessionPlayback`: new field `shared` (`SharedSessions.of(context)`).
2. `followSession`: it registers and unregisters through `shared.listen`, `shared.stopListening`, `shared.listenForSessions` and `shared.stopListeningForSessions`, not through Android. `pick` runs inside `SessionReads.together`.
3. `changes`: the same registration change. `update()` reads inside `SessionReads.together`.
4. `unregisterQueues`: `shared.stopListening`.
5. `activeSessions`: `SessionReads.active`.
6. `labelOf`: `SessionReads.label`.
7. `route` (the `MediaController` extension): `SessionReads.route`.
8. `ownCover`: a `containsKey` check, `SessionReads.cover` and the new `PlaybackCovers.of` that reads the picture only when it has to.
9. `unnamed`, `plays` and `upNext`: `SessionReads.queue(controller, queueOf)`.

The rename touches these functions too: `watchQueue`, `metadataArrived`, `playsUnmovableAd`, `stateArrived`, `clockMatches`, `expireQueueWaits`, `appFor`, `has`, `whatPlays`, `firstPlayingApp`, `playingApps`, `named`, `ended`, `playing`, `said`, `following`, `isVideo` and `leftBehind`.

## PlayGoldenTest

`PlayGoldenTest` passes with the golden file from `main`, unchanged. No scene changed: what `MediaSessionPlayback` plays first and follows is the same for each scene in `PlayScenes.kt`.

## Checks run

1. `:app:testDebugUnitTest` for `SessionReadsTest` (6), `PlaybackTest` (303), `PlayQueueTest` (41), `PlayGoldenTest` (1) and `MainViewModelTest` (245): all pass.
2. `./gradlew :app:ci --continue --max-workers=2` on 423ba19: BUILD SUCCESSFUL in 18m 57s. All unit tests pass, application line coverage is 100%, and Kover, lint, detekt and the APKs pass. An earlier run failed only on detekt (`CyclomaticComplexMethod` in `followSession`). The second commit fixed it with no new baseline entry.
3. `scripts/device-check-build.sh --dirty MainLatenessCheck latenesscheck`: failed in this sandbox, before it reached the app. The Gradle wrapper in the box container could not download Gradle: `PKIX path building failed`, because the container does not trust this sandbox's HTTPS proxy. This is a sandbox limit, not a fault in the script. I built the same two tasks directly: `:app:assembleDebug` and `:app:assembleDebugAndroidTest -PcrosstuneTestRunner=com.astrovm.crosstune.MainLatenessCheck`. Both built, and the test APK's manifest names `com.astrovm.crosstune.MainLatenessCheck` as its instrumentation.

Maven Central answered HTTP 429 to this sandbox, so Gradle ran with an init script outside the repo. The script points it at Google's mirror of Maven Central. The repo's build files did not change.

## Behavior notes

1. In one update, every follower sees the same values for a session. Before, each follower read a little later than the one before. On a phone, these reads were milliseconds apart.
2. All followers are told in one main-thread message, not one message each. Followers still run in the same order.
3. A follower that stopped listening is not told a late update. Android drops these too, after `unregisterCallback`.
4. If a session changes its cover but keeps the same title, artist, album, media ID and URI, and says no new metadata, the old cover stays while a follower listens to it. Before, the same happened for a new picture object. It differed only for a picture taken away. Now, while no follower listens, the picture is read as before.

## Not checked

1. **The device check was not run.** This sandbox has no phone or emulator. The target "a 1 s delay fires within 100 ms while Spotify plays, with Crosstune behind Spotify" is not verified. Issue #1379 tracks it, with the steps.
2. **Real Binder behavior.** The tests count reads through Robolectric shadows that act like Binder (a new metadata copy and picture for each read). They do not measure time. Whether the lateness drops below 100 ms is a guess until the device check runs.
3. **Other per-follower reads.** A saved cover file and a queue deadline still make each `changes` follower read every session on its own. This happens about once a song, not 4 times a second. Issue #1378 tracks it.
4. **Main-thread work outside the reads.** The app's screens add their own work on the main thread, and the check does not include it.
