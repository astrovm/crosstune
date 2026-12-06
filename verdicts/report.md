# Ledger verdicts for PR #1315

Each row of `ledger/NAME.tsv` on this branch has one verdict, measured at `107f745a` of `t3/fix-missed-mutants` (origin/main 56d3a918 merged in).

1. The verdicts:
   a. Caught: a test at the ledger commit 2f5b9ae6c catches the mutant at the head, or PIT stops it with a timeout or a memory error.
   b. Killed: a test this PR added or changed catches it.
   c. Rewritten: the method is still there, but the mutant is not.
   d. Excluded: `AppMutationExclusions` leaves it out, with a one-line reason and a test in `tools/pitest-changed-lines`.
   e. Gone: the method is not there any more.
   f. No verdict: the mutant survives at the head.
2. CI at the head: `./gradlew :app:ci :pitest-changed-lines:test` passed (BUILD SUCCESSFUL in 12m 49s).
3. Row numbers below are line numbers in the `.tsv` file, counted from 1.
4. `verdicts.json` has each row with its paired mutant: the PIT part, the line at the head, the status and the killing test. For Readings rows 29, 30, 58 and 59 it is the mutant part D01 saw survive, which the exclusions now leave out.

## The PR branch

- Merges of origin/main, with no rebase and no force push:
  - 427b3c27 merged origin/main at d5a980a1 (with PR #1322, which moved the ChatGPT help and the offline keeping out of `MainViewModel`). The `LyricsFinder.kt` conflict kept both sides.
  - 877f153e pulled the owner commit 5f98b294 (`readings-golden.tsv`).
  - 2b303c38 merged origin/main at 56d3a918 (PR #1403, #1416, #1397, #1419). In the `LyricsFinder.kt` conflict, main drops NetEase words under every version (`discardNetEase`), and this branch reads `picked.own`. Both are kept.
- After the merges, `git diff --name-only origin/main HEAD` and `git diff --name-only origin/main...HEAD` list the same files: only this PR's own.
- Commits on top since the first merge:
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

## Counts per verdict

5. Caught: 372.
6. Killed: 351.
7. Rewritten: 527.
8. Excluded: 139.
9. Gone: 180.
10. No verdict: 38.
11. Total: 1607.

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
| LyricsScreen | 177 | 13 | 20 | 91 | 41 | 12 | 0 |
| MainViewModel | 281 | 18 | 53 | 165 | 4 | 41 | 0 |
| MetadataParsers | 17 | 4 | 4 | 5 | 3 | 1 | 0 |
| Milkdrop | 73 | 13 | 33 | 7 | 13 | 7 | 0 |
| Playback | 65 | 49 | 3 | 11 | 0 | 2 | 0 |
| PlayerScreen | 9 | 3 | 5 | 0 | 1 | 0 | 0 |
| Practice | 54 | 32 | 9 | 5 | 0 | 8 | 0 |
| PracticeList | 23 | 5 | 8 | 8 | 2 | 0 | 0 |
| PracticeScreen | 73 | 21 | 28 | 14 | 5 | 5 | 0 |
| Readings | 59 | 19 | 19 | 0 | 21 | 0 | 0 |
| ServiceApis | 11 | 4 | 7 | 0 | 0 | 0 | 0 |
| SettingsScreen | 175 | 2 | 13 | 105 | 3 | 52 | 0 |
| ShazamSignature | 2 | 0 | 0 | 0 | 2 | 0 | 0 |
| SongNames | 9 | 4 | 4 | 1 | 0 | 0 | 0 |
| SungReadings | 9 | 1 | 4 | 2 | 0 | 2 | 0 |
| SungTiming | 15 | 6 | 0 | 4 | 5 | 0 | 0 |
| SungWords | 25 | 4 | 17 | 3 | 1 | 0 | 0 |
| **Total** | **1607** | **372** | **351** | **527** | **139** | **180** | **38** |

## The 8 Readings.kt rows of the last round

12. Row 12: line 989, `spelled`, NegateConditionalsMutator, index 195. Killed by ReadingsEdgesTest.aWordUniDicSaysWithじKeepsTheぢItIsListedWith. Found by running the 1,889 UniDic entries said with じ where the lemma has ぢ or another letter, in 6 line contexts (9,120 lines): 1,355 read otherwise with this mutant.
13. Row 13: line 989, `spelled`, NegateConditionalsMutator, index 198. Killed by the same test. The same 9,120 lines: 4,329 read otherwise with this mutant.
14. Row 27: line 1230, `getUnreadKatakana`, ConditionalsBoundaryMutator, index 37. Killed by ReadingsEdgesTest.kanaTheDictionaryCantReadInEitherFormStayAsWritten (光ァヽタ). Found in 346,500 generated lines of a kanji and katakana runs with ァ next to an unread piece: 4,368 read otherwise, each with ヽ or ヾ.
15. Row 28: line 1230, `getUnreadKatakana`, ConditionalsBoundaryMutator, index 40. Killed by the same test (夜ニ・ー). Found in 65,000 generated lines with ・ next to an unread piece: 5,600 read otherwise.
16. Row 29: line 1871, `classical`, ConditionalsBoundaryMutator, index 268. Excluded. `over` is the kana over the kanji. It is only れ when a kanji is read as れ alone, and no IPADIC entry (392,126), no UniDic entry (756,463) and no line of the app's reading lists reads a kanji so. Given readings are read after this step.
17. Row 30: line 1989, `stemOfVerb`, ConditionalsBoundaryMutator, index 12. Excluded. No adjective piece is one letter: no IPADIC or UniDic adjective has a one-letter form, and the adjective pieces the app makes end in い or え after a stem, or are だりい.
18. Row 58: line 899, `modernPiece`, ConditionalsBoundaryMutator, index 558. Excluded. Each token starts and ends at `origins` of a letter, which is where a letter or a pair of the old spelling starts, or at the end. A pair's change is its second letter, so it is never there. A changed ひ, ふ or へ makes one letter, so it is at a token edge only if a token starts on it, and line 891 returns null first. Measured too: 709,731 generated old-kana lines, 0 read otherwise, and an instrumented copy saw the edge 0 times in 384,294 checks.
19. Row 59: line 899, `modernPiece`, ConditionalsBoundaryMutator, index 551. Excluded, for the same reason as row 58, at the token's other edge.

## Rows with no verdict

### ExactMatcher.kt

20. These survive at this head. Their tests are on PR #1335 (`mutants/matcher`), which is not merged. A merge with it conflicts in `ExactMatcher.kt` and `LyricsFinder.kt`.
21. Row 1: line 227, `matchForQueue`, NegateConditionalsMutator. Needs: ExactMatcherTest.aQueuedYouTubeVideoKeepsItselfAndTheQueueIsSaved.
22. Row 2: line 227, `matchForQueue`, NegateConditionalsMutator. Needs: ExactMatcherTest.aQueuedYouTubeVideoKeepsItselfAndTheQueueIsSaved.
23. Row 3: line 227, `matchForQueue`, NullReturnValsMutator. Needs: ExactMatcherTest.aQueuedYouTubeVideoKeepsItselfAndTheQueueIsSaved.
24. Row 5: line 468, `youtubeQueue`, VoidMethodCallMutator. Needs: ExactMatcherTest.aQueuedYouTubeVideoKeepsItselfAndTheQueueIsSaved.
25. Row 7: line 1024, `isOnArtistsOwnPage`, ConditionalsBoundaryMutator. Needs: bandcampPageNamesMustBeTheWholeArtistName.
26. Row 8: line 1040, `findOnYouTubeMusic`, NullReturnValsMutator. Needs: youTubeOnlyOpensSongsFromTheSameSearch (as PR #1335 changes it).
27. Row 12: line 1825, `namedLinkedEdition`, ConditionalsBoundaryMutator. Needs: aPlainTitlesStudioRowStaysTheSongUpToEightSecondsOffTheLink.
28. Row 14: line 1892, `partWithLabel`, NegateConditionalsMutator. Needs: aPartsNumberCanEndInAnyDigit.
29. Row 18: line 1904, `romanPart`, NegateConditionalsMutator. Needs: everyRomanNumeralNamesItsPart.
30. Row 19: line 1905, `romanPart`, NegateConditionalsMutator. Needs: everyRomanNumeralNamesItsPart.
31. Row 20: line 1913, `liveAtEnd`, NegateConditionalsMutator. Needs: liveVerOrVersionAtTheEndSaysLive.
32. Row 21: line 1913, `liveAtEnd`, NegateConditionalsMutator. Needs: liveVerOrVersionAtTheEndSaysLive.
33. Row 23: line 1977, `plainLinkedTitle`, BooleanTrueReturnValsMutator. Needs: theLinksLengthPicksNoLiveTakeOfANamedPart.
34. Row 24: line 1997, `takeSaysLive`, BooleanFalseReturnValsMutator. Needs: anotherRowOfTheSongsNameOpensAtTheLinksLengthOnlyWhenItsNotesCanBeRead.
35. Row 25: line 1997, `takeSaysLive`, BooleanTrueReturnValsMutator. Needs: eachNoteOfALinkedTakeIsReadOnItsOwn.
36. Row 26: line 2006, `takeSaysLive`, BooleanFalseReturnValsMutator. Needs: anotherRowOfTheSongsNameOpensAtTheLinksLengthOnlyWhenItsNotesCanBeRead.
37. Row 27: line 2006, `takeSaysLive`, BooleanTrueReturnValsMutator. Needs: eachNoteOfALinkedTakeIsReadOnItsOwn.
38. Row 28: line 2011, `takeSaysLive`, MathMutator. Needs: no test: PR #1335 rewrites it away (6632b8b reads a bracket note without a bound that can fail).
39. Row 29: line 2021, `takeNoteEnd`, MathMutator. Needs: eachNoteOfALinkedTakeIsReadOnItsOwn.
40. Row 30: line 2021, `takeNoteEnd`, ConditionalsBoundaryMutator. Needs: aPlainTitlesStudioRowStaysTheSongUpToEightSecondsOffTheLink.
41. Row 31: line 2022, `takeNoteEnd`, EmptyObjectReturnValsMutator. Needs: eachNoteOfALinkedTakeIsReadOnItsOwn.
42. Row 32: line 2027, `takeDash`, MathMutator. Needs: eachNoteOfALinkedTakeIsReadOnItsOwn.
43. Row 33: line 2027, `takeDash`, MathMutator. Needs: eachNoteOfALinkedTakeIsReadOnItsOwn.
44. Row 34: line 2030, `neutralTakeNote`, BooleanFalseReturnValsMutator. Needs: eachNoteOfALinkedTakeIsReadOnItsOwn.
45. Row 36: line 2052, `pickedFrom`, NegateConditionalsMutator. Needs: thePickerReadsADiscoNoteOnASongsAlbumAtAnyLength.
46. Row 37: line 2134, `namesThePickedPart`, NegateConditionalsMutator. Needs: aPickedPartCanBeNamedInAVideosHalfOrASongsAlbum.
47. Row 38: line 2136, `namesThePickedPart`, NegateConditionalsMutator. Needs: aPickedPartCanBeNamedInAVideosHalfOrASongsAlbum.
48. Row 39: line 2136, `namesThePickedPart`, NegateConditionalsMutator. Needs: aPickedPartCanBeNamedInAVideosHalfOrASongsAlbum.
49. Row 40: line 2170, `lengthMs`, ConditionalsBoundaryMutator. Needs: theOfficialSongBeatsAnUploadWhenAppleKnowsALongerEditionOfIt (on PR #1335 base, caught there already).
50. Row 41: line 2171, `lengthMs`, EmptyObjectReturnValsMutator. Needs: aRowWhoseLengthCannotBeReadBeatsOneFarOff.
51. Row 42: line 2246, `namesOf`, ConditionalsBoundaryMutator. Needs: aSongNamedOtherwiseAtHomeIsItUpToTheSameLengthGiveOrTakeEightSeconds.
52. Row 43: line 2423, `linkedAppleEdition`, ConditionalsBoundaryMutator. Needs: anEditionWithoutALengthIsNoSecondTimedEdition.
53. Row 44: line 2548, `samePart`, ConditionalsBoundaryMutator. Needs: aPartWithNoNameIsNoPartToPick.
54. Row 46: line 2591, `sameLatinSpelling`, NegateConditionalsMutator. Needs: aLatinSpellingIsHeldToTheJapaneseReadingOnlyWithAMacron.
55. Row 47: line 2598, `withoutLatinCredit`, ConditionalsBoundaryMutator. Needs: no test: PR #1335 rewrites it away (b09b549, its withoutLatinCredit fix).
56. Row 48: line 2598, `withoutLatinCredit`, EmptyObjectReturnValsMutator. Needs: aLatinSpellingMustMatchAKnownTitle.
57. Row 49: line 2599, `withoutLatinCredit`, EmptyObjectReturnValsMutator. Needs: aLatinSpellingMustMatchAKnownTitle.
58. Row 50: line 2601, `withoutLatinCredit`, EmptyObjectReturnValsMutator. Needs: aLatinSpellingMustMatchAKnownTitle.

## PR #1419 rows, not in the ledger

59. PR #1419 (merged into main, then into this branch) left 2 surviving mutants on its own lines. They are in `verdicts.json` with `"extra": true`, and they are not in the counts above.
60. `LyricsFinder.kt` line 390, `isLostLetter`, ConditionalsBoundaryMutator, index 7: excluded. Equivalent: the boundary adds code 0x7F, DEL, which is no letter, so letter.isLetter() turns it down either way. AppMutationExclusions leaves it out (30d624e4), with tool tests in ChangedLinesFactoryTest and ExcludedLinesTest. PIT part D05 at the head no longer makes it.
61. `LyricsFinder.kt` line 405, `inCaseOf`, ConditionalsBoundaryMutator, index 184: excluded. Equivalent: index 184 is the inlined replaceFirstChar check that the word is not empty, not the written.length > 1 on line 404, which a test already kills. The word is a spelling the word pattern matched, never empty. AppMutationExclusions leaves it out (30d624e4), with tool tests. The new test aOneLetterCapitalThatLostItsAccentedLetterKeepsOnlyItsFirstCapital (cd787517) is a second guard on line 404.

## How it was measured

62. PIT 1.30.2 ran on the ledger lines, mapped to the head, in parts under 1 hour, one Gradle build at a time. Each part names the test classes that reach its lines.
63. Parts whose files changed in the merge (LyricsFinder, MainViewModel, SungReadings) ran again at the merged head. The other parts ran at earlier heads of this branch, where those files are the same.
64. A row pairs to the mutant at the head with the same class, method, mutator and description, nearest in bytecode index and line. MainViewModel rows 85 to 87 are pinned by hand: `followPlayer` went from a Pair to a Triple, which moved its indexes by 5.
65. PR #1419 made 82 mutants on the lines it changed in `LyricsFinder.kt`. At the merged head (part D04), 80 are killed and 2 survived. Those 2 are now excluded, as the section above says, and part D05 at the head kills the other 7 mutants on their lines. They pair to no ledger row.
66. The tests use made-up words only. This report quotes no song.
