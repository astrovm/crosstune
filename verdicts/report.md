# Ledger verdicts for PR #1315

Each row of `ledger/NAME.tsv` on this branch has one verdict, measured at `d5c36db9` of `t3/fix-missed-mutants` (origin/main f2e7ff26 merged in).

1. The verdicts:
   a. Caught: a test at the ledger commit 2f5b9ae6c catches the mutant at the head, or PIT stops it with a timeout or a memory error.
   b. Killed: a test this PR added or changed catches it.
   c. Rewritten: the method is still there, but the mutant is not.
   d. Excluded: `AppMutationExclusions` leaves it out, with a one-line reason and a test in `tools/pitest-changed-lines`.
   e. Gone: the method is not there any more.
   f. No verdict: the mutant survives at the head.
2. CI at the head: `./gradlew :app:ci :pitest-changed-lines:test` passes (run here in two parts, unit tests then `:app:ci`, as one run at once ran out of the sandbox's 15 GB).
3. Row numbers below are line numbers in the `.tsv` file, counted from 1.
4. `verdicts.json` has each row with its paired mutant: the PIT part, the line at the head, the status and the killing test. For Readings rows 29, 30, 58 and 59 it is the mutant part D01 saw survive, which the exclusions now leave out.

## The PR branch

- Merges of origin/main, with no rebase and no force push:
  - 427b3c27 merged origin/main at d5a980a1 (with PR #1322, which moved the ChatGPT help and the offline keeping out of `MainViewModel`). The `LyricsFinder.kt` conflict kept both sides.
  - 877f153e pulled the owner commit 5f98b294 (`readings-golden.tsv`).
  - 2b303c38 merged origin/main at 56d3a918 (PR #1403, #1416, #1397, #1419). In the `LyricsFinder.kt` conflict, main drops NetEase words under every version (`discardNetEase`), and this branch reads `picked.own`. Both are kept.
  - fac92f91 merged origin/main at f2e7ff26 (PR #1414, #1398, #1431), with no conflict. It moved 6 places of the exclusions in `MainActivity.kt` and `MainViewModel.kt`; d5c36db9 moves them to where that code is now.
- After the merges, `git diff --name-only origin/main HEAD` and `git diff --name-only origin/main...HEAD` list the same files: only this PR's own.
- Commits on top since the first merge, oldest first:
  - `f19b767b` chore(pitest): move the exclusions that name a line to where main's merge put those lines
  - `d4add5dc` test(pitest): hold each line an exclusion names to the code on it
  - `c3633d3a` chore(pitest): move SungTiming's excluded lines to where main's timing changes put them
  - `648fd607` test(readings): hold each script's block edges, given readings and old kana to what they read
  - `32a71f65` test(fixes): Back from the list of fixes closes it
  - `085b4e40` test(pitest): leave out the Readings mutants that change nothing read
  - `f6d5fb9f` test(pitest): leave out the kana range and given-reading cut mutants that change nothing
  - `dd43295b` test(readings): a dot after katakana and the first CJK stroke are read at the edge of their blocks
  - `6302b1a0` test(player): a song paused in its app is not played till the app says it plays
  - `0430c57c` test(pitest): leave out the lost-letter boundary at DEL, which is no letter
  - `cd787517` test(lyrics): a one-letter capital that lost its accented letter keeps only its first capital
  - `30d624e4` test(pitest): leave out the empty-spelling boundary of a respelled word, as a spelling is never empty
  - `d1fab0cd` test(readings): a word UniDic says with じ keeps the ぢ it is listed with
  - `25636a62` test(readings): unread kana with a small katakana stays as written, and a dot takes the hiragana reading
  - `107f745a` test(pitest): leave out the old-kana token edge, classical れ and one-letter adjective boundaries, which no word reaches
  - `29b24eda` fix(pitest): leave out only the first and last subtractions of a given reading's cut, as the middle one is caught
  - `78e212ab` test(matcher): a lone best-of row beside a live row of its name stays ambiguous
  - `7be9ef58` fix(pitest): keep the lone best-of row boundary in the matcher, and name PR #1335's lines for the album rule
  - `15737a96` test(lyrics): a swipe back to where it started, or of just a quarter of the width, skips nothing
  - `0c5bfb13` fix(pitest): keep the song swipe's direction and distance boundaries, which a test now catches
  - `0f60e453` test(visuals): each asset read for the visuals is closed once read
  - `a453a5c2` fix(pitest): keep the visuals' asset closes, which a test now catches
  - `ee2d7c01` test(lookup): wait for a held lookup's calls to end, not for a set time
  - `f4567d57` test(visuals): see the frame wait by interrupting it, not by the wall clock
  - `21bd1962` fix(pitest): hold every exclusion to its class, method and lines, and fail when one matches code outside them
  - `3f3b1f76` test(visuals): see each copied texture file closed, and the asset closed when no copy can be made
  - `8952fb6c` fix(pitest): leave out only the texture file's close on a copy that fails midway, which no JVM file can do
  - `b6c917cc` test(visuals): count each texture file's close, a copy cut short by a breaking asset included
  - `c0ead0fc` fix(pitest): keep the texture file's close on a copy cut short, which MilkdropTest now sees
  - `cdd3b1e4` test(visuals): wait for a frame on Android's clock, at a millisecond short of it and at it, and see the wait is the renderer's
  - `970da7b7` test(lookup): hold a lookup once it's asked, and wait for its own jobs to end, with no time limit on the hold
  - `9c711d88` fix(pitest): hold each place to every line of its text, and each mutant it leaves out to a list
  - `55766f1b` fix(pitest): fail the census on app classes built from other sources than the checkout's
  - `c024416e` test(pitest): name what a moved place's line holds now, where its code went, and the lines and hash to set
  - `d5c36db9` chore(pitest): move the places main's merge moved in MainActivity and MainViewModel

## Counts per verdict

5. Caught: 373.
6. Killed: 359.
7. Rewritten: 535.
8. Excluded: 121.
9. Gone: 181.
10. No verdict: 38.
11. Total: 1607 ledger rows.
12. `verdicts.json` has 1609 entries: these 1607 ledger rows and the 2 PR #1419 rows at the end of this report (`"extra": true`). Over all 1609: 373 caught, 359 killed, 535 rewritten, 123 excluded, 181 gone, 38 no verdict. The counts above and `counts.tsv`'s TOTAL row are the ledger's alone; its EXTRA and ALL rows add the PR #1419 rows.

## Counts per ledger file

| File | Rows | Caught | Killed | Rewritten | Excluded | Gone | No verdict |
|---|---|---|---|---|---|---|---|
| BorrowedTimings | 18 | 0 | 15 | 1 | 2 | 0 | 0 |
| CardTypesPanel | 45 | 14 | 23 | 5 | 3 | 0 | 0 |
| Choices | 9 | 0 | 4 | 1 | 4 | 0 | 0 |
| Chords | 21 | 7 | 4 | 5 | 5 | 0 | 0 |
| Components | 17 | 1 | 13 | 3 | 0 | 0 | 0 |
| CrosstuneScreen | 130 | 7 | 27 | 49 | 8 | 39 | 0 |
| CrosstuneWidget | 18 | 11 | 3 | 0 | 4 | 0 | 0 |
| ExactMatcher | 56 | 7 | 5 | 2 | 3 | 1 | 38 |
| FixCenter | 56 | 25 | 6 | 18 | 7 | 0 | 0 |
| FloatingLyrics | 18 | 9 | 3 | 4 | 0 | 2 | 0 |
| FloatingLyricsService | 65 | 57 | 3 | 3 | 2 | 0 | 0 |
| LayerSwipe | 10 | 10 | 0 | 0 | 0 | 0 | 0 |
| LyricsFinder | 67 | 26 | 18 | 15 | 0 | 8 | 0 |
| LyricsScreen | 177 | 14 | 22 | 98 | 31 | 12 | 0 |
| MainViewModel | 281 | 18 | 53 | 165 | 4 | 41 | 0 |
| MetadataParsers | 17 | 4 | 4 | 5 | 3 | 1 | 0 |
| Milkdrop | 73 | 13 | 39 | 7 | 7 | 7 | 0 |
| Playback | 65 | 49 | 3 | 11 | 0 | 2 | 0 |
| PlayerScreen | 9 | 3 | 5 | 0 | 0 | 1 | 0 |
| Practice | 54 | 32 | 9 | 5 | 0 | 8 | 0 |
| PracticeList | 23 | 5 | 8 | 9 | 1 | 0 | 0 |
| PracticeScreen | 73 | 21 | 28 | 14 | 5 | 5 | 0 |
| Readings | 59 | 19 | 19 | 0 | 21 | 0 | 0 |
| ServiceApis | 11 | 4 | 7 | 0 | 0 | 0 | 0 |
| SettingsScreen | 175 | 2 | 13 | 105 | 3 | 52 | 0 |
| ShazamSignature | 2 | 0 | 0 | 0 | 2 | 0 | 0 |
| SongNames | 9 | 4 | 4 | 1 | 0 | 0 | 0 |
| SungReadings | 9 | 1 | 4 | 2 | 0 | 2 | 0 |
| SungTiming | 15 | 6 | 0 | 4 | 5 | 0 | 0 |
| SungWords | 25 | 4 | 17 | 3 | 1 | 0 | 0 |
| **Total** | **1607** | **373** | **359** | **535** | **121** | **181** | **38** |

## The 8 Readings.kt rows of the last round

13. Row 12: line 989, `spelled`, NegateConditionalsMutator, index 195. Killed by ReadingsEdgesTest.aWordUniDicSaysWithじKeepsTheぢItIsListedWith. Found by running the 1,889 UniDic entries said with じ where the lemma has ぢ or another letter, in 6 line contexts (9,120 lines): 1,355 read otherwise with this mutant.
14. Row 13: line 989, `spelled`, NegateConditionalsMutator, index 198. Killed by the same test. The same 9,120 lines: 4,329 read otherwise with this mutant.
15. Row 27: line 1230, `getUnreadKatakana`, ConditionalsBoundaryMutator, index 37. Killed by ReadingsEdgesTest.kanaTheDictionaryCantReadInEitherFormStayAsWritten (光ァヽタ). Found in 346,500 generated lines of a kanji and katakana runs with ァ next to an unread piece: 4,368 read otherwise, each with ヽ or ヾ.
16. Row 28: line 1230, `getUnreadKatakana`, ConditionalsBoundaryMutator, index 40. Killed by the same test (夜ニ・ー). Found in 65,000 generated lines with ・ next to an unread piece: 5,600 read otherwise.
17. Row 29: line 1871, `classical`, ConditionalsBoundaryMutator, index 268. Excluded. `over` is the kana over the kanji. It is only れ when a kanji is read as れ alone, and no IPADIC entry (392,126), no UniDic entry (756,463) and no line of the app's reading lists reads a kanji so. Given readings are read after this step.
18. Row 30: line 1989, `stemOfVerb`, ConditionalsBoundaryMutator, index 12. Excluded. No adjective piece is one letter: no IPADIC or UniDic adjective has a one-letter form, and the adjective pieces the app makes end in い or え after a stem, or are だりい.
19. Row 58: line 899, `modernPiece`, ConditionalsBoundaryMutator, index 786. Excluded. Each token starts and ends at `origins` of a letter, which is where a letter or a pair of the old spelling starts, or at the end. A pair's change is its second letter, so it is never there. A changed ひ, ふ or へ makes one letter, so it is at a token edge only if a token starts on it, and line 891 returns null first. Measured too: 709,731 generated old-kana lines, 0 read otherwise, and an instrumented copy saw the edge 0 times in 384,294 checks.
20. Row 59: line 899, `modernPiece`, ConditionalsBoundaryMutator, index 793. Excluded, for the same reason as row 58, at the token's other edge.

## Rows with no verdict

### ExactMatcher.kt

21. These survive at this head. Their tests are on PR #1335 (`mutants/matcher`), which is not merged. A merge with it conflicts in `ExactMatcher.kt` and `LyricsFinder.kt`.
22. Row 1: line 227, `matchForQueue`, NegateConditionalsMutator. Needs: ExactMatcherTest.aQueuedYouTubeVideoKeepsItselfAndTheQueueIsSaved.
23. Row 2: line 227, `matchForQueue`, NegateConditionalsMutator. Needs: ExactMatcherTest.aQueuedYouTubeVideoKeepsItselfAndTheQueueIsSaved.
24. Row 3: line 227, `matchForQueue`, NullReturnValsMutator. Needs: ExactMatcherTest.aQueuedYouTubeVideoKeepsItselfAndTheQueueIsSaved.
25. Row 5: line 468, `youtubeQueue`, VoidMethodCallMutator. Needs: ExactMatcherTest.aQueuedYouTubeVideoKeepsItselfAndTheQueueIsSaved.
26. Row 7: line 1024, `isOnArtistsOwnPage`, ConditionalsBoundaryMutator. Needs: bandcampPageNamesMustBeTheWholeArtistName.
27. Row 8: line 1040, `findOnYouTubeMusic`, NullReturnValsMutator. Needs: youTubeOnlyOpensSongsFromTheSameSearch (as PR #1335 changes it).
28. Row 12: line 1825, `namedLinkedEdition`, ConditionalsBoundaryMutator. Needs: aPlainTitlesStudioRowStaysTheSongUpToEightSecondsOffTheLink.
29. Row 14: line 1892, `partWithLabel`, NegateConditionalsMutator. Needs: aPartsNumberCanEndInAnyDigit.
30. Row 18: line 1904, `romanPart`, NegateConditionalsMutator. Needs: everyRomanNumeralNamesItsPart.
31. Row 19: line 1905, `romanPart`, NegateConditionalsMutator. Needs: everyRomanNumeralNamesItsPart.
32. Row 20: line 1913, `liveAtEnd`, NegateConditionalsMutator. Needs: liveVerOrVersionAtTheEndSaysLive.
33. Row 21: line 1913, `liveAtEnd`, NegateConditionalsMutator. Needs: liveVerOrVersionAtTheEndSaysLive.
34. Row 23: line 1977, `plainLinkedTitle`, BooleanTrueReturnValsMutator. Needs: theLinksLengthPicksNoLiveTakeOfANamedPart.
35. Row 24: line 1997, `takeSaysLive`, BooleanFalseReturnValsMutator. Needs: anotherRowOfTheSongsNameOpensAtTheLinksLengthOnlyWhenItsNotesCanBeRead.
36. Row 25: line 1997, `takeSaysLive`, BooleanTrueReturnValsMutator. Needs: eachNoteOfALinkedTakeIsReadOnItsOwn.
37. Row 26: line 2006, `takeSaysLive`, BooleanFalseReturnValsMutator. Needs: anotherRowOfTheSongsNameOpensAtTheLinksLengthOnlyWhenItsNotesCanBeRead.
38. Row 27: line 2006, `takeSaysLive`, BooleanTrueReturnValsMutator. Needs: eachNoteOfALinkedTakeIsReadOnItsOwn.
39. Row 28: line 2011, `takeSaysLive`, MathMutator. Needs: no test: PR #1335 rewrites it away (6632b8b reads a bracket note without a bound that can fail).
40. Row 29: line 2021, `takeNoteEnd`, MathMutator. Needs: eachNoteOfALinkedTakeIsReadOnItsOwn.
41. Row 30: line 2021, `takeNoteEnd`, ConditionalsBoundaryMutator. Needs: aPlainTitlesStudioRowStaysTheSongUpToEightSecondsOffTheLink.
42. Row 31: line 2022, `takeNoteEnd`, EmptyObjectReturnValsMutator. Needs: eachNoteOfALinkedTakeIsReadOnItsOwn.
43. Row 32: line 2027, `takeDash`, MathMutator. Needs: eachNoteOfALinkedTakeIsReadOnItsOwn.
44. Row 33: line 2027, `takeDash`, MathMutator. Needs: eachNoteOfALinkedTakeIsReadOnItsOwn.
45. Row 34: line 2030, `neutralTakeNote`, BooleanFalseReturnValsMutator. Needs: eachNoteOfALinkedTakeIsReadOnItsOwn.
46. Row 36: line 2052, `pickedFrom`, NegateConditionalsMutator. Needs: thePickerReadsADiscoNoteOnASongsAlbumAtAnyLength.
47. Row 37: line 2134, `namesThePickedPart`, NegateConditionalsMutator. Needs: aPickedPartCanBeNamedInAVideosHalfOrASongsAlbum.
48. Row 38: line 2136, `namesThePickedPart`, NegateConditionalsMutator. Needs: aPickedPartCanBeNamedInAVideosHalfOrASongsAlbum.
49. Row 39: line 2136, `namesThePickedPart`, NegateConditionalsMutator. Needs: aPickedPartCanBeNamedInAVideosHalfOrASongsAlbum.
50. Row 40: line 2170, `lengthMs`, ConditionalsBoundaryMutator. Needs: theOfficialSongBeatsAnUploadWhenAppleKnowsALongerEditionOfIt (on PR #1335 base, caught there already).
51. Row 41: line 2171, `lengthMs`, EmptyObjectReturnValsMutator. Needs: aRowWhoseLengthCannotBeReadBeatsOneFarOff.
52. Row 42: line 2246, `namesOf`, ConditionalsBoundaryMutator. Needs: aSongNamedOtherwiseAtHomeIsItUpToTheSameLengthGiveOrTakeEightSeconds.
53. Row 43: line 2423, `linkedAppleEdition`, ConditionalsBoundaryMutator. Needs: anEditionWithoutALengthIsNoSecondTimedEdition.
54. Row 44: line 2548, `samePart`, ConditionalsBoundaryMutator. Needs: aPartWithNoNameIsNoPartToPick.
55. Row 46: line 2591, `sameLatinSpelling`, NegateConditionalsMutator. Needs: aLatinSpellingIsHeldToTheJapaneseReadingOnlyWithAMacron.
56. Row 47: line 2598, `withoutLatinCredit`, ConditionalsBoundaryMutator. Needs: no test: PR #1335 rewrites it away (b09b549, its withoutLatinCredit fix).
57. Row 48: line 2598, `withoutLatinCredit`, EmptyObjectReturnValsMutator. Needs: aLatinSpellingMustMatchAKnownTitle.
58. Row 49: line 2599, `withoutLatinCredit`, EmptyObjectReturnValsMutator. Needs: aLatinSpellingMustMatchAKnownTitle.
59. Row 50: line 2601, `withoutLatinCredit`, EmptyObjectReturnValsMutator. Needs: aLatinSpellingMustMatchAKnownTitle.

## PR #1419 rows, not in the ledger

60. PR #1419 (merged into main, then into this branch) left 2 surviving mutants on its own lines. They are in `verdicts.json` with `"extra": true`, and they are not in the counts above.
61. `LyricsFinder.kt` line 390, `isLostLetter`, ConditionalsBoundaryMutator, index 7: excluded. Equivalent: the boundary adds code 0x7F, DEL, which is no letter, so letter.isLetter() turns it down either way. AppMutationExclusions leaves it out (30d624e4), with tool tests in ChangedLinesFactoryTest and ExcludedLinesTest. PIT part D05 at the head no longer makes it.
62. `LyricsFinder.kt` line 405, `inCaseOf`, ConditionalsBoundaryMutator, index 184: excluded. Equivalent: index 184 is the inlined replaceFirstChar check that the word is not empty, not the written.length > 1 on line 404, which a test already kills. The word is a spelling the word pattern matched, never empty. AppMutationExclusions leaves it out (30d624e4), with tool tests. The new test aOneLetterCapitalThatLostItsAccentedLetterKeepsOnlyItsFirstCapital (cd787517) is a second guard on line 404.

## The review of 107f745a6

63. ExactMatcher.kt:1718 (`equivalentAlbumReleases`): real. A best-of row left alone in its group, beside a live row of its name that eligibility drops, opened with `>= 1`. `ExactMatcherTest.severalAppleRecordingsKeepSameNamedStudioAndLiveRowsAmbiguous` now holds it ambiguous (78e212ab), and the rule keeps only line 1711, with PR #1335's lines 1538 and 1541 (7be9ef58). Line 1711 is equivalent: every row `anotherScriptRows` reads has a length, so a lone row at the primary edition is as live as it, and `appleSongRow` returns a lone row from `chooseNamedRecording` first. No ledger row is on these lines.
64. Readings.kt:1137 (`withGiven`): real. The rule dropped all three subtractions. It now drops indexes 136 and 144 only (29b24eda). Index 143 was always killed, by `ReadingsTest.readingsTheLyricsGiveInBracketsAreTheKanjisAndArentReadAgain`, as the cut goes below 0 and throws. Ledger rows 22 and 23 are indexes 136 and 144 and stay excluded.
65. LyricsScreen.kt:633 and 642: real. `LyricsKeepScreenTest.aSwipeBackToWhereItStartedOrOfJustAQuarterOfTheWidthSkipsNothing` kills both (15737a96), and their rules are gone (0c5bfb13). Ledger rows 41 and 44 are now killed.
66. Milkdrop.kt:277, 281, 310: real for 5 of 6. `MilkdropTest.eachAssetReadForTheVisualsIsClosedOnceRead` reads Android's count of open assets and kills the asset closes on 277, 281 and 310 (0f60e453), and the rule is gone (a453a5c2). Two closes on line 310 had no test: the texture file's close (index 179) and the asset's close when a copy fails (index 224). The first test now also counts the process's open files, and `texturesThatCantBeCopiedOutLeaveNoAssetOpen` puts a file where the textures' folder goes (3f3b1f76). Ledger rows 18, 19, 21, 22 and 23 are now killed. Row 20 (index 194, the texture file's close when a copy fails midway) stays excluded, by a rule for that index alone (8952fb6c): on the JVM no file the app may make fails a write once open, so no test can run it.
67. Rules keyed on lambda numbers and hashes: real. Every rule is now held to its class, method and lines (21bd1962). `ExcludedLinesTest` makes all 96,086 mutants of the app as built and fails when a rule matches one outside its lines, or a line no longer holds its code. On real lines the rules drop the same 543 mutants as before. 128 others, at line 0 or past the end of the file where Kotlin puts inlined code, are no longer dropped. No changed line can name them, so PIT never ran them. The ledger also had 9 rows marked excluded whose mutant the head no longer makes (LyricsScreen rows 98, 104, 105, 106, 113, 115 and 119, PlayerScreen row 8, PracticeList row 5): the old rules matched the ledger's method name alone. They are now rewritten or gone. A row whose line moved more than 10 lines now pairs to the one mutant of its kind in the head's census.
68. The waits on the clock: `MainViewModelTest` now waits until the fake server's calls have ended, the code each answer resumed included (ee2d7c01), and the frame test interrupts the wait instead of timing it (f4567d57). Each still catches its mutant: an uncancelled track lookup, an uncancelled cover lookup, no frame wait.
69. The counts: both were right. 1,607 is the ledger and 1,609 is `verdicts.json`, which also has the 2 PR #1419 rows. This report and `counts.tsv` now give both. After the round before this one the excluded rows were 122 of the ledger and 124 in `verdicts.json`; after this one, 121 and 123.

## The re-check of 8952fb6ca

70. Milkdrop.kt:310, index 194, the texture file's close on a copy cut short: real. The reason the rule gave was wrong: an asset that throws during the copy cuts it short with the file open. `milkdropTextures` now takes how it opens each asset and each copy (b6c917cc), and `MilkdropTest.aTextureCopyCutShortLeavesNoFileOpen` breaks an asset after its first bytes and sees the file and the asset closed. The rule is gone (c0ead0fc), and ledger row 20 is killed. An earlier version of this report called it row 21; row 21 is index 209.
71. A place checked only its first and last lines: real. The change the review gave (a condition added inside `ControlFor`, a line taken out so line 132 is still `}`) passed every check at c0ead0fc. Now each place holds the hash of every line of its text, and `excluded-mutants.tsv` lists each of the 543 mutants each place leaves out (9c711d88). The same change now fails both checks. A failure names what the place's line holds now, where its first line went, and the lines and hash to set (c024416e).
72. The census could read stale classes: real. Built from the attacked code and checked against the real sources, it passed at c0ead0fc. Now Gradle's `appClassesSources` notes the hash of the sources the classes were built from, and the census fails when the checkout's sources differ (55766f1b). The census covers the classes the Kotlin compiler writes for the debug build, with PIT's default mutators, which the app's PIT runs too. The app has no Java sources.
73. The open file count in `MilkdropTest`: real, and worse than said. Run with the whole class, the test passed with the copy's close removed, as the garbage collector closed the leaked files first. The test now deletes the textures folder first and counts each copy's close through the new seam (b6c917cc). It fails with either close removed, every run.
74. The frame wait: the flake is not real here, as Robolectric's clock moves only when a test moves it, so the wait is always known. The loose `assertThrows` is real. The test now sets Android's clock 1 ms short of a frame's time, sees the wait come from the renderer's own `Thread.sleep` in `frame`, then at the frame's time sees no wait (cdd3b1e4). It kills `wait >= 0`, which the old test let live.
75. The held lookups: real. Each handler now says when the lookup is inside it, holds it with no time limit, and the test waits for the jobs that call started to end, not for the dispatchers to go idle (970da7b7). Each still fails with its `cancel()` removed, and passed 3 runs in a row.

## How it was measured

76. PIT 1.30.2 ran on the ledger lines, mapped to the head, in parts under 1 hour, one Gradle build at a time. Each part names the test classes that reach its lines.
77. Parts whose files changed in the merge of 56d3a918 (LyricsFinder, MainViewModel, SungReadings) ran again at the merged head. The other parts ran at earlier heads of this branch, where those files are the same.
78. After the merge of f2e7ff26, the 495 MainViewModel rows below line 2323, which that merge moved, ran again at the merged head (parts RA07 to RA11, each with its part's test classes), and their earlier results were set aside. Part D08 ran again for `Milkdrop.kt`.
79. A row pairs to the mutant at the head with the same class, method, mutator and description, nearest in bytecode index and line. MainViewModel rows 85 to 87 are pinned by hand: `followPlayer` went from a Pair to a Triple, which moved its indexes by 5.
80. PR #1419 made 82 mutants on the lines it changed in `LyricsFinder.kt`. At the merged head (part D04), 80 are killed and 2 survived. Those 2 are now excluded, as the section above says, and part D05 at the head kills the other 7 mutants on their lines. They pair to no ledger row.
81. The tests use made-up words only. This report quotes no song.
