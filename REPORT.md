# Mutants of the YouTube Music matcher (`ExactMatcher.kt`)

Group `matcher`, for PR #1335, Issue #1302 and Issue #1010.

1. Work branch: `mutants/matcher`, made from `origin/fix/matcher-issues` at 3e4b5ad.
2. Head SHA: b09b549.
3. Report branch: `scratch/mutants-matcher-report` (this file only).
4. Done condition: not fully met. Of the ledger's rows, 4 still survive (24, 26, 32, 33) and 3 are equivalent but not excluded, as the exclusion file does not exist (45, 51, 53). The touched tests pass, detekt passes, and the branch is pushed.

## Setup problems

1. No new setup problems. The recipe in `SETUP.md` of `scratch/mutants-logic-report` worked as written.
2. The brief names `AppMutationExclusions.java`. That file does not exist on this branch: `tools/pitest-changed-lines/` has only `ChangedLinesFactory.java` and `GeneratedCode.java`. So I excluded nothing. The section **Exclusion proposals** lists the mutants that I show to be equivalent, for the parent to exclude.
3. A PIT run over all 2,278 mutants of the file with the 3 main matcher classes takes about 41 minutes here. With all 22 classes that reach the file, it does not fit in the time. So the last measurement has two parts: all lines with 3 classes, then the open lines again with all 22 classes.

## Bugs found

1. Fixed in b09b549: a link titled with marks only (for example "♪♪♪") opened a YouTube Music row named only by a credit, such as " (with Bjørk)" or " (tv anime "Bjørk" opening theme)".
   a. Cause: `withoutLatinCredit` cut the credit off and left a blank name. `SongNames.same` keeps only letters and digits, so a blank name and "♪♪♪" are the same name.
   b. Fix: `withoutLatinCredit` keeps the title when nothing is before the credit.
   c. Test: `MatcherCasesTest.aLatinSpellingMustMatchAKnownTitle` has the two rows. Before the fix the two cases opened `song0`. Now no row opens.
   d. The mutant that showed it is ledger row 47 (the `open < 1` boundary in `withoutLatinCredit`). The rewrite removed that check.
2. Two edge cases are written down for a maintainer. The brief allows no issue from this task. Tests hold the current answer of each:
   a. Apple can list an edition without a length (`trackTimeMillis` 0) on a live album. Then a plain-titled link opens the live row first. The same edition with a length opens the studio row. `MatcherCasesTest.anEditionWithoutALengthIsNoSecondTimedEdition` holds it. The cause is `takeOnAlbum`: Apple lists the song on a live album, so a live row can be the song.
   b. A row name that ends with U+0085 (a line break that `trim()` keeps) is not read as a take, so `takeSaysLive` gives no answer. `MatcherCasesTest.eachNoteOfALinkedTakeIsReadOnItsOwn` holds it. I saw no real service send such a name.

## The ledger's 56 rows

Measured with `ledgermap3.py`: each base mutant of `pit0.xml` is found again at the head by class, method, mutator, description and bytecode index. The status is from the last full run, then from the recheck with all 22 classes.

| Outcome | Rows | Count |
| --- | --- | --- |
| Not in this file at the start (the method does not exist at 3e4b5ad) | 13, 54, 55 | 3 |
| Caught already at the start | 9, 10, 11, 22, 35, 40, 56 | 7 |
| Killed by a new or changed test | see the list below | 36 |
| Rewritten away | 4, 28, 47 | 3 |
| Equivalent, exclusion proposed | 45, 51, 53 | 3 |
| Not done | 24, 26, 32, 33 | 4 |
| Total | | 56 |

1. Caught already. PIT at 3e4b5ad (`pit0.xml`) reports each as KILLED:
   a. Row 9: `aRerecordingCannotReplaceASongEvenWhenItsLengthMatches`.
   b. Row 10: `eachNoteOfALinkedTakeIsReadOnItsOwn` at the head. At the start, an existing test.
   c. Row 11: an existing test at the start. Now `aPlainTitlesStudioRowStaysTheSongUpToEightSecondsOffTheLink`.
   d. Row 22: `aLiveTagByItselfDoesNotMakeAnotherTitleTheLiveRecording`.
   e. Row 35: `anExplicitlyRequestedLiveRecordingChoosesTheLiveAlbum`.
   f. Row 40: `theOfficialSongBeatsAnUploadWhenAppleKnowsALongerEditionOfIt`.
   g. Row 56: `anAlbumLinksLengthPicksItsRow`.
