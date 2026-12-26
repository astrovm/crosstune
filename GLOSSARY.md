# Glossary

Terms as the code and the guides use them. Each row names the source that defines the term.

| Term | Meaning | Do not confuse with |
| --- | --- | --- |
| Source | The service a link comes from. `MusicService.canBeSource` in [`MusicService.kt`](app/src/main/java/com/astrovm/crosstune/MusicService.kt). | A destination. Amazon Music and Qobuz are never a source. |
| Destination | Where Crosstune opens an item: a built-in service, a frontend or a custom URL. `Destination` in [`Destinations.kt`](app/src/main/java/com/astrovm/crosstune/Destinations.kt). | The app the link came from. |
| Item | A track, album, artist or playlist. `ItemType` in `MusicService.kt`. | "Song". User text says "song" for a track only. |
| Direct match | The same item, found in the destination. See [supported links](GUIDE.md#supported-links). | "Exact". It is the same thing. Code and tests say exact, as in `ExactMatcher`. |
| Search | The fallback when there is no confident match. It opens the destination's results for the title and artist. | A failure. A search is the correct result for an uncertain match. |
| Frontend | Another app or website for a service, such as Invidious or Piped. [`Frontend.kt`](app/src/main/java/com/astrovm/crosstune/Frontend.kt). | The user interface. |
| Edition | The clean or the explicit variant of a release. See [how matching works](GUIDE.md#how-matching-works). | An edition tag in a title, such as "(Deluxe)". A take. |
| Take | What a title tag says a recording is when it is not the studio one: live, karaoke, remix. `Take` in [`Takes.kt`](app/src/main/java/com/astrovm/crosstune/Takes.kt). | An edition. |
| Recording | One specific audio of a song. An ISRC names a recording. A barcode names an album release. | A song, which can have many recordings. |
| Store | An Apple storefront country, as in "the US store". | Google Play and the browser stores, as in "store listing" (`fastlane/`, `extension/store/`). |
| Reading | How a written word is said, such as the kana for a kanji. `Reader` in [`Readings.kt`](app/src/main/java/com/astrovm/crosstune/Readings.kt) is the source of a reading. | To read a file or a title. The guides use "reads" for that too. |
| Timed line | A lyric line with a known time in the song. A line stays untimed until a timing sheet matches it or Crosstune hears it. `LyricLine` in [`SyncedLyrics.kt`](app/src/main/java/com/astrovm/crosstune/SyncedLyrics.kt). | `SyncedLyrics`, which reads the LRC text format `[01:02.34] A line`. |
| Report | JSON that a person or the app sends to the Worker in `report/`. The kinds are `user`, `found` and `kept` in [`worker.js`](report/worker.js). | A test report or a coverage report. |
| Dev app | The debug build, "Crosstune Dev", `com.astrovm.crosstune.dev`. It installs beside the release. | A separate product. |
| Gradle Box | [`scripts/gradle-box/gradle-box.sh`](scripts/gradle-box/gradle-box.sh). It runs `./gradlew` in a Podman container. The guides also say "build box" or "the box". | The Gradle wrapper `./gradlew`. |
| Main's answers | Committed files with what `main` returned, such as `app/src/test/resources/matcher-matrix-main.tsv.gz`. Tests compare a branch with them. Also "golden". | Expected values written by hand. |
| The lock | [`readings-golden.tsv`](app/src/test/resources/com/astrovm/crosstune/readings-golden.tsv) and the `golden:` lines in a pull request body. See [Japanese readings](CONTRIBUTING.md#japanese-readings). | A file lock. |
| Audit folder | A local cache outside Git with the songs' lines for `scripts/readingsaudit/readingsaudit.py`. Its header names the location. | A security audit. |
| `docs/` | The built website, published at crosstune.cc. `scripts/build-site.py` makes it from `site/`. | Documentation. The guides are in the repository root and in `agents/`. |
