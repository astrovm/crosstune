# Main thread lateness while a music app plays

`MainLatenessCheck` measures how late a 1 s timer on the dev app's main thread fires while another app plays (Issue #1370). It runs in the dev app's process. It starts the followers of what plays that the app has with a song's player open: the screen's, the play queue's and the sleep timer's. Each collects on the main thread, as in the app. Then it waits 1 s on the main thread, again and again, and records how late each wait ended.

It plays nothing and sends nothing. It changes no setting.

## Run it

1. Hold the device lock: `python3 scripts/devicelock.py take samsung --who "lateness check" --minutes 15`.
2. Build both APKs. The runner is a probe, so `--dirty` lets it build with a fix not yet committed:

   ```bash
   scripts/device-check-build.sh --dirty MainLatenessCheck latenesscheck
   ```

3. Install them with the SDK adb and the phone's serial. Check the hashes in `build/latenesscheck/sha256.txt` first.

   ```bash
   adb -s "$ANDROID_SERIAL" install -r build/latenesscheck/app-debug.apk
   adb -s "$ANDROID_SERIAL" install -r build/latenesscheck/app-debug-androidTest.apk
   ```

4. Allow Crosstune Dev's notification access in Android's settings, if it isn't allowed.
5. Play a song in Spotify with Spotify in front. Crosstune Dev stays behind it.
6. Run the check for 30 waits:

   ```bash
   adb -s "$ANDROID_SERIAL" shell am instrument -w -e seconds 30 \
     com.astrovm.crosstune.dev.test/com.astrovm.crosstune.MainLatenessCheck
   ```

   Add `-e flows off` for a run without the followers: the phone's own lateness, to compare with.
7. Uninstall the test APK and release the lock:

   ```bash
   adb -s "$ANDROID_SERIAL" uninstall com.astrovm.crosstune.dev.test
   python3 scripts/devicelock.py release samsung --who "lateness check"
   ```

`am instrument` restarts the dev app's process, so an open Crosstune Dev starts over.

## Compare with main

The same check on `main` gives the number before the fix. `main` has no `MainLatenessCheck`, so the build script copies this checkout's runner into a checkout of `main`. The app's code is `main`'s alone. `build/latenesscheck-main/head.txt` names the commit and the runner's SHA-256.

```bash
git fetch origin main
scripts/device-check-build.sh --at origin/main MainLatenessCheck latenesscheck-main
```

Install `build/latenesscheck-main/app-debug.apk` and `build/latenesscheck-main/app-debug-androidTest.apk` as in step 3, and run steps 4 to 6 again. Then install the fix's APKs again for the next run.

## Read it

The result has these values:

1. `app`: the app that plays, by package.
2. `flows`: `on` with the followers, `off` without.
3. `updates`: how many times the app updated its session during the waits. Spotify updates about 4 times a second while it plays.
4. `median_late_ms` and `max_late_ms`: how late the waits ended, in milliseconds.
5. `late_ms`: each wait's lateness, in order.
6. `said`: how many times each follower said what plays during the waits counted, not counting the first wait, when each says it once as it starts. Empty with `flows` `off`.
7. `summary`: the lateness and the update count in one line.
8. `within_100_ms`: true when every wait ended at most 100 ms late, and something was measured.
9. `error`: why the check failed, if it did.

The check fails with `INSTRUMENTATION_CODE` 1 when it measured nothing: `updates` is 0, or a follower of where the song is (`screen now playing`, `screen follow` or `timer follow`) said nothing during the waits counted. The lateness is then the phone's own, not the app's. Check that the song plays and that notification access is allowed, and run it again. The other followers say only that what plays changed, so while one song plays on, they say 0 times, and that is no failure.

The check passes when `within_100_ms` is true and `INSTRUMENTATION_CODE` is 0, with Spotify playing in front and `updates` near 4 a second. Before the fix, on a Samsung SM-S908E with Spotify 9.2.2, a 1 s timer fired 1.26 to 3.40 s late, with a median of 2.66 s.

## Limits

1. The followers are the ones the app has with a song's player open. The app's screens add their own work on the main thread, which this check doesn't have.
2. It doesn't show which reads the main thread spent its time on. A Perfetto trace does.