2. Killed by a new or changed test. PIT names the first test that kills each:
   a. Rows 1, 2, 3, 5: `ExactMatcherTest.aQueuedYouTubeVideoKeepsItselfAndTheQueueIsSaved`.
   b. Row 6 (timed out at the start): `qobuzsOtherStoreSendsNoSecondTryTheMomentTheFirstAnswers`. `qobuzsOtherStoreTakesTheFirstTrysAnswerWhenItComesBeforeTheSecondsAndDoesntWaitForTheSecond` now also sees that the second try waits for its timer.
   c. Row 7: `bandcampPageNamesMustBeTheWholeArtistName`.
   d. Row 8: `youTubeOnlyOpensSongsFromTheSameSearch` (changed).
   e. Rows 12, 30: `aPlainTitlesStudioRowStaysTheSongUpToEightSecondsOffTheLink`.
   f. Row 14: `aPartsNumberCanEndInAnyDigit`.
   g. Rows 15 to 19: `everyRomanNumeralNamesItsPart`.
   h. Rows 20, 21: `liveVerOrVersionAtTheEndSaysLive`.
   i. Row 23: `theLinksLengthPicksNoLiveTakeOfANamedPart`.
   j. Rows 25, 27, 29, 31, 34: `eachNoteOfALinkedTakeIsReadOnItsOwn`.
   k. Rows 36, 52: `thePickerReadsADiscoNoteOnASongsAlbumAtAnyLength`.
   l. Rows 37, 38, 39: `aPickedPartCanBeNamedInAVideosHalfOrASongsAlbum`.
   m. Row 41: `aRowWhoseLengthCannotBeReadBeatsOneFarOff`.
   n. Row 42: `aSongNamedOtherwiseAtHomeIsItUpToTheSameLengthGiveOrTakeEightSeconds`.
   o. Row 43: `anEditionWithoutALengthIsNoSecondTimedEdition`.
   p. Row 44: `aPartWithNoNameIsNoPartToPick`.
   q. Row 46: `aLatinSpellingIsHeldToTheJapaneseReadingOnlyWithAMacron`.
   r. Rows 48, 49, 50: `aLatinSpellingMustMatchAKnownTitle`.
