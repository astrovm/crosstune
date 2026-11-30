# Matcher cases: Issues #1355, #992, #983 and #945

Branch `fix/matcher-cases`, head `4481be428e7361b6d0508090e7a19d51fa617a88` (one commit on `origin/main` `120956a6`).

## 1. Result per issue

1. **Issue #1355: fixed.** Commit `4481be42`. A new test fails on `main` ("expected:<null> but was:<…video000000>") and passes on the branch. `MatcherCasesTest -PmatcherFull` gives byte-identical answers on `main` and on the branch.
2. **Issue #992: open, partly fixed on `main` before this work.** Of its 20 `knownWrong` cases, 13 now open another row and 3 open nothing on `main` (the test's `CHANGED` map). 4 still open `main`'s wrong row: "plain video", "plain video with no lengths", "plain video's length unknown", "2 first in its own script". No new evidence fixes them: a store name in Japanese changes none of these 4.
3. **Issue #983: open, partly fixed on `main` before this work.** Of its 24 `knownWrong` cases, 6 now open another row and 10 open nothing on `main`. 8 still open `main`'s wrong row: "7 own video", "7 tv", "2 own after", "4 雨 飴", "issue kimini mune kyun", "945 other song", "945 other song asked", "f1 two songs". A store name in Japanese fixes 1 of the 8 ("f1 two songs") but breaks 270 right matrix cells.
4. **Issue #945: open.** Targets 1 and 2 are met on `main` (`ExactMatcherTest`: "Canción Falsa" and the karaoke row open nothing). Target 3 is kept. The third row of its table, `魂のルフラン` for "A Cruel Angel's Thesis", still opens. It still opens when Japan's store name `残酷な天使のテーゼ` is known. A home-store search finds that name for the real song (measured), but only a rule that rejects a row by its name would use it, and that is the "known title only" rule that PR #1197 broke.

## 2. What I measured

Each item says if it is a measurement or an inference.

### 2.1 The matcher harness, `origin/main` against the branch (measured)

Command, run once in a worktree of `origin/main` and once on the branch:

```bash
./gradlew :app:testDebugUnitTest --tests '*MatcherCasesTest*' -PmatcherFull
```

| | `origin/main` `120956a6` | branch `4481be42` |
|---|---|---|
| Tests, failures | 53, 0 | 53, 0 |
| Build time | 13 min 37 s (with compile) | 12 min 31 s (warm compile) |
| `matcher-matrix-now.tsv` (82,894 lines) | | identical to `main` |
| `matcher-fuzz-now.tsv` (4,000 lines) | | identical to `main` |
| `matcher-right-losses-now.tsv` | | identical to `main` (empty) |
| "Main -> now" counts the test prints | | identical to `main` |

The counts both runs print against the stored answers (`matcher-matrix-main.tsv.gz`), signed out:

| Cells, signed out | count |
|---|---|
| right → right | 37,253 |
| wrong → right | 317 |
| wrong → nothing | 9,924 |
| wrong → wrong | 30,763 |
| nothing → nothing | 4,637 |
| different wrong row | 270 |
| right → wrong, right → nothing | 0 |

| Made-up searches, signed out | count |
|---|---|
| right → right | 293 |
| right → nothing | 10 |
| wrong → right | 47 |
| wrong → nothing | 462 |
| wrong → wrong | 1,055 |
| nothing → nothing | 2,051 |

1. The #1355 change alters no matrix cell and no made-up search. So I did not rewrite `matcher-*-main.tsv.gz` or `matcher-snapshot.tsv.gz`. Inference: the matrix and the made-up searches have no case where a guest's name is written inside a row's longer artist name.
2. The stored answers are older than `main`. `main`'s own output differs from `matcher-matrix-main.tsv.gz` in 33,780 of 82,894 lines and from `matcher-fuzz-main.tsv.gz` in 1,716 of 4,000 lines. The stored files were last written by PR #1197 (`3670541b`). So "Main -> now" measures against an older `main`, not against today's. See draft issue C.
3. Other tests on the branch: `*SongNames*`, `*ExactMatcherTest*` and `*Matcher*` ran 428 tests with 0 failures.
4. `./gradlew :app:ci --continue --max-workers=2` on the branch: every task passed but `:app:notices`, which needs the submodules. With them, `:app:notices` passed. Kover printed "application line coverage: 100%".

### 2.2 The #1355 fix (measured)

1. `SongNames.leadInside(name, credit)` is new. A name written inside a longer name counts only between the two credits' leads (`withoutFeaturing`). A guest still counts by its whole name.
2. `ExactMatcher.looselyMatches` uses `leadInside` in place of `artistInside`. It is the loose title path of the queue and of Apple's results.
3. `SongNames.artistInside` now uses the existing `isOneOf`. Its behavior is the same.
4. Failing-first test (`ExactMatcherTest.aQueueTakesTheClosestSongOfTheArtistWhenNoTitleIsTheSame`): "Paper Lanterns (From Fake Movie)" by "Fake Band feat. Corvo" opened the row "Paper Lanterns" by "Corvo Lantern" on `main`. Now it opens nothing. The same holds the other way round. A guest by its whole name ("Corvo") and a lead inside a lead ("Fake Bandits" and "Fake Band") still open.
5. `SongNamesEdgesTest.aGuestInsideALongerNameIsNoLeadInsideIt` holds `leadInside` alone, with the "Randy" shape (`Corvo` inside `Corvo Lantern`) still true.

### 2.3 New evidence for #992, #983 and #945

The sample is Apple's public most-played charts (`rss.applemarketingtools.com`), for Japan (100 songs) and Korea (100 songs). For each song that the US store names in Latin letters and the home store in another script, the "link" is the US name, artist and length. The truth is the home store's own name. The scripts are in the appendix. They send only public chart songs' titles and artists, with no account.

