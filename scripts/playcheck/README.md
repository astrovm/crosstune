# Playback checks

`scripts/main-golden.sh play` records the main branch's answers to the scenes in `PlayScenes.kt`. `PlayGoldenTest` compares the current answers with that file and its explicit correction rules.

## Sessions without an artist

`ArtistlessPlaybackCheck` creates temporary Android media sessions with invented names. It checks the real session selection, follower and transport controls. It makes no sound, opens no music app and sends no network request. A matching session must receive seek and pause. A different title must receive neither command.

1. Hold the test device lock. Back up the stopped AVD and verify the copy before starting it. Restore that copy after the check.
2. Commit the candidate, then build the dev APK and the test APK separately with `scripts/device-check-build.sh ArtistlessPlaybackCheck playcheck`. It records their hashes and commit in `build/playcheck/`.
3. Verify both APK hashes. Install them with the SDK adb and an explicit test-device serial. The runner refuses the production package.
4. Open the dev app with the pinned command from `device_open`. Allow notification access through Android's settings. Set media volume to zero.
5. Run the fixture. Set `ANDROID_SERIAL` to that test device first:

   ```bash
   "$HOME/Android/Sdk/platform-tools/adb" -s "$ANDROID_SERIAL" shell am instrument -w \
     com.astrovm.crosstune.dev.test/com.astrovm.crosstune.ArtistlessPlaybackCheck
   ```

6. Read each JSON case. `selected`, `followed` and `controls` must agree with `expected`. Require all fourteen `passed` fields and `INSTRUMENTATION_CODE: 0`. A baseline run that selects a partial title must fail.
7. The runner releases every session in `finally`. Remove the test APK, close the Device panel, stop the emulator, restore and verify the AVD, delete the private backup and release the lock.

The runner tests Android's session APIs. It does not prove how each music app fills its metadata fields.

## Radio titles

`radio_fixtures.py OUT` makes four invented local songs whose titles end with each separator a radio puts after a title (`-`, `–`, `—`, `- Live`), and a playlist, `OUT/radio.m3u`, to open in VLC at media volume zero. Crosstune must show Radio Fixture for the first three and Radio Fixture - Live for the fourth. It needs ffmpeg.

## What an app's session says

`SessionLogCheck` logs every key one app's media session says, each time it changes: its metadata, its state, its actions, its own buttons and its extras. It only reads, so it makes no sound and presses nothing. Use it to see what an app publishes that the tests can't know. It showed that Spotify's free plan marks each ad with `android.media.metadata.ADVERTISEMENT` (Issue #1323).

1. Hold the device lock, and set every stream's volume to 0.
2. Build both APKs with `scripts/device-check-build.sh SessionLogCheck sessionlog`, verify their hashes, and install them. The dev app needs notification access.
3. Start the log, then the run, here for ten minutes of Spotify:

   ```bash
   "$HOME/Android/Sdk/platform-tools/adb" logcat -s SessionLog:I > session.log &
   "$HOME/Android/Sdk/platform-tools/adb" shell am instrument -w -e app com.spotify.music -e seconds 600 \
     com.astrovm.crosstune.dev.test/com.astrovm.crosstune.SessionLogCheck
   ```

4. Each line is JSON. A line longer than logcat takes comes in numbered parts, `1/2 …` and `2/2 …`: join them. The position isn't logged again as it moves on, only when the app says something new.

What a session says can be a person's own listening: keep the log in the agent cache, out of the repo.