3. Rewritten away:
   a. Row 4 (`lookUp`'s loop counter, timed out): 7c24fcf asks a queue's song at most twice without a loop.
   b. Row 28 (the `+` in `takeSaysLive`): 6632b8b reads a bracket note without bounds that can never fail.
   c. Row 47 (the boundary in `withoutLatinCredit`): b09b549, the bug fix above.
4. Equivalent, with an exclusion proposed below: rows 45, 51 and 53.
5. Not done:
   a. Rows 24 and 26: `takeSaysLive` returns `false` where it returns `null` (lines 1843 and 1852). Only `linkedEditionInAnotherScript` tells the two apart. I tried 12 row names whose notes cannot be read (an unclosed bracket, a glued dash, a trailing U+0085, an unknown note) in 8 search shapes, with a live and a studio linked edition, in both row orders. The real code and both hand mutants opened the same row in every case. Inferred: when that step would return the unreadable row, the length checks after it open the same row. Not shown equivalent.
   b. Rows 32 and 33: `takeDash`'s `at - 1` and `at + 1` swapped (line 1873). Each mutant checks one side of the dash twice. `eachNoteOfALinkedTakeIsReadOnItsOwn` has dashes glued on each side ("Live- 2012", "Live -2012"). They do not catch these mutants: an earlier stage decides those rows first. Not shown equivalent.

## Issue #1302's 20 groups

"Start" is PIT at 3e4b5ad (`pit0.xml`). "Now" is the head, after the recheck with all 22 classes. A count is the mutants that are not KILLED (SURVIVED or NO_COVERAGE).

| # | Function | Start | Now | Outcome |
| --- | --- | --- | --- | --- |
| 1 | `findOnYouTubeMusic` | 12 | 0 | Killed. All 129 mutants of the function at the head are KILLED. `anAlbumLinksLengthPicksItsRow` and `youTubeOnlyOpensSongsFromTheSameSearch` (changed) kill three of the start's open mutants by the same bytecode index. The other nine changed index after the edits to the function (b50e41a removed the loose album branch), so I cannot pair them one to one. |
| 2 | `pickerMayKnowSong` | 2 | 2 | Still live: the two `return true` at 1072 and 1073. Not worked on. |
| 3 | `pickerNamesDifferentSongTake` | 1 | 1 | Still live: the negated conditional at 1084. Not worked on. |
| 4 | `knownVideoFitsSource` | 3 | 3 | Still live: 1110 (no coverage), 1111, 1116. Not worked on. |
| 5 | `safeVideoBesideAmbiguousSongs` | 2 | 0 | Killed: `onlyRowsThatCouldBeTheSongHideALongerVideo`, `unrelatedAmbiguousSongsDoNotHideTheArtistsVideo` (changed). |
| 6 | `resolveNamesAndCandidate` | 0 | 0 | Killed already: `anEmptySongSearchDoesNotAskDeezerForAnArtistName`. |
| 7 | `videoRecordingTitle` | 1 | 0 | Killed: `anArtistCreditedOnlyWithAMarkIsNoVideoPrefix`, `anArtistPrefixDoesNotHideTheSameVideo` (changed). |
| 8 | `pickKnownStudioBesideLive` | 7 | gone | Rewritten away (c9e9d05). No search got past its first check. The full matrix opens what it did without it. `aStudioRowBesideALiveRowOfTheSameNameIsAPlainTitlesSong` holds the one shape that reached its last line. |
| 9 | `fitsLinkedEdition` | 2 | 2 | Still live: `|| edition.live` and `return true` at 1349. Not worked on. |
| 10 | `chooseNamedRecording` | 1 | 1 | Still live: `return null` at 1364. Not worked on. |
| 11 | `songRow` | 4 | 4 | Still live: 1433, 1436 (no coverage, 2), 1437. Not worked on. |
| 12 | `rowsBesideAnArtistVideo` | 4 | 4 | Still live: 1446 (2), 1447, 1450. Not worked on. |
| 13 | `fitsUntranslatedSong`, `ambiguousSourceEdition` | 2 | 2 | Still live: 1514, and the getter at 2030. Not worked on. |
| 14 | `equivalentAlbumReleases` | 5 | 5 | 1538 (`emptySet`), 1541 and 1548 (the `group.size > 1` boundaries) are equivalent: exclusions proposed. 1541 (negated) and 1543 are still live. `sourceNamesBilingualRelease`, which ran before this step, is rewritten away (40e1124). |
| 15 | `pickedFrom` | 3 | 1 | Two are killed: `thePickerReadsADiscoNoteOnASongsAlbumAtAnyLength` and `aPickedPartCanBeNamedInAVideosHalfOrASongsAlbum`. The `<` boundary in `minOfOrNull` at 1905 is equivalent: exclusion proposed. |
| 16 | `tooShortToBeTheSong`, `isTheSongInAnotherScript` | 2 | 2 | 2405 (`> 0x7f` boundary) is equivalent: exclusion proposed. 2409 (`return true`) is still live. Not worked on. |
| 17 | `pickedVideoTake` | 2 | 2 | Still live: 1940, 1941. Not worked on. |
| 18 | `primaryEdition`, `hasAmbiguousSourceEdition`, `appleRecordingIds`, `appleIds` | 2 | 2 | The three mutants at 2147 are killed by `MatcherRecordingEvidenceTest.aMissingAppleRecordingIdCannotProveACandidate`. Still live: the boundaries at 2134 and 2152. Not worked on. |
| 19 | `namedAtHome` | 2 | 1 | One of 2308 is killed by `MatcherRealAnswersTest.songsNamedOtherwiseOnYouTubeMusicOpenTheArtistsOwn`. The other is still live. Not worked on. |
| 20 | `videoNamesDifferentEdition` | 1 | 1 | Still live: 2568. Not worked on. |

"Not worked on" means I gave the ledger rows first priority, as the brief's done condition names them, and did not reach these mutants.

## Exclusion proposals

`AppMutationExclusions.java` does not exist, so these are proposals. Each one is narrow: class `ExactMatcher`, the method, the mutator and the description. Each line holds other mutants that PIT must keep.

1. `isTheSongInAnotherScript`, line 2405, `ConditionalsBoundaryMutator` (ledger row 45): `it.isLetter() && it.code > 0x7f`. The mutant also takes U+007F (DEL), which is not a letter, so `isLetter()` is already false there.
2. `titleIn`, line 2596, `ConditionalsBoundaryMutator` (ledger row 51): `letters.any { it.code > 0x7f }`. `letters` comes from `SongNames.normalize`, which keeps only letters and digits, so it never holds U+007F.
3. `pickedFrom`, line 1905, `ConditionalsBoundaryMutator` (ledger row 53, Issue #1302 group 15): the `<` inside `minOfOrNull`. Two equal offsets give the same minimum either way.
4. `equivalentAlbumReleases`, line 1538, `EmptyObjectReturnValsMutator` (Issue #1302): PIT puts Java's empty set in place of Kotlin's. Both are an empty set to every caller.
5. `deezerNames`, line 2225, `EmptyObjectReturnValsMutator` (Issue #1302): the same for Java's and Kotlin's empty list.
6. `equivalentAlbumReleases`, lines 1541 and 1548, `ConditionalsBoundaryMutator` (Issue #1302): `group.size > 1`. A group comes from `groupBy`, so it has at least one row. A group of one row is never ambiguous in `anotherScriptRows`, and `appleSongRow` returns one row through `chooseNamedRecording` first.
7. `beforeTrailingWord`, line 1971, `ConditionalsBoundaryMutator` (Issue #1302): `start < 1`. The input is a trimmed title, so the word starts at index 1 only after a leading space.
8. `indistinguishableCandidates`' `size > 1` boundary (Issue #1302): PIT does not list it at the head (no surviving mutant in that method). No exclusion is needed now.

## Rewrites

Each rewrite keeps what opens for every search the tests make. The tests named show it.

1. b50e41a: the loose album branch of `findOnYouTubeMusic` is gone. No lookup reaches it: only a song is looked for loosely, for a queue.
2. 6632b8b: `takeSaysLive` and `takeNoteEnd` read a bracket note without bounds that can never fail. This removed ledger row 28. `eachNoteOfALinkedTakeIsReadOnItsOwn` holds the notes.
3. 7c24fcf: `lookUp` asks once, and once more for a queue, without a `repeat` loop. A flipped loop counter asked forever, so PIT could only time out (ledger row 4). `aQueueAsksAgainOnceWhenASongsSearchFailsButNotWhenItFindsNothing` holds the one retry, that the retry is as loose as the first ask, and that a single song is asked once.
4. c9e9d05: `pickKnownStudioBesideLive` is gone. No search of the three matcher classes got past its first check. Without the step, every cell of the full matrix (`-PmatcherFull`) and all matcher classes open what they did. `aStudioRowBesideALiveRowOfTheSameNameIsAPlainTitlesSong` holds the one shape that reached its last line.
5. 40e1124: `sourceNamesBilingualRelease` is gone. PIT caught none of its 11 mutants. Without the step, the full matrix and the matcher classes open what they did. Its own case, `theTimedBilingualReleaseWinsWhenOnlyItFitsTheLinkedLength`, opens the timed release through a later step.
6. 858acb0: the detekt baseline loses its `lookUp` entry. It named a signature that returns `Match`, which matched nothing at the start of this branch.
7. b09b549: `withoutLatinCredit` keeps a title with nothing before its credit. This is the bug fix above.

## PIT numbers

All runs use `:app:pitestDebug` after `./gradlew --stop`, with `-PmutateLines` and `-PmutateTests`.

| Run | Commit | Lines | Test classes | Killed | Survived | No coverage | Timed out |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Start | 3e4b5ad | all | matcher classes | 2135 | 124 | 41 | 3 |
| Earlier full | mid-branch | all | 3 | 2181 | 94 | 20 | 3 |
| Last full | 858acb0 | all (2278 mutants) | 3 | 2184 | 76 | 17 | 1 |
| Recheck | b09b549 | the lines that were not all killed, plus 2443 to 2452 (93 lines) | 22 | 216 | 62 | 12 | 1 |
| Line 98 | b09b549 | 98 | 22 | 1 | 0 | 0 | 0 |

1. The 3 classes are `ExactMatcherTest`, `MatcherCasesTest` and `MatcherEditionsTest`.
2. The 22 classes are every test class that reaches `ExactMatcher`: `ExactMatcherTest`, `HistoryStoreTest`, `LinePlayerPageTest`, `LinkResolverTest`, `LiveChordSweepTest`, `LongPagesTest`, `MainActivityTest`, `MainViewModelTest`, `MatchReplayTest`, `MatcherCasesTest`, `MatcherEditionsTest`, `MatcherEvidenceTest`, `MatcherRealAnswersTest`, `MatcherRecordingEvidenceTest`, `PagesReadAsMainReadTest`, `PlaybackTest`, `PracticeCardsTest`, `PracticeTriesTest`, `QobuzNumbersTest`, `SyncSetTest`, `TakesTest`, `LookupCacheTest`.
3. Combined at the head (2,275 mutants; b09b549 removed 3): KILLED 2200, SURVIVED 62, NO_COVERAGE 12, TIMED_OUT 1. The mutants outside the rechecked lines are the last full run's KILLED ones. The last full run also had one survivor at line 98 (the default wall clock), which my recheck list left out by mistake. A separate run with all 22 classes kills it: `MainActivityTest.anIncomingLinkRefreshesItsSavedAlbumAndKeepsItsNameHold`.
4. The one timed-out mutant is in `otherQobuzLink` (line 767, the removed `SelectBuilder.invoke`). It is not in the ledger or in Issue #1302. A removed `select` clause waits for the whole timer, so PIT can only time out. A timeout counts as caught.
5. Other mutants still live at the head that are in neither list: `LookupCache.save` calls (191, 572), `findOnAppleMusic` (500), `findOnQobuzStore` (794), `isOnArtistsOwnPage` (850), `pickedByAlbum` (1027, 1028), `namedPickerSong` (1090, 1091), `appleSongRow` (1327), `deezerSongRow` (1465, 1470), `repeatsSourceTitle` (1574 to 1577), `matchingVideo` (1586), `unconfirmedVideoText` (1638), `linkedEditionInAnotherScript` (1834), `takeSaysLive` (1863), `videoReadingMatches` (1976), `namesOf` (2114), a coroutine body (2164), `editionAlbum` (2171), `deezerLength` (2176), `videoTitleMatches` (2481), `parenthesizedAlias` (2523), `creditedVideoTitle` (2552), `removeVideoNames` (2577), and getters at 150, 478, 2042, plus `findOnQobuz` (739) and `withoutOtherTakes` (1004) without coverage. I did not work on them.

## Commands run

1. PIT: `~/.cache/agent-cache/crosstune-mutants/pit.sh NAME "LINES" "TESTS"`. It runs `./gradlew --stop`, then `./gradlew --build-cache --configuration-cache :app:pitestDebug -PmutateLines=FILE -PmutateTests=TESTS`. Results are above. The last full run took 2465 s. The recheck took 1142 s.
2. Tests: `./gradlew :app:testDebugUnitTest --tests ...` for `ExactMatcherTest`, `MatcherEditionsTest`, `MatcherCasesTest`, `NamesGoldenTest`, `MatcherEvidenceTest`, `MatcherRealAnswersTest`, `MatcherRecordingEvidenceTest`, `MatchReplayTest`, `TakesTest`, `LinkResolverTest`. All pass at b09b549 (152 s).
3. The full matrix: `./gradlew :app:testDebugUnitTest --tests '*MatcherCasesTest*' -PmatcherFull`. It passed without `pickKnownStudioBesideLive` (909 s), and without both removed steps together with 7 more classes (1004 s).
4. detekt: `./gradlew :app:detekt` passes at b09b549 with 0 code smells.
5. Hand mutants: I changed one line of `ExactMatcher.kt` with `sed`, ran a probe test that prints the opened rows, and put the file back from the committed copy. I used this to look for a search that tells a mutant apart (rows 24, 26, 32, 33, and the removed steps).

## Measured and inferred

1. Measured: every PIT number above, the ledger mapping, the per-group counts, the test runs, the full matrix runs and detekt.
2. Measured: the bug. Before b09b549 two cases of `aLatinSpellingMustMatchAKnownTitle` opened `song0`. After it, none opens.
3. Measured: the two removed steps change no answer of the full matrix or the matcher classes.
4. Inferred: rows 24 and 26 may be equivalent. The length checks after `linkedEditionInAnotherScript` seem to open the same row. I did not prove it for every input.
5. Inferred: rows 32 and 33 are decided by an earlier stage in every search I built. I did not prove that no search reaches them.
6. Inferred: the equivalents in **Exclusion proposals**, from reading the code. Items 1 and 2 follow from what a letter is and what `normalize` keeps.
7. The ledger mapping matches base and head mutants by method, mutator, description and bytecode index. Where a method changed, the nearest index is taken. I checked the open rows by hand.
8. A killer name is the first test PIT reports. Other tests may kill the same mutant.
9. Some mutants that survived with 3 classes are killed by `ExactMatcherTest` in the recheck (2190 `addDeezerNames`, 1270 a coroutine body). Inferred: PIT's kill of these depends on timing. The recheck's result is the one in the table.