The verdict for each source: right (it gives the home store's name), wrong (it gives another name in that script), or silent (it gives no name in that script).

| Source | JP, 54 songs | KR, 29 songs |
|---|---|---|
| `main`: US search, then lookup of that id in the home store (`ExactMatcher.namesOf`) | right 37, silent 17 | right 29 |
| (a) Home-store search with the Latin query, results kept when their US lookup has the link's name and artist | right 54 | silent 29 |
| `main` + (a) | right 54 (17 silent → right) | right 29 |
| (b) Deezer `search/track`, then `track/{id}`: an ISRC | 52 of 54 | 27 of 29 |
| (c) MusicBrainz `isrc/{isrc}`: recording titles | right 41, silent 12, other 1 | right 6, silent 23 |
| (c) MusicBrainz recording URL relations: a `music.youtube.com` video | 7 of 52 (13 of 65 requests failed, so at least 7) | not run |

1. Measured: (a) gives the right Japanese name for every JP song, and for the 17 where `main`'s lookup is silent. It gives nothing in Korea, where `main` is already right for all 29.
2. Measured: the "other 1" in (c) is `烏` against the store's `烏 - Raven`. It is the same song, named shorter.
3. Measured, on the issue's own song: Apple's US search finds ids `1500836562` and `1540549381`. A JP lookup of those ids returns nothing. A JP search with the Latin query returns `残酷な天使のテーゼ` by `高橋洋子` (ids `1549545978`, `258926790`), which the US store names "The Cruel Angel's Thesis". So a name check for (a) must allow "A" for "The". The JP search also returns live takes ("(Live at …)"), which the US-name check drops.
4. Measured: YouTube Music's `player` response for `xyVatKhd4s4` holds no ISRC. Its description gives the label, ℗, "Released on", composer and lyricist only. I found no public, sign-in-free source that gives a YouTube Music row's ISRC, except MusicBrainz's URL relations in (c).
5. Not verified: whether the 7 linked `music.youtube.com` videos are the song rows or music videos. YouTube Music gives this sandbox no song rows (draft issue B).

Cost per song (measured here, a US datacenter, not a phone):

| Idea | Requests added | Time |
|---|---|---|
| (a) | 2 Apple requests (home search, US lookup), only where the by-id lookup is silent | 0.15 to 0.64 s each, so about 0.3 to 1.3 s in sequence |
| (b) | 2 Deezer requests | not timed alone |
| (c) | 2 MusicBrainz requests (ISRC, then URL relations), at MusicBrainz's 1 request per second | at least 2 s |

The probe itself took 27.6 s per JP song and 42 s per KR song, as it waits 3.2 s between Apple requests.

### 2.4 What a store name changes in the matcher (measured)

The upper bound of (a): the store name is always found and always right.

1. Matrix. The matrix has a "plain" song (no store name in Japanese) and a "japan" song (Japan's store names it `偽の歌`), with the same rows and videos. On today's `main` output (`matcher-matrix-now.tsv`), all 7 modes, 28,455 cell-modes:

   | plain → japan | cell-modes |
   |---|---|
   | wrong → right | 612 |
   | wrong → nothing | 268 |
   | right → nothing | 270 |
   | right → wrong | 0 |

   The 270 are the "alt budokan" cells and their copies: the kana row `にせのうた` opens without the store name. With it, the live-album row `偽の歌` matches the name and `main` opens nothing. On the stored, older answers the same comparison gives 273 right → wrong and 42 right → nothing.
2. Known-wrong cases. A temporary test (not committed) ran each `knownWrong` case as it is, with Japan's store name added (`偽の歌`, or `残酷な天使のテーゼ` by `高橋洋子` for the "A Cruel Angel's Thesis" cases), and with Korea's store name added. Of 44 cases:
   1. "plain first plain": nothing → right.
   2. "plain plain's length unknown in kanji": nothing → right.
   3. "f1 two songs": wrong → right.
   4. All other 41: no change. "945 other song" still opens `魂のルフラン`.
   5. Korea's store name changes none.

### 2.5 Conclusion on the ideas

1. (a) is a measured "no" as a plain addition: 612 cells get better, 270 right cells open nothing. A rule must never take a right row away. The 270 losses come from how a known store name doubts a row on a live album, which is Issue #992's row 4.
2. (a) is the only idea that finds the name where `main` is silent (17 of 54 JP songs), at a cost of 2 requests. It is worth adding only together with a change that keeps the "alt budokan" cells right. I did not find that change.
3. (b) and (c) are a measured "no" for disproving a row. They can prove a row only where MusicBrainz links the video: at least 7 of 52 popular JP songs. They add 4 requests and at least 2 s. They cannot touch the 12 cases still wrong, which need a row rejected, not proved.
4. Inference: the 12 cases still wrong are another song by the artist, as long, with no name to compare (`さよなら`, `魂のルフラン`, `別の歌`), or a video with a Chinese tag. Each fix by name is the "known title only" rule, which I did not retry.

## 3. What I could not do, and why

1. Measure YouTube Music rows. From this sandbox (a US datacenter IP), YouTube Music's search with the songs filter answered "No results" for every query, with two client versions. The search without a filter gave no songs shelf. The player answered `UNPLAYABLE`. So the probe measures the store side only, and (b) was checked on one video.
2. Run `scripts/matchcheck/replay.py`. It runs only on the parent's machine. Runs wanted there, on this branch and on `main`:

   ```bash
   python3 scripts/matchcheck/replay.py run OUT fix-matcher-cases
   python3 scripts/matchcheck/replay.py table OUT fix-matcher-cases --against main
   ```

   Expected (inference): no change, as the matrix and the made-up searches show none.
3. Open the PR or comment on the issues. `gh` has no sign-in here. The drafts are below.
4. Run `:app:ci` in one go. With three test processes, lint and R8 at once, the 15 GiB sandbox ran out of memory and the kernel killed the Gradle daemon. With `--max-workers=2` it ran. `:app:notices` then failed only because the checkout had no submodules, so the APK held no native code. After `git submodule update --init --recursive`, `:app:notices` passed.

## 4. Overlap with open work

Measured with `git fetch origin` and `git merge-tree` at `origin/mutants/matcher` `45730772`, `origin/fix/names-and-instrumentals` `f285a72d` and `origin/fix/tidal-search` `be099c02`.

1. PR #1335 (`mutants/matcher`): one conflict, in `ExactMatcher.looselyMatches`. Both change its one line. Keep both: this branch's `leadInside` and PR #1335's lead check.

   ```kotlin
   private fun looselyMatches(metadata: MusicMetadata, name: String, artist: String): Boolean =
       SongNames.wordsMatch(name, metadata.title) && SongNames.leadInside(artist, metadata.artist) &&
           (SongNames.artistInside(SongNames.withoutGuests(artist), metadata.artist) ||
               SongNames.artistInside(artist, SongNames.withoutGuests(metadata.artist)) ||
               !leadsInOneScript(leadArtists(artist), leadArtists(metadata.artist)))
   ```

   Inferred from the code, not run: PR #1335's check does not fix #1355 alone. For row "Nicki Minaj" and link "Band feat. Nicki", `artistInside(withoutGuests("Nicki Minaj"), "Band feat. Nicki")` is true. `SongNames.kt` and the tests merge with no conflict. The merged line was not compiled.
   After PR #1335 merges, `leadInside` can use its `withoutGuests` in place of `withoutFeaturing`, so a lead that ends in a digit ("112 feat. Guest") loses its guest too. Today `withoutFeaturing` keeps that guest, so such a credit's guest still counts inside a longer name, as on `main`.
2. PR #1361 (`fix/tidal-search`): no conflict.
3. PR #1345 (`fix/names-and-instrumentals`): does not change `ExactMatcher.kt` or `SongNames.kt`.

## 5. Draft PR

**Title:** `fix(matcher): a guest inside a longer name no longer opens another artist's song`

**Body:**

Closes #1355

The loose title path took a link's guest, written inside a row's longer artist name, as the row's artist. So "Hello World (From Movie)" by "Band feat. Nicki" opened "Hello World" by "Nicki Minaj".

## Changes

1. `SongNames.leadInside` (new): a name written inside another counts only between the two credits' leads. A guest still counts by its whole name, as a store may credit the song to the guest alone. "Randy" still counts inside "Randy Nota Loca".
2. `ExactMatcher.looselyMatches` uses `leadInside`. It is the loose title path of the queue and of Apple's results.
3. `SongNames.artistInside` uses the existing `isOneOf`, with the same behavior.
4. `ExactMatcherTest`: the guest shape both ways, and the shapes that still open.
5. `SongNamesEdgesTest.aGuestInsideALongerNameIsNoLeadInsideIt`.

## Measurements

`./gradlew :app:testDebugUnitTest --tests '*MatcherCasesTest*' -PmatcherFull`, on `origin/main` `120956a6` and on this branch: 53 tests, 0 failures each. The matrix (82,894 lines), the made-up searches (4,000 lines) and the right-losses file are byte-identical. The "Main -> now" counts are identical, for example signed out: right → right 37,253, wrong → right 317, right → wrong 0, right → nothing 0. So the expected files are not rewritten.

The new `ExactMatcherTest` lines fail on `main`: "expected:<null> but was:<https://music.youtube.com/watch?v=video000000>".

Checks on this branch: `./gradlew :app:ci --continue --max-workers=2` passed the unit tests, the growth tests, Kover's gates (line coverage 100%), lint, detekt and both APKs. `:app:notices` passed after `git submodule update --init --recursive`.

## Not fixed

1. Issues #992, #983 and #945 stay open. 12 `knownWrong` cases still open `main`'s wrong row. New evidence was measured (a home-store Apple search, Deezer's ISRC, MusicBrainz) and fixes at most 3 cases while 270 right matrix cells would open nothing. The numbers are in each issue's comment.
2. The stored `matcher-*-main.tsv.gz` answers are older than `main` (draft issue C in the report).

## Done when

- [ ] CI's **matcher** job passes with the same counts as `main`.
- [ ] `scripts/matchcheck/replay.py table OUT fix-matcher-cases --against main` shows no change on the 151 kept songs.
- [ ] Merged after PR #1335 or before it, with `looselyMatches` keeping both checks.

## 6. Comment drafts

### Issue #1355

Fixed in PR #N (`fix/matcher-cases`, commit `4481be42`). A name written inside a longer name now counts only between the two credits' leads. "Band feat. Nicki" no longer opens "Nicki Minaj", and "Randy" still counts inside "Randy Nota Loca". The new `ExactMatcherTest` lines fail on `main` and pass on the branch. `MatcherCasesTest -PmatcherFull` gives byte-identical answers on `main` and on the branch.

### Issue #992

Status on `main` `120956a6`: of the 20 `knownWrong = 992` cases, 13 open another row and 3 open nothing (the test's `CHANGED` map). 4 still open `main`'s wrong row: "plain video", "plain video with no lengths", "plain video's length unknown", "2 first in its own script".

New evidence, measured on Apple's JP and KR most-played charts (54 and 29 songs named in Latin letters in the US store and in another script at home):

1. Apple search in the home store with the Latin query: the right Japanese name for 54 of 54 JP songs, also for the 17 where today's by-id lookup is silent. Nothing in KR, where the lookup is already right for 29 of 29. Cost: 2 Apple requests, 0.3 to 1.3 s.
2. Deezer's ISRC: 52 of 54 JP, 27 of 29 KR. YouTube Music's player response holds no ISRC.
3. MusicBrainz: the right title from the ISRC for 41 of 54 JP and 6 of 29 KR. A recording linked to a `music.youtube.com` video for at least 7 of 52 JP songs.

What a known Japanese store name changes in `main` (the best case for idea 1): in the matrix, plain against japan, 612 cell-modes wrong → right, 268 wrong → nothing, 270 right → nothing, 0 right → wrong. The 270 are the "alt budokan" cells: the kana row opens without the name, and with it the live-album row matches the name and nothing opens. Of the 4 cases above, the name fixes none.

So none of the three sources is enough alone. A fix that uses the home-store name has to keep the "alt budokan" cells right first, which is row 4 of this issue. Measured with `MatcherCasesTest -PmatcherFull` and a temporary test that added the store name to each case. The scripts and numbers are in `REPORT.md` on branch `scratch/matcher-cases-report`.

### Issue #983

Status on `main` `120956a6`: of the 24 `knownWrong = 983` cases, 6 open another row and 10 open nothing. 8 still open `main`'s wrong row: "7 own video", "7 tv", "2 own after", "4 雨 飴", "issue kimini mune kyun", "945 other song", "945 other song asked", "f1 two songs".

New evidence, measured (details in Issue #992's comment): a home-store Apple search finds Japan's store name where today's lookup is silent (17 of 54 JP chart songs), Deezer gives an ISRC, and MusicBrainz links at least 7 of 52 JP songs to a YouTube Music video.

With Japan's store name added to each case, 1 of the 8 is fixed: "f1 two songs" opens `残酷な天使のテーゼ`. The other 7 do not change. "945 other song" still opens `魂のルフラン` with `残酷な天使のテーゼ` known, because no rule rejects a row by a name that differs, and the "known title only" rule broke 326,394 matrix cells in PR #1197. Adding the name also takes 270 right matrix cells to nothing (Issue #992's comment). So this stays open. The ideas in this issue (`Readings` against the Latin title) were not tried here.

### Issue #945

Status on `main` `120956a6`: targets 1 and 2 are met. "Canción Falsa" (accented Latin) and "残酷な天使のテーゼ (オフ・ヴォーカル)" open nothing (`ExactMatcherTest`). Target 3 is kept: "残酷な天使のテーゼ - Zankoku na Tenshi no Thesis" opens.

The third row, `魂のルフラン` 4:04 for "A Cruel Angel's Thesis", still opens. `ExactMatcherTest` holds it on purpose ("no evidence takes it away").

New evidence for this song, measured on Apple's public API: the US search finds ids `1500836562` and `1540549381`, and a JP lookup of them returns nothing, so today the matcher knows no Japanese name. A JP-store search with the Latin query returns `残酷な天使のテーゼ` by `高橋洋子` (ids `1549545978`, `258926790`). So the evidence exists. But with that name known, `main` still opens `魂のルフラン` ("945 other song" with Japan's store name added). Using the name to reject the row is the "known title only" rule that PR #1197 measured as a break. So this stays open until a rule can tell a different song from a spelling of the same one (`心` and `こころ`, `明日の歌` and `あすの歌`).

## 7. Draft issues

### Draft issue A

**Title:** Matcher: a known store name in Japanese takes the right kana row away when a live-album row has that name

**Body:**

With Japan's store name known, `main` opens nothing in matrix cells where it opens the right row without that name. Names below are fake.

`MatcherCasesTest` has two songs with the same rows and videos. "plain" has no store name in Japanese. "japan" has Japan's store name `偽の歌`. Only the store name differs.

Measured on `main` `120956a6`'s own output (`MatcherCasesTest -PmatcherFull`, `build/matcher-matrix-now.tsv`), 4,065 cells of each song, 7 modes, 28,455 cell-modes:

| plain → japan | cell-modes |
|---|---|
| wrong → right | 612 |
| wrong → nothing | 268 |
| right → nothing | 270 |
| right → wrong | 0 |

The 270 are the "alt budokan" cells and their copies (rows: the kana `にせのうた`, then `偽の歌` on "Live at Budokan"). Without the store name, the kana row opens. With it, the live-album row matches the name, and `main` opens nothing.

## Why it matters

A search in the home store finds Japan's name where today's by-id lookup finds none (17 of 54 songs on Apple's JP chart, Issue #992's comment). Adding it would fix 612 cell-modes and take 270 right ones away. So this blocks that evidence.

## Done when

1. With a store name known, the "alt budokan" cells open the kana row, as they do without one.
2. `MatcherCasesTest -PmatcherFull` shows no right → nothing and no right → wrong.

### Draft issue B

**Title:** matchcheck: YouTube Music gives no song rows to a datacenter IP

**Body:**

From a Claude cloud session (a US datacenter IP), YouTube Music's `search` with the songs filter (`params` `EgWKAQIIAWoKEAoQAxAEEAkQBQ==`) answered "No results" for every query, with two client versions. The search without a filter gave videos, artists, playlists and podcasts, with no songs shelf. The `player` endpoint answered `UNPLAYABLE`.

So `scripts/matchcheck/collect.py`, and any probe of real YouTube Music rows, works only from a home connection. This is a limit of the environment, not of the app. Not checked: whether phones on mobile networks in some countries get the same answer.

## Done when

1. `scripts/matchcheck/collect.py` stops with a plain message when the songs shelf is empty for every query.
2. Its docstring says that collection needs a home IP.

### Draft issue C

**Title:** MatcherCasesTest: the stored main answers are older than main

**Body:**

`app/src/test/resources/matcher-matrix-main.tsv.gz` and `matcher-fuzz-main.tsv.gz` were last written by PR #1197 (`3670541b`). `main` `120956a6`'s own output (`MatcherCasesTest -PmatcherFull`, `build/matcher-*-now.tsv`) differs from them in 33,780 of 82,894 matrix lines and 1,716 of 4,000 made-up searches.

So the "Main -> now" counts a PR shows compare it with an older `main`, not with the `main` it merges into. A PR that changes nothing still shows "wrong → nothing 9,924" signed out. A reviewer cannot see from the counts what the PR itself changed.

## Done when

1. The stored files are `main`'s answers today, written as `CONTRIBUTING.md` says (`onMain`, or the **matcher** job's artifact).
2. Optional: CI's **matcher** job on `main` fails, or warns, when `main`'s output differs from the stored files.

### Draft issue D

**Title:** Matcher: a guest's name inside a longer name still proves the artist in the Deezer and Apple home-store checks

**Body:**

PR #1371 stops a guest or a later name of a list from counting as a lead in `SongNames.leadInside` (Issue #1355). Two other checks still call `SongNames.sameArtist`, which takes a name written inside another in either direction. Names below are made up.

1. `deezerArtistMatches`: the link "Paper Lanterns" by "Fake Band feat. Corvo". If Deezer's artist search answers "Corvo Lantern" first, with a track "Paper Lanterns" by that artist, YouTube Music's row by "Corvo Lantern" opens. The same for the link "Fake Band, Corvo".
2. `namedAtHome`: the link "紙の灯籠" by "偽バンド feat. コルボラン". If Apple's first song of the right length is by "Corvo Lantern", and Japan's store names it "紙の灯籠" by "コルボランタン", that row opens.

Measured with probe tests on fake services in `ExactMatcherTest`, with a control for each (another artist: nothing opens).

## Done when

1. Both checks use the same lead rule as `leadInside`, or a stricter one.
2. `ExactMatcherTest` has both cases, expecting nothing.
3. `MatcherCasesTest -PmatcherFull` shows no right → wrong and no right → nothing.

## 8. Branch

1. `fix/matcher-cases`, head `c8b675875ca50a3c9473d72ea4f6c5dfbb813940` (PR #1371). Sections 1 to 7 describe its first commit, `4481be42`. Section 9 has the follow-up commits `4fb45fd1`, `2d0230f8` and `fb659524`. Section "Review a" has `05b332f3`, `606ba517`, `d1619bd3` and `f8cd28c2`. `fd1f547d` merges `main` `d7915a9d`. Section "Review b" has `a3078322`, `165e9c5a` and `c8b67587`.
2. This report: `scratch/matcher-cases-report`. It holds only `REPORT.md`.

## 9. Follow-ups

PR #1371 takes draft issues B and C as fixes. Three commits on `fix/matcher-cases`, on top of `4481be42`, with no rebase and no force push. `origin/main` was still `120956a6` at each push.

### 9.1 `4fb45fd1` fix(matchcheck): stop collecting when YouTube Music gives no song rows (draft issue B)

1. `collect.py` counts the song rows in each song search's answer (`song_rows`). It stops after 5 searches answered with an empty songs shelf and none with a row (`EMPTY_SHELVES_TO_STOP`), or at the end when fewer were made. It writes no `songs.json` then. The message says that a datacenter IP gets no song rows, and to collect from a home connection into a new OUT folder, as `OUT/raw` keeps the empty answers.
2. A search that fails (no answer) does not count as empty.
3. The docstring says that collection needs a home connection.
4. New `scripts/matchcheck/test_collect.py`, with made-up answers and no network (`collect.fetch` patched; songs "Fake Song" and `偽の歌` by "Fake Band 0" and so on):
   1. `song_rows` counts 0 in a "No results" answer and in no answer, and 2 in a shelf of 2 rows.
   2. 8 artists, every shelf empty: it stops after 5 song searches, with the message, and writes no `songs.json`.
   3. 2 artists, every shelf empty: it stops at the end, after 2.
   4. 8 artists, a row in the second search only: it runs all 8 and writes `songs.json`.
5. Runs:
   1. The 4 new tests on the old `collect.py`: 4 errors (the names they test do not exist yet).
   2. `python3 scripts/unittests.py scripts/matchcheck`: 24 tests, OK.
   3. `ruff check scripts/matchcheck/collect.py scripts/matchcheck/test_collect.py` with the pinned ruff 0.17.6 (a venv from `scripts/ruff-requirements.txt`): "All checks passed!". `ruff check .`: "All checks passed!".

### 9.2 `2d0230f8` fix(scripts): name a test folder under scripts/ by its name in unittests.py

1. Found while running the asked command: `python3 scripts/unittests.py matchcheck` failed with "ImportError: Start directory is not importable: '/home/user/crosstune/matchcheck'". The script read each name only as a path from where it runs.
2. Now a name that is no folder from there is looked for under `scripts/` (`named_folder`). A path that is a folder still wins. A name that is neither stays the path it says, so the run names it as failed, as before. The docstring shows the short form.
3. New test `test_a_folder_is_named_by_its_path_or_by_its_name_under_scripts` in `scripts/test_unittests.py`.
4. Runs:
   1. The new test on the old `unittests.py`: 1 error.
   2. `python3 scripts/unittests.py scripts`: 64 tests, OK.
   3. `python3 scripts/unittests.py matchcheck`: runs `scripts/matchcheck`, 24 tests, OK.
   4. `ruff check` (0.17.6) on `scripts/unittests.py` and `scripts/test_unittests.py`: "All checks passed!".

### 9.3 `fb659524` test(matcher): store main's answers of today for MatcherCasesTest (draft issue C)

1. `app/src/test/resources/matcher-matrix-main.tsv.gz` and `matcher-fuzz-main.tsv.gz` are now `gzip -n` of `app/build/matcher-matrix-now.tsv` and `matcher-fuzz-now.tsv` from this branch's `-PmatcherFull` run at `4481be42`. Before gzip, each was compared with `origin/main` `120956a6`'s own output from section 2.1: byte-identical. So the files hold `main`'s answers today. This is the second way `CONTRIBUTING.md` gives, the `-now.tsv` files gzipped. `onMain` writes the same lines.
2. The other files the test reads or writes:
   1. `matcher-snapshot.tsv.gz` is read. `aFewSearchesOpenWhatThisBranchOpened` asserts it equals what the branch opens, and it passes on both runs below. So it is current. Not written again.
   2. `matcher-right-losses` is only written (`build/matcher-right-losses-now.tsv`), never read. Nothing to store.
   3. `app/src/test/resources/matcher/*.json.gz` are captured service answers for other tests (`ExactMatcherTest`, `MatcherRealAnswersTest`, `MatcherRecordingEvidenceTest`), not `main`'s answers. Not touched.
3. Runs, on `4481be42` with the two new files in the working tree (the script commits came later and touch no app code):
   1. `./gradlew :app:testDebugUnitTest --tests '*MatcherCasesTest*' -PmatcherFull`: 53 tests, 0 failures, 13 min 33 s. "Main -> now": all 580,258 cell-modes (82,894 cells × 7 modes) and all 28,000 made-up-search modes (4,000 × 7) are "same answer" (`X -> X`). Every other count is 0: no "different wrong row", no "different unproved row", no change of verdict. 0 "Right result changed" lines. `build/matcher-matrix-now.tsv` and `matcher-fuzz-now.tsv` are byte-identical to `main`'s output again. The right-losses file is empty.
   2. `./gradlew :app:testDebugUnitTest --tests '*MatcherCasesTest*'` (one in 20): 53 tests, 0 failures, 55 s. 29,015 cell-modes and 1,400 made-up-search modes, all "same answer", every other count 0.
4. Signed out, `-PmatcherFull`, cells: right → right 37,570, wrong → wrong 30,763, nothing → nothing 14,561 (82,894 in all). Made-up searches: right → right 340, wrong → wrong 1,055, nothing → nothing 2,536, can't tell → can't tell 69 (4,000 in all). Section 2.1's counts (right → right 37,253, wrong → nothing 9,924) were measured against the older stored files from PR #1197, not against today's `main`. They are not a change this branch makes.

## Review a

**`SongNames.kt` changed (items 1 and 2, and a.5). Please run the readings audit on mr again.** These commits change `SongNames.leadInside`, add its helpers `writtenIn`, `firstNames` and `artistName`, and add `SongNames.withoutGuests`. `withoutFeaturing` and every title reading are unchanged.

The review of PR #1371 at `fb659524` had 4 items. I checked each one before I changed code. A fifth commit fixes a gap I found in item 1's rule. New commits on `fix/matcher-cases`, with no rebase and no force push:

| Item | Commit | Result |
|---|---|---|
| 1 | `606ba517` fix(matcher): count a later name of a list inside another name only whole | Confirmed and fixed with a narrower rule. The "first name only" rule loses a test case. |
| 2 | `d1619bd3` fix(matcher): cut a credit's guest after a number too | Confirmed and fixed in credits only. The literal fix reads 205 titles worse than `main`. |
| 3 | `05b332f3` test(matchcheck): a failed song search is not counted as an empty shelf | Test added. It fails when a failed search counts as empty. |
| 4 | none (report only) | Issue #1355's own case opens through neither check. Variants of it open through both. Draft issue D, in section 7. |
| extra | `f8cd28c2` fix(matcher): a first name of only punctuation makes no later name first | A gap in item 1's rule, found while checking Kover. Fixed. See a.5. |

All song and artist names in the tests and probes are made up.

### Review a.1 A guest joined by "," or "&" counts as a lead

1. **The claim is right (measured).** On `fb659524`, `SongNames.leadInside("Corvo Lantern", "Fake Duo, Corvo")` is true, and the link "Paper Lanterns" by "Fake Duo, Corvo" opens the row "Paper Lanterns" by "Corvo Lantern" (`queueFinds`). `artists("Fake Duo, Corvo")` holds "corvo", and "corvo" is inside "corvolantern". The same is true for "&" and for the mirror case (link "Corvo Lantern", row "Fake Duo, Corvo").
2. **Rule A, "only the first name of a list is a lead" (measured, then taken out).** In the last step of `leadInside`, both credits gave only their first name (after `withoutFeaturing`, split on the separators and on "and", "y", "und", "et").
   1. Command: `./gradlew :app:testDebugUnitTest --tests '*ExactMatcherTest*' --tests '*MatcherCasesTest*' --tests '*SongNamesEdgesTest*' -PmatcherFull --max-workers=2 --continue`, 14 min 17 s.
   2. `ExactMatcherTest`: 283 tests, 1 failure. Line 4600: "Soy una Gargola" by "Alex Gargolas, Randy Nota Loca" no longer opens the row by "Randy" ("expected:<…video000000> but was:<null>"). The lines after 4600 in that test method did not run.
   3. `SongNamesEdgesTest`: 26 tests, 1 failure, at the `"Fake Duo, Corvo"` line, which this rule is meant to flip.
   4. `MatcherCasesTest -PmatcherFull`: 53 tests, 0 failures. The counts are in the table in point 4. Every count is "same answer".
   5. So rule A loses an existing test case. Not kept.
3. **Rule C, the narrower rule (measured, kept).** A name written inside another name counts only when the shorter name is the first name of its credit, or the whole credit. A name that is the same whole name still counts wherever it is, as before.
   1. "Randy" is the first (and only) name of the row "Randy", so it still finds "Randy Nota Loca", the later name of the link.
   2. "Corvo" is the later name of "Fake Duo, Corvo", so it no longer finds "Corvo Lantern". The same for the mirror case and for "&".
   3. This is the review's suggestion in another form: it asks which of the two names is the shorter one, and whether that one leads its credit.
   4. Command: as for rule A, plus `--tests '*SongNames*' --tests '*TitlesReadAsMainTest*'`, 13 min 36 s. A soft copy of the `queueFinds` test method checked each of its 16 lines on its own.
   5. `ExactMatcherTest`: 286 tests (3 of them temporary probes), 1 failure: the old `"Fake Duo, Corvo"` → played line. The soft copy: 15 of 16 lines pass. Only that line fails. Randy, La Secta, Monsta, Zion & Lennox, both "125 Rue Montmartre" lines and all #1355 lines pass.
   6. `SongNamesEdgesTest`: 26 tests, 1 failure, at the same `"Fake Duo, Corvo"` line.
   7. `MatcherCasesTest -PmatcherFull`: 53 tests, 0 failures. Counts in point 4: every count is "same answer".
   8. `SongNamesSmallWordsTest`, `SongNamesSoundTest`, `SongNamesVersionTest`: 0 failures. `TitlesReadAsMainTest` failed only on a test line I had added for the first form of item 2 (a.2.3). That line is not committed.
4. **Counts of both rules (measured).** "Main -> now" against the stored `main` answers. Rule A and rule C give the same numbers, and they equal the counts of `fb659524` (section 9.3.4).

   | Mode | Cells R→R | W→W | N→N | R→W | R→N | W→N | W→R |
   |---|---|---|---|---|---|---|---|
   | signed out | 37,570 | 30,763 | 14,561 | 0 | 0 | 0 | 0 |
   | picks the right one | 37,989 | 30,763 | 14,142 | 0 | 0 | 0 | 0 |
   | picks the first | 37,753 | 31,174 | 13,967 | 0 | 0 | 0 | 0 |
   | picks another | 37,570 | 31,179 | 14,145 | 0 | 0 | 0 | 0 |
   | says none | 37,570 | 30,763 | 14,561 | 0 | 0 | 0 | 0 |
   | too slow | 37,570 | 30,763 | 14,561 | 0 | 0 | 0 | 0 |
   | link alone | 18,547 | 13,839 | 50,508 | 0 | 0 | 0 | 0 |

   Made-up searches, signed out: right → right 340, wrong → wrong 1,055, nothing → nothing 2,536, can't tell → can't tell 69. In every mode, right → wrong, right → nothing, wrong → nothing and wrong → right are 0. No "different wrong row", no "Right result changed" line.
5. **Why the matrix shows nothing (inference from the test's code).** The matrix's rows carry the song's own artist ("Fake Band", "偽バンド", "Fake Band & Live Crew"). The made-up searches draw "Fake Band" or "Other Band". No row credit has a name written inside a name of the link's credit, so `leadInside`'s last step never decides a cell. The matrix can only show that nothing else moved. The test cases decide.
6. **Kept: rule C, commit `606ba517`.** It loses no right cell and no test case other than the line it is meant to flip.
   1. `leadInside` reads it with `writtenIn` and `firstNames`. Its KDoc says that a list joined by commas or "&" does not say whether a later name is a guest or a second lead.
   2. Tests:
      a. `ExactMatcherTest`: the `"Fake Duo, Corvo"` line now expects nothing. A new mirror line, the link "Corvo Lantern" and the row "Fake Duo, Corvo", expects nothing.
      b. `SongNamesEdgesTest`: new lines for "Randy" in "Alex Gargolas, Randy Nota Loca" (true), "Corvo" alone in "Corvo Lantern" (true), the list with "," and with "&" (false), the mirror case (false), and "Corvo" by its whole name in "Fake Duo, Corvo" (true).
   3. Each new case on `fb659524`'s `SongNames.kt` and then on `606ba517`'s (a temporary probe test):

      | Case | `fb659524` | `606ba517` |
      |---|---|---|
      | queue: link "Fake Duo, Corvo", row "Corvo Lantern" | opens | nothing |
      | queue: link "Corvo Lantern", row "Fake Duo, Corvo" | opens | nothing |
      | queue: link "Fake Band 9 feat. Corvo", row "Corvo Lantern" | opens | nothing |
      | queue: Randy | opens | opens |
      | `leadInside("Corvo Lantern", "Fake Duo, Corvo")` | true | false |
      | `leadInside("Fake Duo, Corvo", "Corvo Lantern")` | true | false |
      | `leadInside("Corvo Lantern", "Fake Duo & Corvo")` | true | false |
      | `leadInside("Corvo Lantern", "Fake Band 9 feat. Corvo")` | true | false |
      | `leadInside("Randy", "Alex Gargolas, Randy Nota Loca")` | true | true |
      | `leadInside("Corvo Lantern", "Corvo")` | true | true |
      | `leadInside("Corvo", "Fake Duo, Corvo")` | true | true |

   4. `./gradlew :app:testDebugUnitTest --tests '*ExactMatcherTest*' --tests '*SongNames*' --tests '*TitlesReadAsMainTest*' --tests '*NamesGoldenTest*'` on `606ba517`: 348 tests, 0 failures.
7. **Overlap with PR #1335 (`mutants/matcher`, head `45730772`).** A trial merge into `d1619bd3`, in a throwaway worktree, gives one conflict: the `looselyMatches` function in `ExactMatcher.kt`, which this PR already changed before the review (`SongNames.leadInside`) and PR #1335 changes another way. `SongNames.kt`, `ExactMatcherTest.kt` and `SongNamesEdgesTest.kt` merge with no conflict, and the merged `SongNames.kt` has one `withoutGuests`. Whichever PR merges second must pick one `looselyMatches`.

### Review a.2 A lead that ends in a number keeps its guest

1. **The claim is right (measured).** On `fb659524`, `withoutFeaturing("Fake Band 9 feat. Corvo")` is "Fake Band 9 feat. Corvo": `guestWrittenOut` returned null after any digit, for "feat." and "featuring" too, not only for "ft". So the link "Paper Lanterns" by "Fake Band 9 feat. Corvo" opened the row by "Corvo Lantern" (table in a.1.6.3).
2. After item 1, that exact case no longer opens: "Corvo" is a later name, so it counts only whole. But a guest written in full still passed. On `606ba517`, the link by "Fake Band 9 feat. Corvo Lantern" opened the row by "Corvo" (`video000000`), and `leadInside("Corvo", "Fake Band 9 feat. Corvo Lantern")` was true, the same with "ft.". The guest stayed in the lead, and "Corvo" is the first name of the row's credit.
3. **The literal fix, "keep the exception for ft only", in `withoutFeaturing` (measured, then taken out).** `withoutFeaturing` also reads titles, and the guards hold titles to `main`'s reading.
   1. Command: the whole suite with `-PmatcherFull` (`:app:testDebugUnitTest`), 26 min 49 s. 5,452 tests, 2 failures, 4 skipped.
   2. `CutTitleTest.aTitleIsCutAsMainCutIt`: "expected M/VMono2[feat  MAlbum Versionİ -]… but was M/VMono2[]…". The test compares with `main`'s regex.
   3. `TitlesAgainstMainTest.noTitleReadsWorseThanOnMain`: "205 titles read worse than on main". All are titles with a digit before "feat" or "featuring": 98 by `featuring`, 98 by `withoutEditionTag`, 3 each by `musicVideo`, `youtubeVideo` and `playerSong`. Example: `main` reads "Song 2２ feat. X - （Audio）" as the song "（Audio）" by "Song 2２ feat. X". The literal fix reads it as the song "Song 2２ feat. X - （Audio）" by the channel.
   4. `MatcherCasesTest -PmatcherFull`: 0 failures, and the "Main -> now" counts equal the table in a.1.4: no right cell lost.
   5. So the literal fix loses 205 title readings. Not kept.
4. **Kept: a credit-only fix, commit `d1619bd3` "fix(matcher): cut a credit's guest after a number too".**
   1. New `SongNames.withoutGuests(credit)`: as `withoutFeaturing`, but with no digit exception at all, as a credit has no feet ("112 feat. Guest" is 112's). `leadInside` and its `firstNames` read both credits with it. `withoutFeaturing` and every title reading are as on `main`.
   2. This is the narrower rule the review allows. It also differs from the literal suggestion in one point: in a credit, "ft." after a number is cut too ("Fake Band 9 ft. Corvo Lantern" → "Fake Band 9").
   3. PR #1335 (`mutants/matcher`) adds a `withoutGuests(credit)` with the same rule. I wrote its function, its KDoc and the `guestEnd`/`guestWrittenOut` lines with the same text. The trial merge in a.1.7 confirms that `SongNames.kt` merges with no conflict.
5. Tests:
   1. `SongNamesEdgesTest.aCreditsGuestIsCutAfterANumberToo`: `withoutGuests` gives "Fake Band 9" for "Fake Band 9 feat. Corvo" and for "Fake Band 9 ft. Corvo", and "Fake Band" for "Fake Band (feat. Corvo)". `withoutFeaturing("Song 2 feat. Corvo")` stays whole, as `main` reads it.
   2. `SongNamesEdgesTest.aGuestInsideALongerNameIsNoLeadInsideIt`: `leadInside("Corvo", "Fake Band 9 feat. Corvo Lantern")` and the "ft." version are false. `leadInside("Corvo", "Fake Band 9 feat. Corvo")` stays true: the whole name.
   3. `ExactMatcherTest`: the link by "Fake Band 9 feat. Corvo Lantern" does not open the row by "Corvo".
   4. Before and after, with a temporary probe test:

      | Case | `606ba517` | `d1619bd3` |
      |---|---|---|
      | queue: link "Fake Band 9 feat. Corvo Lantern", row "Corvo" | opens | nothing |
      | `leadInside("Corvo", "Fake Band 9 feat. Corvo Lantern")` | true | false |
      | `leadInside("Corvo", "Fake Band 9 ft. Corvo Lantern")` | true | false |
      | `leadInside("Corvo", "Fake Band 9 feat. Corvo")` | true | true |

6. **Measured with the full matrix, items 1 and 2 together.** On `d1619bd3`: `./gradlew :app:testDebugUnitTest :app:koverXmlReportDebug :app:koverVerifyDebug :app:detekt :app:lintDebug -PmatcherFull --max-workers=2 --continue`, "BUILD SUCCESSFUL in 27m 32s".
   1. 5,453 tests, 0 failures, 0 errors, 4 skipped. `ExactMatcherTest` 283, `SongNamesEdgesTest` 27, `MatcherCasesTest` 53, `TitlesAgainstMainTest` 4, `CutTitleTest` 7, `NamesGoldenTest` 1: all pass.
   2. `MatcherCasesTest -PmatcherFull`, "Main -> now": the same numbers as the table in a.1.4, cell for cell and search for search. Right → wrong, right → nothing, wrong → nothing and wrong → right are 0 in every mode, and there are 0 "Right result changed" lines. So no right cell is lost.
   3. `koverVerifyDebug`, `detekt` and `lintDebug` pass.
   4. Kover on the lines of `SongNames.kt` that changed since `fb659524`: 13 lines hold code, and all 13 run. Two lines miss one branch each. One is `short == long` in `writtenIn`: the earlier whole-name check in `leadInside` takes every equal name first, in each case I tried. The other was the empty-name filter in `firstNames`. A probe of it found the gap that a.5 fixes.

### Review a.3 A failed song search does not count as empty

1. New test `test_a_failed_song_search_is_not_counted_as_an_empty_shelf` in `scripts/matchcheck/test_collect.py`, commit `05b332f3`.
   1. 8 artists. The first 5 song searches fail (the fake answers `None`, as `fetch` does after its retries), and the 3 after them get an empty shelf. It runs all 8 searches and stops at the end: "no song rows for any of the 3 songs searched".
   2. 8 artists, every song search fails: it runs all 8, does not stop and writes `songs.json`.
2. Runs:
   1. `python3 scripts/unittests.py scripts/matchcheck`: 25 tests, OK.
   2. With `if songs_answer is not None:` changed to `if True:` in `collect.py` (a failed search counts as empty): 1 failure, the new test, "AssertionError: 8 != 5" (it stopped after 5). Then `collect.py` was restored (`git checkout`), and the run was OK again.
   3. `ruff check` (0.17.6) on the test file: "All checks passed!". `ruff format --check` would reformat it, as it would the rest of the file; `ruff.toml` says formatting is not enforced.

### Review a.4 Can Issue #1355's case open through `namedAtHome` or `deezerArtistMatches`?

No code change. Both checks call `SongNames.sameArtist`, which takes a name written inside another in either direction (`isOneOf`), with no lead rule. I measured with temporary probe tests in `ExactMatcherTest` (fake services through `namesAndTabs`, `ExactMatcher` with country "US"). The results are the same on `fb659524` and on `606ba517`.

1. **`namedAtHome` (`ExactMatcher.kt:2287`, the function; the reviewer's line 2291 is its return line): no for #1355's case (measured).** It returns false at once when `SongNames.homeStore(title + artist)` is null, and that is so for any title and artist in Latin letters. Probe: the link "Paper Lanterns (From Fake Movie)" by "Fake Band feat. Corvo", Apple US with "Paper Lanterns" by "Corvo Lantern", as long: nothing opens, and no Apple lookup was made.
2. **`namedAtHome`, a variant in Japanese: yes (measured).** The link "紙の灯籠" by "偽バンド feat. コルボラン". Apple US's first song as long is "Kami no Toro" by "Corvo Lantern". Japan's lookup of the same id names it "紙の灯籠" by "コルボランタン". `sameArtist` finds the guest "コルボラン" inside "コルボランタン", and the row "Kami no Toro" by "Corvo Lantern" opens. Control: with Japan's lookup by "別のバンド", nothing opens. So it is `namedAtHome` that takes it.
3. **`deezerArtistMatches` (`ExactMatcher.kt:2752`): not for #1355's exact title (measured).** With "Paper Lanterns (From Fake Movie)", Deezer's track "Paper Lanterns" is no `SongNames.same` title, so `deezerName` keeps no name, and nothing opens.
4. **`deezerArtistMatches`, the plain title: yes (measured).** The link "Paper Lanterns" by "Fake Band feat. Corvo", as long. When Deezer's artist search answers "Corvo Lantern" first and its track search has "Paper Lanterns" by that artist, the row by "Corvo Lantern" opens. The link "Fake Band, Corvo" opens it too. Control: when Deezer answers "Other Band", nothing opens. Whether Deezer's real artist search puts "Corvo Lantern" first for "Fake Band feat. Corvo" is not measured: it needs real names.
5. Points 2 and 4 are known bugs that this PR does not fix. Draft issue D, in section 7, is for them. I cannot open issues (`gh` is not signed in).

### Review a.5 A first name of only punctuation (found while checking Kover)

1. **The gap (measured).** On `d1619bd3`, `leadInside("Corvo Lantern", "!!!, Corvo")` is true. The first name "!!!" reads as nothing, so the whole credit reads as "corvo" and counts as a first name. So the later name "Corvo" finds "Corvo Lantern", which rule C (a.1.3) is meant to stop. I found it with a temporary probe test, written to run the one branch Kover showed as missed in `firstNames`.
2. **Fix, commit `f8cd28c2` "fix(matcher): a first name of only punctuation makes no later name first".** `firstNames` gives no name when the first name reads as nothing. "Corvo" then counts in "!!!, Corvo" by its whole name only.
3. Tests, in `SongNamesEdgesTest.aGuestInsideALongerNameIsNoLeadInsideIt`: `leadInside("Corvo Lantern", "!!!, Corvo")` and the mirror case are false. `leadInside("Corvo", "!!!, Corvo")` stays true.
4. Runs:
   1. Before the fix: `--tests '*SongNamesEdgesTest*'`, 27 tests, 1 failure, at the first new line (`SongNamesEdgesTest.kt:338`).
   2. After the fix: `--tests '*SongNames*' --tests '*ExactMatcherTest*' --tests '*TitlesReadAsMainTest*' --tests '*NamesGoldenTest*'` and `:app:detekt`: 349 tests, 0 failures, detekt passes.
   3. The whole suite on `f8cd28c2`: the same command as in a.2.6, "BUILD SUCCESSFUL in 25m 41s".
      a. 5,453 tests, 0 failures, 0 errors, 4 skipped.
      b. `MatcherCasesTest -PmatcherFull`: the "Main -> now" counts are the same as on `d1619bd3` (the files of counts differ in no line), so the same as the table in a.1.4. 0 "Right result changed" lines.
      c. `koverVerifyDebug` and `lintDebug` pass. `detekt` was up to date: it had passed on the same code in run 2.
      d. Kover on the lines of `SongNames.kt` that changed since `fb659524`: 14 lines hold code, and all 14 run. The empty-name branch in `firstNames` is gone. One branch is still not run: `short == long` in `writtenIn` (a.2.6.4).

## Review b

**`SongNames.kt` changed again (b.1). Please run the readings audit and the real-song replay on mr.** Only `leadInside` and its private helpers changed: `leadsInLead` is new, `writtenIn` is gone, and `firstNames` gives a list. No reading changed, and `NamePairs.kt` and the golden files are untouched.

A second review of PR #1371 at `fd1f547d` had 4 items. New commits on `fix/matcher-cases`, with no rebase and no force push:

| Item | Commit | Result |
|---|---|---|
| 4 | `a3078322` test(matcher): a duo with a guest is the duo written as one name | Test added for the equal-name branch. |
| 1 and 3 | `165e9c5a` fix(matcher): count a name inside a longer one only when both lead | Fixed. The rule as written did not pass its own test case, so the kept rule is narrower (b.1.2). Both KDocs say what item 3 asks. |
| 2 | none (PR body text in b.2) | |
| 3, checked | `c8b67587` test(matcher): a first name of an emoji reads as nothing too | The new `firstNames` KDoc names an emoji. This tests it. |

All song and artist names in the new tests and probes are made up. "Randy" and "Alex Gargolas" are in an existing test.

### Review b.1 A later longer name counted as a lead

1. **The claim is right (measured).** A temporary probe test on `fd1f547d` gave true for all 27 cases below, the 8 that should be false included.
2. **The rule as written does not pass its own test case (measured).** "Each of the two is the first name of its credit, or its whole credit (`firstNames`)" left `leadInside("Randy", "Alex Gargolas, Randy Nota Loca")` and `leadInside("Corvo", "Fake Duo, Corvo Lantern")` true. The cause: `firstNames` holds the whole credit, "alexgargolasrandynotaloca", and "randy" is written inside it, in the later name's part. So the whole credit let a later name through as the longer name.
3. **The kept rule.** A name written inside a longer one counts only when:
   1. the shorter is the first name of its credit, or the whole of it, and
   2. the longer is the first name of its own credit, and
   3. the shorter has at least 5 letters (`MIN_PARTIAL_ARTIST`, unchanged).
   Equal names still count wherever they are. This includes names that are equal only once the guests are cut, as "Al & Bo feat. Corvo" against "Al-Bo" (item 4).
4. **Probe, `fd1f547d` against `165e9c5a`.** For each join `", "`, `" & "`, `" x "` and `" and "`:

   | Case | `fd1f547d` | `165e9c5a` |
   |---|---|---|
   | `leadInside("Corvo", "Fake Duo{join}Corvo Lantern")` | true | false |
   | `leadInside("Fake Duo{join}Corvo Lantern", "Corvo")` | true | false |
   | `leadInside("Corvo", "Corvo Lantern{join}Fake Duo")` | true | true |
   | `leadInside("Corvo Lantern{join}Fake Duo", "Corvo")` | true | true |
   | `leadInside("Corvo Lantern", "Fake Duo{join}Corvo Lantern")` | true | true |
   | `leadInside("Fake Duo{join}Corvo Lantern", "Corvo Lantern")` | true | true |

   And: `leadInside("Al & Bo feat. Corvo", "Al-Bo")` and its mirror case are true on both. `leadInside("Randy", "Alex Gargolas, Randy Nota Loca")` goes from true to false. No other probe answer changed.
5. **Existing test cases that change (a decision for you to confirm).** `leadInside("Randy", "Alex Gargolas, Randy Nota Loca")` was true and is now false. `ExactMatcherTest`'s queue line "Soy una Gargola" by "Alex Gargolas, Randy Nota Loca" against the row by "Randy" opened `video000000` and now opens nothing. It has the same shape as "Corvo" against "Fake Duo, Corvo Lantern", so no rule can keep one and reject the other. Review item 2 names its mirror case as part of the trade. So I changed both lines and moved the queue line next to the list cases, with a comment. `main` opens it. `LyricsFinderTest`'s Randy case uses `sameArtist`, not `leadInside`, and does not change.
6. **New tests.**
   1. `SongNamesEdgesTest.aGuestInsideALongerNameIsNoLeadInsideIt`: the 24 join cases in the table, as a loop over the 4 joins, and the Randy line as false.
   2. `ExactMatcherTest.aQueueTakesTheClosestSongOfTheArtistWhenNoTitleIsTheSame`: the link "Fake Duo, Corvo Lantern" with the row "Corvo", and the mirror case, open nothing. The link "Corvo Lantern, Fake Duo" with the row "Corvo" opens it.
   3. Before the fix (`a3078322` with the new tests): `SongNamesEdgesTest` 27 tests, 1 failure, at line 336 (Randy, the first line that should change). `ExactMatcherTest` 283 tests, 1 failure, at line 4618: "expected:<null> but was:<https://music.youtube.com/watch?v=video000000>" (the link "Fake Duo, Corvo Lantern", the row "Corvo"). A JUnit test stops at its first failure, so the probe in point 4 gives the answer of each later line.
7. **Each part of the rule, taken out by hand, then put back (measured).** `SongNamesEdgesTest` and `ExactMatcherTest`, 27 and 283 tests:

   | Change to `leadsInLead` or `leadInside` | `SongNamesEdgesTest` | `ExactMatcherTest` |
   |---|---|---|
   | drop the check on the longer name (`long == longNames.firstOrNull()`) | 1 failure, line 336: Randy | 1 failure, line 4618: "expected:<null> but was:<…video000000>", link "Fake Duo, Corvo Lantern", row "Corvo" |
   | drop the check on the shorter name (`short in shortNames`) | 1 failure, line 332: `leadInside("Corvo Lantern", "Fake Duo, Corvo")` | 1 failure, line 4615: "expected:<null> but was:<…video000000>", link "Fake Duo, Corvo", row "Corvo Lantern" |
   | the review's rule: the longer name may be the whole credit (`long in longNames`) | 1 failure, line 336: Randy | 1 failure, line 4618, as above |
   | drop equal names (`lead == our ||`) | 1 failure, line 361: `leadInside("Al & Bo feat. Corvo", "Al-Bo")` | 0 failures |

   After each run the file was put back, and `cmp` with the kept copy showed no difference.
8. Item 3, the KDocs:
   1. `leadInside` now says "a list joined by commas, "&", "and" or the like".
   2. `firstNames` now says "None when the first name is nothing [artists] reads, as "!!!" or an emoji".
   3. Commit `c8b67587` tests the emoji the KDoc names: `leadInside("Corvo Lantern", "🎸, Corvo")` and `leadInside("🎸 & Corvo", "Corvo Lantern")` are false. With the empty check in `firstNames` replaced by `false`: `SongNamesEdgesTest` 27 tests, 1 failure, at the first emoji line (346). Put back: 0 failures, and detekt passes.
   4. Not checked: the other cases the review lists (a lone combining mark, a dash, a zero-width space, "The !!!"). The KDoc does not name them one by one.

### Review b.2 Text for the PR body's **What changes**

> A name written inside a longer one now proves the artist only when each is the first name of its credit: "Corvo" is in "Corvo Lantern", but not in "Fake Duo, Corvo Lantern". So the loose match turns down some pairs that `main` takes as one artist, as "Fake Duo, Corvo" or "Fake Duo and Corvo" against "Corvo Lantern", and "Corvo" against "Fake Duo, Corvo Lantern". A list joined by commas, "&" or "and" doesn't say whether a later name is a guest or a second lead, and a guest's song in place of the lead's is worse than none, so only a name written in full still matches wherever it is.

### Review b.3 Item 4, the equal-name branch

1. Commit `a3078322` adds `leadInside("Al & Bo feat. Corvo", "Al-Bo")` and its mirror case, both true. "albo" has 4 letters, so only the equal-name branch makes them true.
2. With that branch taken out (`short == long` replaced by `false` in `writtenIn`, at `fd1f547d`): `SongNamesEdgesTest` 27 tests, 1 failure, at that line (353 then). Put back after the run.
3. In `165e9c5a` that branch is `lead == our` in `leadInside`. The fourth row of b.1.7 shows the same test fails without it.

### Review b.4 Checks on `165e9c5a`

Run 1: `./gradlew :app:testDebugUnitTest --tests '*SongNames*' --tests '*ExactMatcherTest*' --tests '*MatcherCasesTest*' --tests '*MatcherEditionsTest*' --tests '*NamesGoldenTest*' --tests '*LinkResolverTest*' :app:koverXmlReportDebug :app:detekt -PmatcherFull --max-workers=2 --continue` on `165e9c5a`, "BUILD SUCCESSFUL in 14m 24s". `-PmatcherFull`, because CI runs the full matrix when `SongNames.kt` changes (`ci.yml` line 77, `matcher.yml`).

1. Tests, all 0 failures:

   | Class | Tests |
   |---|---|
   | `SongNamesEdgesTest` | 27 |
   | `SongNamesSmallWordsTest`, `SongNamesSoundTest`, `SongNamesVersionTest` | 4, 3, 13 |
   | `ExactMatcherTest` | 283 |
   | `MatcherCasesTest` | 53 |
   | `MatcherEditionsTest` | 16 |
   | `NamesGoldenTest` | 1 |
   | `LinkResolverTest` | 17 |

   The filters also ran 5 tests of other classes whose names matched (`ChordFinderTest`, `ListeningTest`, `PlaybackTest`, `TakesTest`): 421 tests in all, 0 failures. There is no `SongNamesTest` class. The `SongNames*` classes above stand for it.
2. `MatcherCasesTest -PmatcherFull`, "Main -> now": the counts are the same as on `f8cd28c2` (the count files differ in no line), so the same as the table in a.1.4. All 14 mode lines (7 for cells, 7 for made-up searches) have right → wrong, right → nothing, wrong → nothing, wrong → right and other at 0. 0 "Right result changed" lines. As in a.1.5 (an inference from the test's code), the matrix cannot reach this step of `leadInside`, so the test cases decide.
3. `detekt`: 0 code smells.
4. Kover, `SongNames.kt` lines changed since `fd1f547d`: 5 lines hold code (1209, 1210, 1212, 1221, 1230). All run, and every branch on them runs: 4 of 4 on 1212, 6 of 6 on 1221 (`leadsInLead`), 2 of 2 on 1230 (`firstNames`). This report comes from run 1's classes only. `koverVerifyDebug` needs the whole suite, which I did not run again. CI runs it.
5. Run 2, on `c8b67587` (only the emoji test lines added): `SongNamesEdgesTest` and `:app:detekt`, 27 tests, 0 failures, detekt passes.
6. Not changed: no reading (`withoutFeaturing`, `withoutGuests`, `artists`, titles), `NamePairs.kt`, the golden files, the stored `matcher-*-main.tsv.gz`. `origin/main` is still `d7915a9d`.

## Appendix: scripts

Each ran with `python3 -I` from a scratch folder. They need no account and send only public chart songs' titles and artists.

<details><summary><code>probe.py</code></summary>

The store probe (2.3). Run as `python3 -I probe.py JP 54 jp.jsonl > jp-summary.json` and `python3 -I probe.py KR 30 kr.jsonl`. Its YouTube Music functions are unused, as the sandbox gets no song rows.

```python
"""Measure new evidence for YouTube Music rows in another script (Issues #992, #983, #945).

Sample: Apple's public most-played charts of a store (JP or KR). For each chart song that the US store names in
Latin letters, the "link" is the US name, artist and length, as a Spotify link in Latin letters would give.
Truth: the chart store's own name for the song.

For each song it asks:
  main: US search -> first match -> lookup of that id in the home store (what ExactMatcher.namesOf does today).
  a:    a search in the home store with the same Latin query -> results whose US name and artist match the link.
  b:    Deezer search -> ISRC, and whether YouTube Music's player response carries an ISRC for a row.
  c:    MusicBrainz recordings of that ISRC -> their titles.
Then YouTube Music's song search, rows by the artist in another script within 3 s of a known length, each labelled
right (its name is the store's own name) or wrong (another name), and judged by each source:
  proves:    a name the source gives in that script equals the row.
  disproves: the source gives a name in that script and the row is not it.
  silent:    the source gives no name in that script.
Output: JSON lines per song and a summary. Data stays in this folder.
"""
import json, re, ssl, sys, time, unicodedata, urllib.parse, urllib.request

CTX = ssl.create_default_context(cafile="/root/.ccr/ca-bundle.crt")
UA = "matcher-probe/0.1 (research script)"
counts = {}
last = {}


def get(url, host_gap=0.0, body=None):
    host = urllib.parse.urlparse(url).hostname
    wait = last.get(host, 0) + host_gap - time.time()
    if wait > 0:
        time.sleep(wait)
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, headers={"User-Agent": UA, "Content-Type": "application/json", "Accept": "application/json"})
    for attempt in range(4):
        try:
            with urllib.request.urlopen(req, context=CTX, timeout=20) as r:
                last[host] = time.time()
                counts[host] = counts.get(host, 0) + 1
                return json.loads(r.read().decode())
        except Exception as e:  # rate limit or network: back off
            last[host] = time.time()
            time.sleep(5 * (attempt + 1))
            err = e
    print("FAILED", url, err, file=sys.stderr)
    return None


APPLE_GAP = 3.2


def apple(path, **q):
    return (get("https://itunes.apple.com/" + path + "?" + urllib.parse.urlencode(q), APPLE_GAP) or {}).get("results", [])


def norm(s):
    s = unicodedata.normalize("NFKD", s or "").lower()
    return "".join(c for c in s if unicodedata.category(c)[0] in "LN" and unicodedata.category(c) != "Mn")


def east_asian(s):
    return any(unicodedata.name(c, "").startswith(("CJK", "HIRAGANA", "KATAKANA", "HANGUL")) for c in s or "")


def other_script(s):
    return any(c.isalpha() and ord(c) > 0x24F for c in s or "")


def bare(s):
    return re.sub(r"\s*[\(\[（【].*?[\)\]）】]\s*", " ", s or "").strip()


def same(a, b):
    return norm(a) == norm(b) or norm(bare(a)) == norm(bare(b))


def names_of_row(name):
    halves = [h.strip() for h in name.split(" - ")]
    return [name] + (halves if len(halves) == 2 else [])


def length_ms(text):
    m = re.fullmatch(r"(?:(\d+):)?(\d+):(\d\d)", text.strip())
    if not m:
        return None
    h, mi, s = m.groups()
    return ((int(h or 0) * 60 + int(mi)) * 60 + int(s)) * 1000


def ytm_rows(query):
    body = {"context": {"client": {"clientName": "WEB_REMIX", "clientVersion": "1.20240101.01.00", "hl": "en"}},
            "query": query, "params": "EgWKAQIIAWoKEAoQAxAEEAkQBQ=="}
    d = get("https://music.youtube.com/youtubei/v1/search?prettyPrint=false", 1.0, body) or {}
    rows = []

    def walk(o):
        if isinstance(o, dict):
            if "musicResponsiveListItemRenderer" in o:
                it = o["musicResponsiveListItemRenderer"]
                cols = ["".join(run.get("text", "") for run in (c.get("musicResponsiveListItemFlexColumnRenderer", {}).get("text", {}).get("runs", [])))
                        for c in it.get("flexColumns", [])]
                vid = (it.get("playlistItemData") or {}).get("videoId")
                if cols and vid:
                    details = cols[1].split(" • ") if len(cols) > 1 else []
                    rows.append({"id": vid, "name": cols[0], "artist": details[0] if details else "",
                                 "album": details[1] if len(details) > 1 else "", "ms": length_ms(details[-1]) if details else None})
            for v in o.values():
                walk(v)
        elif isinstance(o, list):
            for v in o:
                walk(v)
    walk(d)
    return rows


def ytm_player_has_isrc(video):
    body = {"context": {"client": {"clientName": "WEB_REMIX", "clientVersion": "1.20240101.01.00", "hl": "en"}}, "videoId": video}
    d = get("https://music.youtube.com/youtubei/v1/player?prettyPrint=false", 1.0, body) or {}
    text = json.dumps(d)
    return bool(re.search(r"isrc", text, re.I)), bool(re.search(r"\b[A-Z]{2}[A-Z0-9]{3}\d{7}\b", text))


def main(store, limit, out):
    chart = get(f"https://rss.applemarketingtools.com/api/v2/{store.lower()}/music/most-played/100/songs.json")["feed"]["results"]
    ids = [c["id"] for c in chart]
    home = {}
    for i in range(0, len(ids), 50):
        for r in apple("lookup", id=",".join(ids[i:i + 50]), country=store):
            home[str(r.get("trackId"))] = r
    us = {}
    for i in range(0, len(ids), 50):
        for r in apple("lookup", id=",".join(ids[i:i + 50]), country="US"):
            us[str(r.get("trackId"))] = r
    picked = [i for i in ids if i in home and i in us and other_script(home[i]["trackName"]) and not other_script(us[i]["trackName"])
              and not other_script(us[i]["artistName"])]
    print(f"{store}: chart {len(ids)}, home {len(home)}, US {len(us)}, Latin in US and other script at home: {len(picked)}", file=sys.stderr)
    tally = {}
    with open(out, "w") as f:
        for tid in picked[:limit]:
            started = time.time()
            before = dict(counts)
            h, u = home[tid], us[tid]
            truth, link_title, link_artist, link_ms = h["trackName"], u["trackName"], u["artistName"], u["trackTimeMillis"]
            query = f"{link_title} {link_artist}"
            # main: the US search's first match, then its id in the home store.
            found = [r for r in apple("search", term=query, entity="song", limit=10, country="US")
                     if same(r.get("trackName"), link_title) and norm(r.get("artistName")) == norm(link_artist)]
            lengths = [r["trackTimeMillis"] for r in found if r.get("trackTimeMillis")] or [link_ms]
            main_name = None
            if found:
                looked = apple("lookup", id=found[0]["trackId"], country=store)
                main_name = looked[0]["trackName"] if looked else None
            # a: the home store's search with the Latin query; its results' US names must be the link's.
            a_results = apple("search", term=query, entity="song", limit=10, country=store)
            a_names = []
            if a_results:
                us_of = {str(r["trackId"]): r for r in apple("lookup", id=",".join(str(r["trackId"]) for r in a_results), country="US")}
                for r in a_results:
                    x = us_of.get(str(r["trackId"]))
                    if x and same(x.get("trackName"), link_title) and norm(x.get("artistName")) == norm(link_artist):
                        a_names.append(r["trackName"])
            # b: Deezer's ISRC.
            dz = get("https://api.deezer.com/search/track?" + urllib.parse.urlencode({"q": query}), 0.2) or {}
            dz_hit = next((t for t in dz.get("data", []) if same(t.get("title"), link_title)), None)
            isrc = None
            if dz_hit:
                isrc = (get(f"https://api.deezer.com/track/{dz_hit['id']}", 0.2) or {}).get("isrc")
            # c: MusicBrainz recordings of that ISRC.
            mb_titles = []
            if isrc:
                mb = get(f"https://musicbrainz.org/ws/2/isrc/{isrc}?fmt=json", 1.5) or {}
                for rec in mb.get("recordings", []):
                    mb_titles.append(rec.get("title"))
                    mb_titles += [rel.get("title") for rel in rec.get("releases", []) if False]
            def verdict(given):
                script = [g for g in given if g and other_script(g)]
                if not script:
                    return "silent"
                return "right" if any(same(g, truth) for g in script) else "wrong"
            v = {"main": verdict([main_name]), "a": verdict(a_names), "c": verdict(mb_titles),
                 "main+a": verdict([main_name] + a_names if main_name else a_names)}
            for key, val in v.items():
                t = tally.setdefault(key, {})
                t[val] = t.get(val, 0) + 1
            pair = v["main"] + "->" + v["main+a"]
            tally.setdefault("main to main+a", {})[pair] = tally.setdefault("main to main+a", {}).get(pair, 0) + 1
            judged = v
            isrc_in_player = None
            added = {k: counts.get(k, 0) - before.get(k, 0) for k in counts}
            rec = {"truth": truth, "link": [link_title, link_artist, link_ms], "main_name": main_name, "a_names": a_names,
                   "isrc": isrc, "mb_titles": mb_titles, "player_isrc": isrc_in_player, "verdicts": judged, "requests": added,
                   "seconds": round(time.time() - started, 1)}
            f.write(json.dumps(rec, ensure_ascii=False) + "\n")
            f.flush()
            print(json.dumps({"truth": truth, "main": main_name, "a": a_names[:2], "isrc": isrc, "mb": mb_titles[:2],
                              "v": judged}, ensure_ascii=False), file=sys.stderr)
    print(json.dumps({"store": store, "tally": tally, "requests": counts}, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main(sys.argv[1], int(sys.argv[2]), sys.argv[3])
```

</details>

<details><summary><code>mb_urls.py</code></summary>

MusicBrainz URL relations (2.3). Run as `python3 -I mb_urls.py jp.jsonl`.

```python
"""For each probe song's ISRC: MusicBrainz recordings and their URL relations. Counts recordings linked to a YouTube video."""
import json, sys, time, urllib.request, ssl
CTX = ssl.create_default_context(cafile="/root/.ccr/ca-bundle.crt")
UA = "matcher-probe/0.1 (research script)"
def get(url):
    for i in range(4):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": UA, "Accept": "application/json"}), context=CTX, timeout=20) as r:
                return json.loads(r.read().decode())
        except Exception as e:
            time.sleep(3 * (i + 1)); err = e
    print("FAILED", url, err, file=sys.stderr); return {}
songs = [json.loads(l) for l in open(sys.argv[1])]
n = linked = yt = 0
for s in songs:
    if not s["isrc"]: continue
    n += 1
    recs = get(f"https://musicbrainz.org/ws/2/isrc/{s['isrc']}?fmt=json").get("recordings", [])
    time.sleep(1.2)
    urls = []
    for r in recs[:3]:
        d = get(f"https://musicbrainz.org/ws/2/recording/{r['id']}?inc=url-rels&fmt=json"); time.sleep(1.2)
        urls += [rel.get("url", {}).get("resource", "") for rel in d.get("relations", [])]
    linked += bool(urls)
    hit = [u for u in urls if "youtube.com" in u or "youtu.be" in u]
    yt += bool(hit)
    print(s["truth"], len(recs), hit[:2], file=sys.stderr)
print(json.dumps({"songs_with_isrc": n, "recordings_with_any_url": linked, "with_youtube_url": yt}))
```

</details>

<details><summary><code>plain_vs_japan.py</code></summary>

The matrix comparison (2.4). Run as `python3 -I plain_vs_japan.py matrix.tsv.gz`, on a gzip of `app/build/matcher-matrix-now.tsv` from a `-PmatcherFull` run.

```python
"""Main's stored matrix answers: the "plain" song (no store name in Japanese) against the "japan" song (Japan's store
names it 偽の歌), cell by cell and mode by mode. Same rows, same videos: the only difference is the store name, which is
what idea (a) adds when the by-id lookup gives none."""
import gzip, sys, collections
V = {"fit": "", "alt": "", "single": "single", "best": "", "budokan": "live", "live": "live", "livejp": "live", "short": "short",
     "speedup": "speed up", "ballad": "ballad", "tvedit": "tv edit", "shortlatin": "short", "other": "OTHER", "tiein": "", "tiedash": "",
     "with": "", "hangul": "live", "cyrillic": "OTHER", "latin": "", "chinese": "live", "envivo": "live", "latinlive": "live",
     "acoustic": "acoustic", "offvocal": "instrumental", "prod": "", "subs": "", "mv": "", "reprise": "reprise",
     "own": "", "teaser": "teaser", "english": "english", "firsttake": "first take"}
MODES = ["signed out", "picks the right one", "picks the first", "picks another", "says none", "too slow", "link alone"]
rows = {}
for line in gzip.open(sys.argv[1], "rt"):
    key, ids = line.rstrip("\n").split("\t")
    rows[key] = ids.split(" ")
def verdict(key, id):
    if id == "-": return "nothing"
    _, a, b, v = key.split(" ")
    kind = v if id.startswith("video") else [a, b][int(id[4:])]
    ver = V[kind]
    return "right" if ver != "OTHER" and ver == "" else "wrong"
pairs = collections.Counter(); examples = collections.defaultdict(list)
for key, ids in rows.items():
    if not key.startswith("plain "): continue
    other = "japan " + key[6:]
    for m, (p, j) in enumerate(zip(ids, rows[other])):
        t = (MODES[m], verdict(key, p), verdict(other, j))
        pairs[t] += 1
        if t[1] != t[2] and len(examples[t]) < 3: examples[t].append(f"{key[6:]}: {p} -> {j}")
tot = collections.Counter()
for (m, a, b), n in sorted(pairs.items()):
    tot[(a, b)] += n
    if a != b: print(f"{m:20s} {a:8s} -> {b:8s} {n:6d}  e.g. {examples[(m,a,b)]}")
print("all modes:", dict(tot))
```

</details>

<details><summary>The temporary test (2.4), added at the end of <code>MatcherCasesTest</code> and then removed</summary>

```kotlin
@Test
fun scratchStoreNameUpperBound() {
    val all = tenth + ninth + plain + eighth + seventh + sixth + fifth + fourth + third + second + first + before
    val lines = all.filter { it.knownWrong != null }.map { case ->
        val named = if (case.artist == "Yoko Takahashi") "残酷な天使のテーゼ" to "高橋洋子" else japanese("偽の歌")
        val withName = case.copy(japan = case.japan ?: named)
        val korean = case.copy(korea = "가짜 노래" to "Fake Band")
        "${case.knownWrong}\t${case.what}\t${case.japan != null}\tmain=${case.main}\tnow=${find(case)}\tjapan=${find(withName)}\tkorea=${find(korean)}"
    }
    java.io.File("build/scratch-upper.tsv").writeText(lines.joinToString("\n") + "\n")
}
```

Its output:

```text
992	9 budokan	false	main=song0	now=song1	japan=song1	korea=song1
992	9 budokan picked	false	main=song0	now=song1	japan=song1	korea=song1
992	9 op size	false	main=song0	now=song1	japan=song1	korea=song1
992	9 op size picked	false	main=song0	now=song1	japan=song1	korea=song1
992	plain live	false	main=song0	now=song1	japan=song1	korea=song1
992	plain live asked	false	main=song0	now=song1	japan=song1	korea=song1
992	plain first plain	false	main=song0	now=null	japan=song1	korea=null
992	plain video	false	main=video0	now=video0	japan=video0	korea=video0
992	plain video with no lengths	false	main=video0	now=video0	japan=video0	korea=video0
992	plain video's length unknown	false	main=video0	now=video0	japan=video0	korea=video0
992	plain song's subtitle	true	main=song0	now=song1	japan=song1	korea=song1
992	plain song's credit	false	main=song0	now=song1	japan=song1	korea=song1
992	plain tagged	false	main=song0	now=song1	japan=song1	korea=song1
983	plain other script	false	main=song0	now=song1	japan=song1	korea=song1
992	plain live album	false	main=song0	now=null	japan=null	korea=null
983	plain live in name	false	main=song0	now=null	japan=null	korea=null
992	plain not as close	false	main=song0	now=song1	japan=song1	korea=song1
992	plain not as close though shorter	false	main=song0	now=song1	japan=song1	korea=song1
992	plain closer though longer	false	main=song0	now=song1	japan=song1	korea=song1
992	plain plain's length unknown in kanji	false	main=song0	now=null	japan=song1	korea=null
983	1 rightly doubted	false	main=song0	now=song1	japan=song1	korea=song1
983	1 rightly doubted cyrillic	false	main=song0	now=song1	japan=song1	korea=song1
983	1 pick in its script	true	main=song0	now=song1	japan=song1	korea=song1
992	1 pick passes	false	main=song0	now=song1	japan=song1	korea=song1
983	1 pick fails	false	main=song0	now=null	japan=null	korea=null
983	1 pick another song	true	main=song0	now=song1	japan=song1	korea=song1
983	9 live half	true	main=song1	now=null	japan=null	korea=null
983	2 live half	true	main=song1	now=null	japan=null	korea=null
983	4 ライヴ	false	main=song0	now=null	japan=null	korea=null
983	4 1999 ライヴ	false	main=song0	now=null	japan=null	korea=null
983	4 カヴァー	false	main=song0	now=null	japan=null	korea=null
983	7 own video	false	main=song0	now=song0	japan=song0	korea=song0
983	3 tv size first	false	main=song0	now=song1	japan=song1	korea=song1
983	7 tv	false	main=song0	now=song0	japan=song0	korea=song0
992	2 first in its own script	true	main=song0	now=song0	japan=song0	korea=song0
983	2 own after	false	main=song0	now=song0	japan=song0	korea=song0
983	5 Live at Budokan	false	main=song0	now=null	japan=null	korea=null
983	4 雨 飴	true	main=song0	now=song0	japan=song0	korea=song0
983	5 own album instrumental	false	main=song0	now=null	japan=null	korea=null
983	issue kimini mune kyun	false	main=song0	now=song0	japan=song0	korea=song0
983	945 karaoke	false	main=song0	now=null	japan=null	korea=null
983	945 other song	false	main=song0	now=song0	japan=song0	korea=song0
983	945 other song asked	false	main=song0	now=song0	japan=song0	korea=song0
983	f1 two songs	false	main=song0	now=song0	japan=song1	korea=song0
```

</details>
