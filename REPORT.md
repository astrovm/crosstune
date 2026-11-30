# Missed mutants, group `logic` (part of PR #1315)

Branch `mutants/logic`, head `47ecbd1`, made from `origin/t3/fix-missed-mutants` at 2f5b9ae. Merge aae5e64 then took in `origin/t3/fix-missed-mutants` at 6a21166, with `ComposeIdleLimit` (commit 176aeaf). The merge had no conflicts and changed none of my 11 source files. All final runs below are at the merged head. Setup and sandbox notes are in `SETUP.md` next to this file.

## Summary

1. Every ledger mutant of 10 of the 11 files is killed, excluded with a reason, or gone because its code is gone or was rewritten. No ledger mutant of the 11 files survives or has no coverage in the final runs.
2. Six ledger rows of `Chords.kt` are not caught: PIT still reports 4 TIMED_OUT and 2 MEMORY_ERROR. Each is a mutant of a scanner's loop step, so the mutated production loop never moves forward, or fills the heap. A test wait cannot end such a loop. The Chords section names the test that each one hangs in, with a thread dump.
3. Practice's TIMED_OUT rows are caught now (commit 47ecbd1). `ComposeIdleLimit` from the merge did not change them, because they waited in `PracticeCardsTest`'s own 60 s waits. In a mutation run those waits now last 15 s. The final Practice run has 0 TIMED_OUT in the whole file.
4. Two real bugs are fixed, each with a test:
   1. TIDAL paging (`ServiceApis.kt`, commit 19c915c). A song with no name on a full page made the next page start one song early. So a song came twice. A full page of songs with no name asked for the same page forever. Now pages start at fixed offsets, five pages at most.
   2. ChordWiki singer (`Chords.kt`, commit 6db36e4). A subtitle like `歌：` with only a control letter before its credit named the singer `歌：`. Now it names nobody, so a later subtitle still can.
5. One stray commit is fixed: commit cf4b351 took in two sound files that a PIT mutant of `SingingListener.keepTo` wrote into `app/`. Commit db391f2 removes them. The cause was `git add -A app`. Later commits add files by name.
6. Files outside my 11 source files and their own tests that I changed:
   1. `tools/pitest-changed-lines/.../AppMutationExclusions.java`: new cases for my files only, added before `default`, in commit order. No case was reordered.
   2. `tools/pitest-changed-lines/.../ChangedLinesFactoryTest.java`: plugin tests for each new exclusion. Each one checks the excluded mutant, and at least one other mutant of the same method or line that stays.
   3. `app/src/test/.../FakeMicrophone.kt` (a shared fake): asked for no sound, it now gives none at once, as the phone's `AudioRecord` does, rather than wait for more. Before, a mutant that read once more after a full buffer hung every test until PIT's timeout. Its other users (SongListenerTest, ListeningTest, UntimedSingingTest) pass.
   4. `app/src/test/.../FixCenterTest.kt`: the step bar of `Choices.kt` shows only in the setup screen, so its test is there.
   5. `app/src/test/.../JTotalWidthsTest.kt`: a J-Total tie case for `Chords.kt`.
7. The final runs cover all lines of each file, not only the ledger lines. So they also find mutants outside the ledger that survive, have no coverage, or time out. Each file's "Not done" section lists them, for the parent to file. I did not work on them: they are outside the brief's scope, and PIT ran with a narrowed test list, so some may be covered by other test classes.
8. No threshold, gate or detekt baseline changed. No test bound was widened: Practice's waits are shorter in a mutation run, and the same as before elsewhere. No `!!`, `@Suppress` or `@Config(instrumentedPackages=...)` was added. No feature was removed.

## How to read the tables

1. Each table has one row per ledger row of the file.
2. **Before** is the baseline PIT run on the ledger lines, at 2f5b9ae, before my changes. **After** is the final PIT run on all lines of the file, at the head.
3. A status is given with the line PIT reports. A line can differ from the ledger line by a few lines after an edit.
4. **not generated** after: the mutant no longer exists. The text under the table says why: an exclusion, a rewrite, or code that is gone.
5. **Killed by** names the test that PIT reports as the killer. PIT stops at the first failing test, so other tests can also kill it.
6. A row KILLED before was already caught at 2f5b9ae, by tests added after the ledger was made. The PIT evidence is the baseline run.

## Practice.kt (54 rows)

Baseline run `pr1`: KILLED 65, SURVIVED 3, TIMED_OUT 36. Final run `fpr`: KILLED 449, SURVIVED 19, NO_COVERAGE 12 (2808 s).

| # | Line | Class.method | Mutant | Before | After | Killed by (after) |
|---|---|---|---|---|---|---|
| 1 | - | `Reached.getAt` | replaced Long return value with 0L | not generated | not generated |  |
| 2 | 631 | `PracticeCards$inApp$3.invokeSuspend$lambda$0` | replaced return value with null | KILLED @631 | KILLED @631 | returningToAnAppWaitsForSeekingAndStopsFollowingWhenTheWaitEnds |
| 3 | 632 | `PracticeCards$inApp$3.invokeSuspend` | negated conditional | KILLED @632 | KILLED @632 | anAppThatPlaysAndWontMoveAndIsNotKnownIsNotRemembered, returningToAnAppWaitsForSeekingAndStopsFollowingWhenTheWaitEnds |
| 4 | 632 | `PracticeCards$inApp$3.invokeSuspend$lambda$1` | replaced return value with null | TIMED_OUT @632 | KILLED @632 | clockEvidenceSaysWhenThePendingSeekIsCancelled |
| 5 | 635 | `PracticeCards$inApp$3.invokeSuspend` | removed call to kotlinx/coroutines/Job::cancel$default | KILLED @635 | KILLED @635 | returningToAnAppWaitsForSeekingAndStopsFollowingWhenTheWaitEnds |
| 6 | 662 | `PracticeCards$waitUntilItMoves$2.invokeSuspend` | negated conditional | not generated | not generated |  |
| 7 | 683 | `PracticeCards.setSound` | negated conditional | TIMED_OUT @683 | KILLED @683 | withoutSeeingWhatPlaysNoAppIsFollowedAndACardWithNoVideoIsSilent |
| 8 | 683 | `PracticeCards.setSound` | negated conditional | TIMED_OUT @683 | KILLED @683 | withoutSeeingWhatPlaysNoAppIsFollowedAndACardWithNoVideoIsSilent |
| 9 | 683 | `PracticeCards.setSound` | negated conditional | TIMED_OUT @683 | KILLED @683 | withoutSeeingWhatPlaysNoAppIsFollowedAndACardWithNoVideoIsSilent |
| 10 | 683 | `PracticeCards.setSound` | negated conditional | TIMED_OUT @683 | KILLED @683 | withoutSeeingWhatPlaysNoAppIsFollowedAndACardWithNoVideoIsSilent |
| 11 | 683 | `PracticeCards.setSound` | negated conditional | TIMED_OUT @683 | KILLED @683 | withoutSeeingWhatPlaysNoAppIsFollowedAndACardWithNoVideoIsSilent |
| 12 | 684 | `PracticeCards.setSound` | removed call to com/astrovm/crosstune/PracticeCards::setUiState | TIMED_OUT @684 | KILLED @684 | withoutSeeingWhatPlaysNoAppIsFollowedAndACardWithNoVideoIsSilent |
| 13 | 693 | `PracticeCards.replay` | negated conditional | TIMED_OUT @693 | KILLED @693 | nativeSoundBackgroundCancelsAHeldLookupAndReplayStillWorks |
| 14 | 693 | `PracticeCards.replay` | negated conditional | TIMED_OUT @693 | KILLED @693 | nativeSoundBackgroundCancelsAHeldLookupAndReplayStillWorks |
| 15 | 693 | `PracticeCards.replay` | negated conditional | TIMED_OUT @693 | KILLED @693 | nativeSoundBackgroundCancelsAHeldLookupAndReplayStillWorks |
| 16 | 693 | `PracticeCards.replay` | negated conditional | TIMED_OUT @693 | KILLED @693 | nativeSoundBackgroundCancelsAHeldLookupAndReplayStillWorks |
| 17 | 723 | `PracticeCards.readAs` | negated conditional | KILLED @723, TIMED_OUT @723 | KILLED @723 | aReadingPutRightIsKeptAndOneThatChangesNothingIsNot, asksThatHaveNothingToActOnDoNothing |
| 18 | 727 | `PracticeCards$readAs$1.invokeSuspend$lambda$0$0` | negated conditional | not generated | not generated |  |
| 19 | 727 | `PracticeCards$readAs$1.invokeSuspend$lambda$0$0` | negated conditional | not generated | not generated |  |
| 20 | 728 | `PracticeCards$readAs$1.invokeSuspend$lambda$0$0` | negated conditional | not generated | not generated |  |
| 21 | 728 | `PracticeCards$readAs$1.invokeSuspend$lambda$0$0` | negated conditional | not generated | not generated |  |
| 22 | 728 | `PracticeCards$readAs$1.invokeSuspend$lambda$0$0` | replaced return value with Collections.emptyList | not generated | not generated |  |
| 23 | 734 | `PracticeCards$readAs$1.invokeSuspend` | removed call to com/astrovm/crosstune/PracticeCards::access$setUiState | TIMED_OUT @734 | KILLED @734 | aReadingPutRightIsKeptAndOneThatChangesNothingIsNot |
| 24 | 736 | `PracticeCards$readAs$1.invokeSuspend` | negated conditional | TIMED_OUT @736 | KILLED @736 | aReadingPutRightIsKeptAndOneThatChangesNothingIsNot |
| 25 | 736 | `PracticeCards$readAs$1.invokeSuspend` | negated conditional | TIMED_OUT @736 | KILLED @736 | aReadingPutRightIsKeptAndOneThatChangesNothingIsNot |
| 26 | 647,663 | `PracticeCards$waitUntilItMoves$2.invokeSuspend` | negated conditional | not generated | not generated |  |
| 27 | 662,663 | `PracticeCards.openUntilItCanMove` | negated conditional | KILLED @662, KILLED @663 | KILLED @662, KILLED @663 | backToBeforeInYouTubeMusicThatWontStartFromBehindOpensItOnTheSongsLinkOnlyOnceCrosstuneCanComeBack, backToBeforeWithNoAppNamedAsksAndOpensNoAppForIt, returningToAnAppWaitsForSeekingAndStopsFollowingWhenTheWaitEnds |
| 28 | 662,664 | `PracticeCards.waitUntilItMoves` | negated conditional | not generated | not generated |  |
| 29 | 662,664 | `PracticeCards.waitUntilItMoves` | negated conditional | not generated | not generated |  |
| 30 | 674,676 | `PracticeCards.asked` | negated conditional | KILLED @676 | KILLED @676 | backToBeforeInAnAppThatWontStartFromBehindKeepsItPausedAndOpensNothing |
| 31 | 674,676 | `PracticeCards.asked` | negated conditional | KILLED @676 | KILLED @676 | backToBeforeInAnAppThatWontStartFromBehindKeepsItPausedAndOpensNothing |
| 32 | 758,759 | `PracticeCards.stop` | removed call to kotlinx/coroutines/Job::cancel$default | not generated | not generated |  |
| 33 | 646,657,658,659,660 | `PracticeCards.ownLinkOf` | negated conditional | not generated | not generated |  |
| 34 | 646,657,658,659,660 | `PracticeCards.ownLinkOf` | negated conditional | not generated | not generated |  |
| 35 | 646,657,658,659,660 | `PracticeCards.ownLinkOf` | negated conditional | not generated | not generated |  |
| 36 | 646,657,658,659,660 | `PracticeCards.ownLinkOf` | negated conditional | not generated | not generated |  |
| 37 | 656,657,658,659,660 | `PracticeCards.openUntilItCanMove$lambda$1` | negated conditional | not generated | not generated |  |
| 38 | 656,657,658,659,660 | `PracticeCards.openUntilItCanMove` | negated conditional | KILLED @657, KILLED @658, KILLED @659, TIMED_OUT @659 | KILLED @657, KILLED @658, KILLED @659 | backToBeforeInSpotifyOpensItOnItsOwnLinkOnlyOnceCrosstuneCanComeBack, returningToAnAppWaitsForSeekingAndStopsFollowingWhenTheWaitEnds |
| 39 | 656,657,658,659,660 | `PracticeCards.openUntilItCanMove` | negated conditional | KILLED @657, KILLED @658, KILLED @659, TIMED_OUT @659 | KILLED @657, KILLED @658, KILLED @659 | backToBeforeInSpotifyOpensItOnItsOwnLinkOnlyOnceCrosstuneCanComeBack, returningToAnAppWaitsForSeekingAndStopsFollowingWhenTheWaitEnds |
| 40 | 656,657,658,659,660 | `PracticeCards.openUntilItCanMove` | negated conditional | KILLED @657, KILLED @658, KILLED @659, TIMED_OUT @659 | KILLED @657, KILLED @658, KILLED @659 | backToBeforeInSpotifyOpensItOnItsOwnLinkOnlyOnceCrosstuneCanComeBack, returningToAnAppWaitsForSeekingAndStopsFollowingWhenTheWaitEnds |
| 41 | 656,657,658,659,660 | `PracticeCards.openUntilItCanMove` | negated conditional | KILLED @657, KILLED @658, KILLED @659, TIMED_OUT @659 | KILLED @657, KILLED @658, KILLED @659 | backToBeforeInSpotifyOpensItOnItsOwnLinkOnlyOnceCrosstuneCanComeBack, returningToAnAppWaitsForSeekingAndStopsFollowingWhenTheWaitEnds |
| 42 | 656,657,658,659,660 | `PracticeCards.openUntilItCanMove` | removed call to com/astrovm/crosstune/PracticeCards::hush | not generated | not generated |  |
| 43 | 694,695,696,697,698 | `PracticeCards.replay` | negated conditional | TIMED_OUT @694, TIMED_OUT @696, TIMED_OUT @697 | KILLED @694, KILLED @696, KILLED @697 | nativeSoundBackgroundCancelsAHeldLookupAndReplayStillWorks, nativeSoundPendingReplayCannotStartAfterBackgrounding |
| 44 | 694,695,696,697,698 | `PracticeCards.replay` | negated conditional | TIMED_OUT @694, TIMED_OUT @696, TIMED_OUT @697 | KILLED @694, KILLED @696, KILLED @697 | nativeSoundBackgroundCancelsAHeldLookupAndReplayStillWorks, nativeSoundPendingReplayCannotStartAfterBackgrounding |
| 45 | 694,695,696,697,698 | `PracticeCards.replay` | removed call to com/astrovm/crosstune/PracticeCards::sound$default | not generated | not generated |  |
| 46 | 708,709,710,711,712 | `PracticeCards.turn` | negated conditional | KILLED @708, KILLED @711, TIMED_OUT @709, TIMED_OUT @712 | KILLED @708, KILLED @709, KILLED @711, KILLED @712 | asksThatHaveNothingToActOnDoNothing, nativeSoundTurningToASilentBackStopsActiveSoundButReplayIsExplicit, withNoPlaybackAtAllACardStillPlaysInThePlayer |
| 47 | 708,709,710,711,712 | `PracticeCards.turn` | negated conditional | KILLED @708, KILLED @711, TIMED_OUT @709, TIMED_OUT @712 | KILLED @708, KILLED @709, KILLED @711, KILLED @712 | asksThatHaveNothingToActOnDoNothing, nativeSoundTurningToASilentBackStopsActiveSoundButReplayIsExplicit, withNoPlaybackAtAllACardStillPlaysInThePlayer |
| 48 | 708,709,710,711,712 | `PracticeCards.turn` | negated conditional | KILLED @708, KILLED @711, TIMED_OUT @709, TIMED_OUT @712 | KILLED @708, KILLED @709, KILLED @711, KILLED @712 | asksThatHaveNothingToActOnDoNothing, nativeSoundTurningToASilentBackStopsActiveSoundButReplayIsExplicit, withNoPlaybackAtAllACardStillPlaysInThePlayer |
| 49 | 708,709,710,711,712 | `PracticeCards.turn` | removed call to com/astrovm/crosstune/PracticeCards::replay | TIMED_OUT @712 | KILLED @712 | withNoPlaybackAtAllACardStillPlaysInThePlayer |
| 50 | 648,649,650,651,652,653,654 | `PracticeCards.openUntilItCanMove` | negated conditional | KILLED @649 | KILLED @649 | backToBeforeInYouTubeMusicThatWontStartFromBehindOpensItOnTheSongsLinkOnlyOnceCrosstuneCanComeBack |
| 51 | 648,649,650,651,652,653,654 | `PracticeCards.openUntilItCanMove` | removed call to com/astrovm/crosstune/PracticeCards::leaveOut | not generated | not generated |  |
| 52 | 648,649,650,651,652,653,654 | `PracticeCards.openUntilItCanMove` | replaced return value with null | not generated | not generated |  |
| 53 | 784,785,786,787,788,789,790 | `PracticeCards$backToBefore$1$1.invokeSuspend` | removed call to com/astrovm/crosstune/PlaybackSource::playPause$default | not generated | not generated |  |
| 54 | 784,785,786,787,788,789,790 | `PracticeCards$backToBefore$1$1.invokeSuspend` | removed call to com/astrovm/crosstune/PlaybackSource::seekTo$default | not generated | not generated |  |


1. Rows not generated at baseline: the ledger names `Reached.getAt`, `PracticeCards.ownLinkOf` and `PracticeCards.waitUntilItMoves`, and lambdas and calls that are gone with them. These methods are not in `Practice.kt` at 2f5b9ae (`git grep` finds no `ownLinkOf`, `waitUntilItMoves` or `class Reached`). The code is gone, so there is nothing to catch.
2. Killed by tests (commit 26169df):
   1. `clockEvidenceKeepsRestartsSeparateAndCorrelatesEachAttemptsVerdicts` now also checks the `native_result` reason, `line_attempt`. This kills the negated return of `inApp` at line 635. That value feeds only that reason.
   2. `backToBeforeInYouTubeMusicThatWontStartFromBehindOpensItOnTheSongsLinkOnlyOnceCrosstuneCanComeBack` now checks that YouTube Music is not paused again after it is opened. This kills the removed `letGo(app)` at line 652. Without it, the keep-paused job paused the app every 50 ms after it opened.
3. Bounded waits (commit 47ecbd1): the TIMED_OUT rows at lines 628 to 736 now fail their tests in a mutation run and show KILLED. The section "How Practice's TIMED_OUT rows were bounded" gives the cause and the measurements.
4. Rewrite: `backToBefore` no longer calls `letGo(before.app)` in its job. `stop()` runs just before it and calls `letGo(null)`, which lets every app go. Only the sound job starts a keep-paused job, and `stop()` cancels it. So the second call never found a kept pause, and its removal mutant survived. The test of that edge case, `anAppKeptPausedIsLetPlayWhatPlayedBeforePractice`, passes unchanged.
5. Exclusions: none.

### Not done

1. `PracticeKt.missedAgain`, line 48: SURVIVED 1
2. `SongLine.getIndex`, line 72: NO_COVERAGE 1
3. `SongLine.getText`, line 73: NO_COVERAGE 1
4. `SongLine.getFiller`, line 77: NO_COVERAGE 2
5. `PracticeCards.stopAudio`, line 185: SURVIVED 1
6. `PracticeCards.wantsSound`, line 229: NO_COVERAGE 1
7. `PracticeCards$inOpenApp$there$1.invokeSuspend$lambda$0`, lines 246 to 247: NO_COVERAGE 1, SURVIVED 1
8. `PracticeCards$inOpenApp$there$1$2.invokeSuspend`, lines 251 to 253: NO_COVERAGE 1, SURVIVED 1
9. `PracticeCards.inOpenApp`, line 257: SURVIVED 1
10. `PracticeCards.matchingTargets`, lines 267 to 274: SURVIVED 3
11. `PracticeCards$matchingTargets$2.invokeSuspend`, line 268: SURVIVED 1
12. `PracticeCards.fits`, line 310: SURVIVED 1
13. `PracticeCards.leftOut`, line 327: SURVIVED 1
14. `PracticeCards.playLine`, line 343: SURVIVED 1
15. `PracticeCards$reach$2$result$1.invokeSuspend`, line 431: SURVIVED 1
16. `PracticeCards.keepStopped`, line 496: SURVIVED 1
17. `PracticeCards.signed`, line 525: SURVIVED 2
18. `PracticeCards.inYouTube`, line 578: SURVIVED 1
19. `PracticeCards.grade`, lines 746 to 752: NO_COVERAGE 5, SURVIVED 2

These are outside the ledger, for the parent to file. The run gave PIT the four `Practice*Test` classes and `CardTypesTest`.

### How Practice's TIMED_OUT rows were bounded (commit 47ecbd1)

1. `ComposeIdleLimit` from the merge did not change these rows. In the first all-lines run after the merge, 12 minions had timed out after 10 minutes, so I stopped it. These tests wait in `PracticeCardsTest`'s own waits, not in a Compose wait for idle.
2. Cause: the tests waited up to 60 s for a card's state (`waitFor`, `waitForThePlayer`, `onCards`), for a latch, or for a `runTest` body. PIT stops a test after 30 s plus 1.25 times its normal time. So a mutant that kept a state from coming outlasted PIT, and showed as TIMED_OUT. Measured before the merge: with `timeoutConstInMillis` at 150 000 in a scratch worktree, all 49 mutants on the 19 timed-out lines were KILLED (run `prt1`, 1742 s).
3. Fix: one `PATIENCE_SECONDS` value for all these waits. It is 15 s in a mutation run (`crosstune.mutationRun`, which PIT sets) and 60 s elsewhere, as before. Normal runs wait exactly as long as before.
4. Measured on the same 19 lines with the fix (run `prt2`, 595 s): 48 KILLED, 1 TIMED_OUT.
5. The one left was `inApp`'s `block { latest }` at line 632, "replaced return value with null". I applied that mutant by hand and ran the tests. The thread dump showed no hang in the cards: each test failed at its bounded wait. But `clockEvidenceSaysWhenThePendingSeekIsCancelled` ran in `runTest` with its default 1-minute limit. The mutant kept polling in virtual time, and the test ended after 60.087 s with `UncompletedCoroutinesError: After waiting for 1m`. So that test, and `gradingGoesOnAndAMissedCardComesBack`, now take `runTest(timeout = PATIENCE_SECONDS.seconds)`.
6. Measured on line 632 with both fixes (run `prt3`, 249 s): 3 KILLED. That test kills the mutant.
7. The five Practice test classes pass with the fix in a normal run: 184 tests, 0 failures.

## SungWords.kt (25 rows)

Baseline run `sw1`: KILLED 130, SURVIVED 19, NO_COVERAGE 2, TIMED_OUT 4. Final run `fsw`: KILLED 333 (209 s).

| # | Line | Class.method | Mutant | Before | After | Killed by (after) |
|---|---|---|---|---|---|---|
| 1 | 110 | `SingingListener$1.invoke` | replaced Long return value with 0L | NO_COVERAGE @110 | KILLED @110 | whatsHeardStartedWhenThePhonesClockSays |
| 2 | 131 | `SingingListener.hear` | replaced return value with null | SURVIVED @131 | excluded |  |
| 3 | 148 | `SingingListener$hear$2$1.invokeSuspend` | removed call to kotlinx/coroutines/Job::cancel$default | TIMED_OUT @148 | KILLED @148 | soundEndingBeforeTheSecondsToHearAgainAreInEndsTheHearing |
| 4 | 188 | `SingingListener.record` | changed conditional boundary | TIMED_OUT @188 | KILLED @188 | soundThatStopsComingIsntHeard |
| 5 | 188 | `SingingListener.record` | negated conditional | TIMED_OUT @188 | KILLED @188 | aWhileWithNoWordsInItIsHeardAsNoneSung |
| 6 | 289 | `SungAlignment.linesMs` | changed conditional boundary | SURVIVED @289 | KILLED @289 | aLineHeardASecondOffIsStillPlaced |
| 7 | 289 | `SungAlignment.linesMs` | changed conditional boundary | SURVIVED @289 | KILLED @289 | aLineHeardASecondOffIsStillPlaced |
| 8 | 290 | `SungAlignment.linesMs` | Replaced integer addition with subtraction | SURVIVED @290 | not generated |  |
| 9 | 290 | `SungAlignment.linesMs` | removed call to kotlin/collections/CollectionsKt::throwIndexOverflow | NO_COVERAGE @290 | not generated |  |
| 10 | 296 | `SungAlignment.linesMs` | changed conditional boundary | SURVIVED @296 | KILLED @297 | aLineTimedWordByWordIsPlacedByMostOfItsWords |
| 11 | 301 | `SungAlignment.linesMs` | changed conditional boundary | SURVIVED @301 | KILLED @300 | aLineTimedWordByWordIsPlacedByMostOfItsWords |
| 12 | 301 | `SungAlignment.linesMs` | changed conditional boundary | SURVIVED @301 | KILLED @300 | aLineTimedWordByWordIsPlacedByMostOfItsWords |
| 13 | 338 | `SungAlignment.near` | changed conditional boundary | SURVIVED @338 | KILLED @339 | linesTimedTenSecondsFromWhatsHeardAreWeighedToo |
| 14 | 338 | `SungAlignment.near` | changed conditional boundary | SURVIVED @338 | KILLED @339 | linesTimedTenSecondsFromWhatsHeardAreWeighedToo |
| 15 | 352 | `SungAlignment.near` | changed conditional boundary | SURVIVED @352 | KILLED @353 | linesTimedAsFarOffAsCanBeStillTell |
| 16 | 362 | `SungAlignment.far` | Replaced integer addition with subtraction | SURVIVED @362 | KILLED @363 | theLastLineFarOffIsFoundByItsWordsSungAsLongAsLastLinesAre |
| 17 | 365 | `SungAlignment.far` | Replaced long addition with subtraction | KILLED @365, SURVIVED @365 | KILLED @367 | placesFarOffFoundCloseTogetherAreOnePlaceWhateverTheirWords |
| 18 | 365 | `SungAlignment.far` | Replaced long addition with subtraction | KILLED @365, SURVIVED @365 | KILLED @367 | placesFarOffFoundCloseTogetherAreOnePlaceWhateverTheirWords |
| 19 | 368 | `SungAlignment.far` | changed conditional boundary | KILLED @368 | KILLED @370 | theLastLineFarOffIsFoundByItsWordsSungAsLongAsLastLinesAre |
| 20 | 369 | `SungAlignment.far` | changed conditional boundary | SURVIVED @369 | KILLED @370 | theLastLineFarOffIsFoundByItsWordsSungAsLongAsLastLinesAre |
| 21 | 380 | `SungAlignment.matchingWhereTimed` | Replaced integer addition with subtraction | SURVIVED @380 | KILLED @380 | aLineEndingAsTheFirstWordIsHeardWasNotSungThen |
| 22 | 417 | `SungAlignment.matched` | changed conditional boundary | KILLED @417, SURVIVED @417 | KILLED @419 | aLineCanBePlacedAloneWithEnoughWordsThatArentMostlyInAnother |
| 23 | 417 | `SungAlignment.matched` | changed conditional boundary | KILLED @417, SURVIVED @417 | KILLED @419 | aLineCanBePlacedAloneWithEnoughWordsThatArentMostlyInAnother |
| 24 | 417 | `SungAlignment.matched` | changed conditional boundary | KILLED @417, SURVIVED @417 | KILLED @419 | aLineCanBePlacedAloneWithEnoughWordsThatArentMostlyInAnother |
| 25 | 426 | `SungAlignment.matched` | changed conditional boundary | SURVIVED @426 | KILLED @426 | aLineCanBePlacedAloneWithEnoughWordsThatArentMostlyInAnother, wordsHeardWhereNoLineIsTimedPlaceNoLine |


1. Killed by tests (commit cf4b351): `linesTimedTenSecondsFromWhatsHeardAreWeighedToo`, `aLineHeardASecondOffIsStillPlaced`, `theLastLineFarOffIsFoundByItsWordsSungAsLongAsLastLinesAre`, `placesFarOffFoundCloseTogetherAreOnePlaceWhateverTheirWords`, `whatsHeardStartedWhenThePhonesClockSays`, and new cases in `linesTimedAsFarOffAsCanBeStillTell`, `eachLineHeardIsPlacedWhereItsSung`, `aLineTimedWordByWordIsPlacedByMostOfItsWords` and `linesFarOffAreFoundWhateverHowTheyAreTimed...`.
2. TIMED_OUT made to fail:
   1. `soundThatStopsComingIsntHeard` now runs off the test thread, in `withTimeout(5_000)`. The `read <= 0` boundary mutant at line 188 spun forever on a recording that gives 0 (seen in a thread dump of the PIT minion). Now it is KILLED.
   2. `soundEndingBeforeTheSecondsToHearAgainAreInEndsTheHearing` runs its hearing in `withTimeout(5_000)`. The removed `again.cancel()` at line 148 now fails the test.
   3. The `while (recorded < audio.size)` boundary at line 186 read once more after a full buffer. The real microphone answers a read of no sound with 0, but `FakeMicrophone` waited for more. With the fake fixed (see Summary item 6.3), the mutant ends every hearing with nothing and is KILLED.
3. Rewrites, all in `SungAlignment`. Each removes a value that no reader used. The tests above, and the existing ones, show the same results:
   1. `linesMs` no longer passes the next line's start to `wordsOf` (rows at line 290). When a line's later words are sung tells nothing there.
   2. `far` no longer shifts the lines' ends. `near` reads only when lines and their words start.
   3. `matchingWhereTimed` no longer passes when and in which line: it compares which words only.
   4. `matched` counts down with `downTo`, which compiles to one bound check per loop, and that boundary mutant reads index -1 and fails. `indices.reversed()` made two checks, one of them equivalent.
4. Exclusion: `SingingListener.hear`, "replaced return value with null", line 131 only. Both returns inside the recording's `use` already return null. Kotlin maps them to the `use` line. Plugin tests: excluded at 131; kept at line 149; kept for "negated conditional" at 131; kept for `hearAgain` at 131.

### Not done

None.

## Chords.kt (21 rows)

Baseline run `cd1`: KILLED 106, SURVIVED 12, TIMED_OUT 7, MEMORY_ERROR 2. Final run `fcd`: KILLED 529, TIMED_OUT 4, MEMORY_ERROR 2 (285 s).

| # | Line | Class.method | Mutant | Before | After | Killed by (after) |
|---|---|---|---|---|---|---|
| 1 | 49 | `ChordSheets.inParts` | Replaced integer addition with subtraction | KILLED @49, SURVIVED @49 | KILLED @49 | chordsMoveOntoTheLineInKanaOverTheReadingOfWhatTheyWereOver |
| 2 | 59 | `ChordSheets.asFarAlong` | Replaced integer subtraction with addition | SURVIVED @59 | not generated |  |
| 3 | 131 | `ChordSheets$ttRules$1.invokeSuspend` | negated conditional | TIMED_OUT @131 | TIMED_OUT @131 |  |
| 4 | 142 | `ChordSheets$ttRules$1.invokeSuspend` | Replaced integer addition with subtraction | TIMED_OUT @142 | TIMED_OUT @142 |  |
| 5 | 254 | `ChordSheets.chordLinks$lambda$0` | replaced int return with 0 | MEMORY_ERROR @254 | MEMORY_ERROR @254 |  |
| 6 | 311 | `ChordSheets$linkedNames$1.invokeSuspend` | Replaced integer addition with subtraction | TIMED_OUT @311 | TIMED_OUT @311 |  |
| 7 | 371 | `ChordSheets.fromJTotal` | Changed increment from 1 to -1 | MEMORY_ERROR @371 | MEMORY_ERROR @371 |  |
| 8 | 412 | `ChordSheets.letterAt` | changed conditional boundary | SURVIVED @412 | excluded |  |
| 9 | 413 | `ChordSheets.letterAt` | changed conditional boundary | SURVIVED @413 | KILLED @413 | aChordThatIsVisuallyHalfwayUsesTheNextLetter |
| 10 | 414 | `ChordSheets.letterAt` | changed conditional boundary | SURVIVED @414 | excluded |  |
| 11 | 535 | `ChordSheets.chordWikiArtist` | changed conditional boundary | SURVIVED @535 | not generated |  |
| 12 | 623 | `ChordSheets.fromUltimateGuitar` | Changed increment from 1 to -1 | TIMED_OUT @623 | TIMED_OUT @624 |  |
| 13 | 836 | `ChordSheets.timesOf` | negated conditional | KILLED @836, SURVIVED @836 | KILLED @837 | theLastLineKeepsEachLatinLetterOffsetEvenInsideACombiningSequence, theLastWordKeepsItsStartWhenThereIsNoNextLine |
| 14 | 866 | `ChordSheets.wordAt` | changed conditional boundary | TIMED_OUT @866 | KILLED @864 | aChordIsPlayedWhenItsLetterIsSung |
| 15 | 867 | `ChordSheets.wordAt` | Replaced integer subtraction with addition | TIMED_OUT @867 | not generated |  |
| 16 | 868 | `ChordSheets.wordAt` | Replaced integer addition with subtraction | TIMED_OUT @868 | not generated |  |
| 17 | 868 | `ChordSheets.wordAt` | changed conditional boundary | SURVIVED @868 | KILLED @864 | aChordIsPlayedWhenItsLetterIsSung |
| 18 | 890 | `ChordSheets.estimatedOffsets` | changed conditional boundary | SURVIVED @890 | not generated |  |
| 19 | 935 | `ChordSheets$Letters.firstOf` | replaced int return with 0 | SURVIVED @935 | not generated |  |
| 20 | 940 | `ChordSheets$Letters.key` | changed conditional boundary | SURVIVED @940 | not generated |  |
| 21 | 940 | `ChordSheets$Letters.key` | changed conditional boundary | SURVIVED @940 | not generated |  |


The table looks for each row's mutant near the ledger's line. The `wordAt` rewrite made every line below it 7 lines higher, so rows 18 to 21 show "not generated". At their new lines: `firstOf` line 928 is KILLED; the boundary mutants of `estimatedOffsets` line 883 and `Letters.key` line 933 are excluded (item 4), and the other mutants there are KILLED. Row 11: the ChordWiki fix changed that check, and its mutants at lines 536 and 537 are KILLED.

1. Real bug fixed with a test (commit 6db36e4): the ChordWiki singer mark. See Summary item 4.2.
2. Killed by tests in `ChordSheetsTest` and `JTotalWidthsTest`: a chord in a part with no reading, a chord past the end of a line in Latin letters, a chord at the start of a line whose first letters do not line up, the tie within 0.006 columns on J-Total, the last word's own pace, a word with no letters, and an end right at a line's start.
3. Rewrites:
   1. `wordAt` finds a chord's word with a plain look along the line's few words, not a binary search. It is shorter, and the tests of chords at, before and past each word pass.
   2. `asFarAlong` drops a clamp and the check for an empty line: `lastIndexOf` already looks from the end when the start is past the last letter, and gives -1 on an empty line, so the result is 0 as before. The old edge-case tests pass.
4. Exclusions, "changed conditional boundary" only, each pinned to its line:
   1. `ChordSheets.letterAt`, lines 412 and 414: no letters add 0.001 to 0.006 columns, as none is that narrow. So a start is never just that far past the best.
   2. `ChordSheets.estimatedOffsets`, line 883: the offset at a letter's end is set again right after its loop.
   3. `ChordSheets$Letters.key`, line 933: only letters and digits are keyed, and both ends of the full-width range are marks.

### Not done

1. `ChordSheets$ttRules$1.invokeSuspend`, lines 131 to 142: TIMED_OUT 2
2. `ChordSheets.chordLinks$lambda$0`, line 254: MEMORY_ERROR 1
3. `ChordSheets$linkedNames$1.invokeSuspend`, line 311: TIMED_OUT 1
4. `ChordSheets.fromJTotal`, line 371: MEMORY_ERROR 1
5. `ChordSheets.fromUltimateGuitar`, line 624: TIMED_OUT 1

These six ledger rows are not caught. PIT reports them TIMED_OUT (4) or MEMORY_ERROR (2), with and without `ComposeIdleLimit`. Each mutant stops a scanner's loop from moving forward, so the mutated production loop runs forever, or grows a list until the heap is full.

To find where each one hangs, I applied each mutant by hand at 47ecbd1 and ran the ten Chords test classes of the final run with Gradle. I took a `jstack` of the test JVM at 60 s and 90 s after it started, then put the source back. The trimmed dumps are in `dumps/` next to this file: only the threads that run app code, each with its full stack. Gradle runs the tests in its own order, which can differ from PIT's. So the test named is the one that hung first in that order.

1. Line 131, `ttRules`, `while (at >= 0)` becomes `while (at < 0)`: hangs in `ChordSheetsTest.jTotalUsesTheLastActiveTtFontRule` (ChordSheetsTest.kt:615). The test's own thread is RUNNABLE in `ttRules` at Chords.kt:142 in both dumps, with 47 s and then 77 s of CPU. Dumps `ttRules-131.60s.txt`, `ttRules-131.90s.txt`.
2. Line 142, `ttRules`, `at + 1` becomes `at - 1`: hangs in `PagesReadAsMainReadTest.aSheetsChordsAreReadAsMainReadThem` (PagesReadAsMainReadTest.kt:231). The test thread is RUNNABLE in `indexOf`, called from `ttRules` at Chords.kt:142, in both dumps. Dumps `ttRules-142.*`.
3. Line 254, `chordLinks`, the link end lambda returns 0: `ChordFinderTest.aJapaneseTitleOrArtistAloneStillLooksUpTheOtherNameForJTotal` (ChordFinderTest.kt:354) waits in `chords` (line 51). The "chord lookups" thread is in `withoutTags` (PageParts.kt:187). The test then fails with `OutOfMemoryError: Java heap space`. Dumps `chordLinks-254.*`.
4. Line 311, `linkedNames`, `at + 1` becomes `at - 1`: the same ChordFinderTest test waits in `chords`. The "chord lookups" thread is RUNNABLE in `linkedNames` at Chords.kt:311 in both dumps, with 46 s and then 76 s of CPU. Dumps `linkedNames-311.*`.
5. Line 371, `fromJTotal`, `index++` becomes `index--`: the same ChordFinderTest test waits in `chords`. The "chord lookups" thread is in `linkedNames` (Chords.kt:300) at 60 s and in `fromJTotal` (Chords.kt:369) at 90 s. The test then fails with `OutOfMemoryError: Java heap space`. Dumps `fromJTotal-371.*`.
6. Line 624, `fromUltimateGuitar`, `index++` becomes `index--`: `ChordFinderTest.aTitleIsLookedUpWithoutWhatItAddsInBrackets` (ChordFinderTest.kt:1135) waits in `chords`. The "chord lookups" thread is in `letterName` (Chords.kt:209) at 60 s and in `fromUltimateGuitar` at 90 s. The run then ends with `OutOfMemoryError: Java heap space` in `fromUltimateGuitar` (Chords.kt:619), called from `ChordFinder.searchUltimateGuitar`. A first try also ran out of heap in `ChordSheetsTest.ultimateGuitarsChordsAreOverTheLetterTheyStartOn` (ChordSheetsTest.kt:142). Dumps `fromUltimateGuitar-624.*`.

Why I did not bound these:

1. Rows 1 and 2 spin on the test's own thread, in production code. No test wait is involved, and the real loops always move forward, so a bound in the app would only be there for the mutant.
2. In rows 3 to 6 the test waits in `runBlocking { finder.chordsOf(...) }`. The lookup runs in `withContext(lookups)`, which waits for its block, and a spinning block never checks for cancel. So a timeout around it ends nothing. A test that gave up waiting on another thread would leave the spinning thread, still filling the heap in rows 3, 5 and 6, inside the same PIT minion. The next mutants in that minion would then time out or run out of memory for the wrong reason, and a survivor could show as detected.

## BorrowedTimings.kt (18 rows)

Baseline run `bt2`: KILLED 82, SURVIVED 20. Final run `fbt`: KILLED 122 (52 s).

| # | Line | Class.method | Mutant | Before | After | Killed by (after) |
|---|---|---|---|---|---|---|
| 1 | 51 | `BorrowedTimings.retime` | changed conditional boundary | SURVIVED @51 | KILLED @51 | aLineThereCountsWithThreeFifthsOfItsLettersLinedUp |
| 2 | 56 | `BorrowedTimings.retime` | changed conditional boundary | SURVIVED @56 | KILLED @56 | theOtherCopyLendsTimesOnceThreeFifthsOfItsLinesLineUp |
| 3 | 56 | `BorrowedTimings.retime` | negated conditional | KILLED @56, SURVIVED @56 | KILLED @56 | aLineThereCountsWithThreeFifthsOfItsLettersLinedUp, theOtherCopyLendsTimesOnceThreeFifthsOfItsLinesLineUp |
| 4 | 69 | `BorrowedTimings.agrees` | changed conditional boundary | SURVIVED @69 | KILLED @69 | borrowedTimesAgreeWithRoughOnesWhenMostAreClose |
| 5 | 77 | `BorrowedTimings.timeAt` | changed conditional boundary | SURVIVED @77 | excluded |  |
| 6 | 79 | `BorrowedTimings.timeAt` | Replaced integer subtraction with addition | SURVIVED @79 | KILLED @79 | aLineBeforeTheFirstThereIsAsFarBeforeIt |
| 7 | 80 | `BorrowedTimings.timeAt` | changed conditional boundary | SURVIVED @80 | excluded |  |
| 8 | 94 | `BorrowedTimings.lineUp` | changed conditional boundary | SURVIVED @94 | KILLED @94 | wordsJustShortEnoughAreLinedUp |
| 9 | 101 | `BorrowedTimings.lineUp` | changed conditional boundary | SURVIVED @101 | KILLED @102 | ofWaysAsCloseTheLaterLetterThereLinesUp |
| 10 | 101 | `BorrowedTimings.lineUp` | negated conditional | KILLED @101, SURVIVED @101 | KILLED @102 | noLettersOnEitherSideLineUpWithNothing, ofWaysAsCloseTheLaterLetterThereLinesUp |
| 11 | 102 | `BorrowedTimings.lineUp` | changed conditional boundary | SURVIVED @102 | KILLED @102 | ofWaysAsCloseTheLaterLetterThereLinesUp |
| 12 | 104 | `BorrowedTimings.lineUp` | Replaced integer multiplication with division | SURVIVED @104 | not generated |  |
| 13 | 105 | `BorrowedTimings.lineUp` | changed conditional boundary | SURVIVED @105 | KILLED @104 | ofWaysAsCloseTheLaterLetterThereLinesUp |
| 14 | 107 | `BorrowedTimings.lineUp` | Replaced integer subtraction with addition | SURVIVED @107 | KILLED @107 | noLettersOnEitherSideLineUpWithNothing, ofWaysAsCloseTheLaterLetterThereLinesUp |
| 15 | 108 | `BorrowedTimings.lineUp` | Replaced integer subtraction with addition | KILLED @108, SURVIVED @108 | KILLED @107 | noLettersOnEitherSideLineUpWithNothing, ofWaysAsCloseTheLaterLetterThereLinesUp |
| 16 | 111 | `BorrowedTimings.lineUp` | changed conditional boundary | SURVIVED @111 | KILLED @110 | ofWaysAsCloseTheLaterLetterThereLinesUp |
| 17 | 124 | `BorrowedTimings.lineUp` | changed conditional boundary | SURVIVED @124 | KILLED @123 | noLettersOnEitherSideLineUpWithNothing |
| 18 | 124 | `BorrowedTimings.lineUp` | changed conditional boundary | SURVIVED @124 | KILLED @123 | noLettersOnEitherSideLineUpWithNothing |


1. Killed by tests (commit ae6456c, `BorrowedTimingsTest`): `aLineThereCountsWithThreeFifthsOfItsLettersLinedUp`, `theOtherCopyLendsTimesOnceThreeFifthsOfItsLinesLineUp`, `wordsJustShortEnoughAreLinedUp`, `ofWaysAsCloseTheLaterLetterThereLinesUp`, and new cases for the agreement bound, the cell limit and each tie the letter alignment breaks.
2. Rewrite: the alignment no longer writes its first row and column. The walk back stops once either word is used up, so it never reads them. Now the walk's own bounds are caught by the tests with an empty side.
3. Exclusion: `BorrowedTimings.timeAt`, "changed conditional boundary". At an anchor's own letter, the anchors on either side give that anchor's time, and `after == 0` is checked first.

### Not done

None.

## MetadataParsers.kt (17 rows)

Baseline run `mp1`: KILLED 140, SURVIVED 12, NO_COVERAGE 1, TIMED_OUT 1. Final run `fmp`: KILLED 634, SURVIVED 16, NO_COVERAGE 6, TIMED_OUT 3 (470 s).

| # | Line | Class.method | Mutant | Before | After | Killed by (after) |
|---|---|---|---|---|---|---|
| 1 | 254 | `MetadataParsers.spotifyCovers$lambda$3` | Replaced integer subtraction with addition | KILLED @254, SURVIVED @254 | KILLED @254 | playlistCoversSkipWhatTheServiceLeftOut, playlistSongsComeWithTheirCoversLinksAndTheTotal |
| 2 | 441 | `MetadataParsers.beforeDescription` | changed conditional boundary | SURVIVED @441 | excluded |  |
| 3 | 441 | `MetadataParsers.beforeDescription` | changed conditional boundary | SURVIVED @441 | excluded |  |
| 4 | 442 | `MetadataParsers.beforeDescription` | changed conditional boundary | SURVIVED @442 | KILLED @442 | aSpotifyPageTitleIsReadAsItsSongInEachLanguage |
| 5 | 633 | `MetadataParsers.youtubeVideo` | changed conditional boundary | not generated | not generated |  |
| 6 | 647 | `MetadataParsers.beforeItInJapanese` | changed conditional boundary | SURVIVED @647 | excluded |  |
| 7 | 678 | `MetadataParsers.artistSeparator` | Changed increment from 1 to -1 | SURVIVED @678 | KILLED @678 | aDashInsideBracketsDoesNotSplitTheTitle |
| 8 | 899 | `MetadataParsers.soundCloud` | changed conditional boundary | SURVIVED @899 | not generated |  |
| 9 | 930 | `MetadataParsers.splitBy` | changed conditional boundary | SURVIVED @930 | KILLED @931 | bandcampPagesSplitNameAndArtist |
| 10 | 602,603,604 | `MetadataParsers.youtubeVideo` | negated conditional | KILLED @605 | KILLED @605 | youtubeTopicTitlesKeepTheirDash |
| 11 | 918,919,920,921,922,923 | `MetadataParsers.bandcampAlbumSongs` | replaced return value with Collections.emptyList | KILLED @922 | KILLED @923 | tidalSoundCloudAndBandcampPagesLackingPartsGiveWhatIsThere |
| 12 | 918,919,920,921,922,923 | `MetadataParsers.bandcampAlbumSongs` | replaced return value with Collections.emptyList | KILLED @922 | KILLED @923 | tidalSoundCloudAndBandcampPagesLackingPartsGiveWhatIsThere |
| 13 | 918,919,920,921,922,923 | `MetadataParsers.bandcampAlbumSongs` | replaced return value with Collections.emptyList | KILLED @922 | KILLED @923 | tidalSoundCloudAndBandcampPagesLackingPartsGiveWhatIsThere |
| 14 | 798,799,800,801,802,803,804,805 | `MetadataParsers.spotifyEmbedTracks` | replaced return value with Collections.emptyList | KILLED @801, KILLED @805 | KILLED @801, KILLED @805 | spotifyEmbedPagesWithoutTheirSongListGiveNone |
| 15 | 798,799,800,801,802,803,804,805 | `MetadataParsers.spotifyEmbedTracks` | replaced return value with Collections.emptyList | KILLED @801, KILLED @805 | KILLED @801, KILLED @805 | spotifyEmbedPagesWithoutTheirSongListGiveNone |
| 16 | 617,618,619,620,621,622,623,624,625,626,627,628 | `MetadataParsers.youtubeVideo` | changed conditional boundary | not generated | not generated |  |
| 17 | 364,365,366,367,368,369,370,371,372,373,374,375,376,377,378,379,380,381,382,383,384,385,386,387,388,389,390,391,392,393,394,395,396,397,398,399,400,401,402,403,404,405,406,407,408,409,410 | `MetadataParsers.spotifyPageWordings$lambda$0$0` | replaced return value with null | not generated | not generated |  |


1. Killed by tests (commit ed7990d, `MetadataParsersTest`): brackets inside brackets, a Spotify title with nothing before its colon, a song named in marks alone, a Bandcamp title that is only its credit, and a cover listed before a bigger one.
2. Rewrite: SoundCloud's check for an empty author is gone. A trimmed title never ends with " by ", so an empty author never matched.
3. Exclusions, "changed conditional boundary" only:
   1. `MetadataParsers.beforeDescription`, line 441: a page's title is trimmed, so a spaced dash never starts it, and of two dashes found at one place either is the last.
   2. `MetadataParsers.beforeItInJapanese`, lines 645 and 647: a dash or a Japanese letter at the very start leaves no song before it, which is none too.

### Not done

1. `MusicMetadata.getHeardLengthMs`, line 30: SURVIVED 1
2. `MetadataParsers.withoutBlankSong`, line 143: TIMED_OUT 1
3. `MetadataParsers.youtubeMusicVideo`, line 284: SURVIVED 2
4. `MetadataParsers.youtubeMusicPage$lambda$3`, line 304: SURVIVED 1
5. `MetadataParsers.youtubeMusicPage$collect`, lines 308 to 312: SURVIVED 4
6. `MetadataParsers.youtubeMusicPage`, line 315: SURVIVED 1
7. `MetadataParsers$SpotifyWording.songAndArtist`, lines 382 to 396: SURVIVED 1, TIMED_OUT 1
8. `MetadataParsers.withoutFileNumber$app`, lines 495 to 501: NO_COVERAGE 6, SURVIVED 5
9. `MetadataParsers.withoutTrailingNoise$app`, line 580: TIMED_OUT 1
10. `MetadataParsers.deezer`, line 819: SURVIVED 1

These are outside the ledger. `withoutFileNumber` is called only from `SongNames.kt`, whose tests (`SongNamesEdgesTest`, `NamesGoldenTest`) were not in this run. So its rows may be killed outside this narrowed run. `SpotifyWording.songAndArtist` line 382 (`beforeLength >= artistEnd`): at equal lengths the next step finds no artist either, so it is equivalent. Line 396 (`start - 1` to `start + 1` in `previousSetBit`): the loop no longer moves back, so it runs until PIT stops it. PIT counts that as detected, but by the brief's rule a timed-out mutant is not caught. The same goes for the TIMED_OUT rows at lines 143 and 580. All three are outside the ledger, for the parent to file.

## SungTiming.kt (15 rows)

Baseline run `st1`: KILLED 112, SURVIVED 5. Final run `fst`: KILLED 522, SURVIVED 16, NO_COVERAGE 4, TIMED_OUT 4 (404 s).

| # | Line | Class.method | Mutant | Before | After | Killed by (after) |
|---|---|---|---|---|---|---|
| 1 | 62 | `SungTiming.timed` | replaced return value with Collections.emptyList | KILLED @63 | KILLED @63 | theLastLineHeardInJapaneseIsLitTillItsSung |
| 2 | 73 | `SungTiming.linesMs` | replaced return value with Collections.emptyMap | not generated | not generated |  |
| 3 | 378 | `SungTiming.found` | changed conditional boundary | SURVIVED @378 | excluded |  |
| 4 | 378 | `SungTiming.found` | changed conditional boundary | SURVIVED @378 | excluded |  |
| 5 | 504 | `SungTiming.likeness` | changed conditional boundary | SURVIVED @504 | excluded |  |
| 6 | 507 | `SungTiming.likeness` | changed conditional boundary | SURVIVED @507 | excluded |  |
| 7 | 457,458 | `SungTiming.chained` | changed conditional boundary | KILLED @461 | KILLED @461 | aSkippedLineCanStillHaveStrongMatchesBeforeAndAfterIt |
| 8 | 457,458 | `SungTiming.chained` | replaced return value with Collections.emptyList | not generated | not generated |  |
| 9 | 293,294,295,296 | `SungTiming.backed` | changed conditional boundary | KILLED @295, KILLED @296, SURVIVED @293 | excluded |  |
| 10 | 385,386,387,388,389,390,391,392 | `SungTiming.found` | changed conditional boundary | KILLED @386, KILLED @388, KILLED @392 | KILLED @386, KILLED @388, KILLED @392 | aLineHeardAtTwoTimesHalfAsSureElsewhereIsntTimed, wordsHalfHeardAreJustEnoughNearWhereTheLineIsLikelySung |
| 11 | 385,386,387,388,389,390,391,392 | `SungTiming.found` | changed conditional boundary | KILLED @386, KILLED @388, KILLED @392 | KILLED @386, KILLED @388, KILLED @392 | aLineHeardAtTwoTimesHalfAsSureElsewhereIsntTimed, wordsHalfHeardAreJustEnoughNearWhereTheLineIsLikelySung |
| 12 | 385,386,387,388,389,390,391,392 | `SungTiming.found` | changed conditional boundary | KILLED @386, KILLED @388, KILLED @392 | KILLED @386, KILLED @388, KILLED @392 | aLineHeardAtTwoTimesHalfAsSureElsewhereIsntTimed, wordsHalfHeardAreJustEnoughNearWhereTheLineIsLikelySung |
| 13 | 385,386,387,388,389,390,391,392 | `SungTiming.found` | changed conditional boundary | KILLED @386, KILLED @388, KILLED @392 | KILLED @386, KILLED @388, KILLED @392 | aLineHeardAtTwoTimesHalfAsSureElsewhereIsntTimed, wordsHalfHeardAreJustEnoughNearWhereTheLineIsLikelySung |
| 14 | 300,301,302,303,304,305,306,307,308,309 | `SungTiming.filled` | Replaced integer subtraction with addition | not generated | not generated |  |
| 15 | 300,301,302,303,304,305,306,307,308,309 | `SungTiming.filled` | changed conditional boundary | KILLED @309 | KILLED @309 | aLineNotMadeOutBetweenTwoHeardIsPutBetweenThem |


1. Exclusions (commit c3c7325), "changed conditional boundary" only, each pinned to its line:
   1. `SungTiming.backed`, line 293: a chain has each line once, so two beside are never one line.
   2. `SungTiming.found`, line 378: with one word heard or written, no two pairs line up, and a line needs two. So `found`'s loops may skip it.
   3. `SungTiming.likeness`, lines 504 and 507: words that `likeness` compares have two letters at least.
2. No test or rewrite was needed. The other rows were killed at baseline, or their code was gone at 2f5b9ae (not generated before and after).

### Not done

1. `SpokenWords.plain`, line 45: SURVIVED 1
2. `SungTiming$HeardAt.getWithin`, line 103: NO_COVERAGE 1
3. `SungTiming$Found.getMs`, line 117: NO_COVERAGE 1
4. `SungTiming$Found.getOwned`, line 117: NO_COVERAGE 1
5. `SungTiming$Found.getWords`, line 117: NO_COVERAGE 1
6. `SungTiming.starting`, lines 182 to 187: SURVIVED 2
7. `SungTiming$ChainScores.add`, line 258: TIMED_OUT 2
8. `SungTiming$ChainScores.best`, line 269: TIMED_OUT 2
9. `SungTiming$ChainScores.better`, line 284: SURVIVED 1
10. `SungTiming.nearFills`, line 336: SURVIVED 1
11. `SungTiming.farFills`, line 354: SURVIVED 2
12. `SungTiming.distinctWordStarts`, lines 362 to 364: SURVIVED 4
13. `SungTiming.traced`, lines 403 to 406: SURVIVED 4
14. `SungTiming.startOf`, line 450: SURVIVED 1

These are outside the ledger, for the parent to file. The run gave PIT `SungTimingTest`, `SungChorusTest` and `UntimedSingingTest`. The TIMED_OUT rows in `ChainScores` change a loop step, so the loop never ends. PIT counts them as detected, but by the brief's rule they are not caught.

## ServiceApis.kt (11 rows)

Baseline run `sa1`: KILLED 35, SURVIVED 6, NO_COVERAGE 1. Final run `fsa`: KILLED 118, NO_COVERAGE 19 (65 s).

| # | Line | Class.method | Mutant | Before | After | Killed by (after) |
|---|---|---|---|---|---|---|
| 1 | 34 | `ServiceApis._init_$lambda$0` | Replaced long division with multiplication | SURVIVED @34 | KILLED @34 | audiomackRequestsAreSignedAsItsWebsiteSignsThem |
| 2 | 34 | `ServiceApis._init_$lambda$0` | replaced long return with 0 | SURVIVED @34 | KILLED @34 | audiomackRequestsAreSignedAsItsWebsiteSignsThem |
| 3 | 35 | `ServiceApis._init_$lambda$1` | replaced return value with "" | SURVIVED @35 | KILLED @35 | audiomackRequestsAreSignedAsItsWebsiteSignsThem |
| 4 | 72 | `ServiceApis.tidalTracks` | changed conditional boundary | KILLED @72 | KILLED @73 | aFullTidalPageEndsAtEitherTheReportedTotalOrTheAppsLimit |
| 5 | 76 | `ServiceApis.tidalTracks` | changed conditional boundary | KILLED @76 | KILLED @78 | aFullTidalPageEndsAtEitherTheReportedTotalOrTheAppsLimit, aTidalListsSongsComePageByPageWithVersionsAndCovers |
| 6 | 115 | `ServiceApis.soundCloud` | negated conditional | KILLED @115, SURVIVED @115 | KILLED @117 | soundCloudsKeyIsReadFromItsWebsiteOnceAndAgainWhenTurnedAway |
| 7 | 194 | `ServiceApis.signed$lambda$2` | replaced return value with null | NO_COVERAGE @194 | KILLED @198 | audiomackRequestsAreSignedAsItsWebsiteSignsThem |
| 8 | 264 | `ServiceApis$Companion.tidalTrack` | negated conditional | KILLED @264 | KILLED @267 | aTidalListsSongsComePageByPageWithVersionsAndCovers |
| 9 | 267 | `ServiceApis$Companion.tidalTrack` | replaced return value with null | KILLED @267 | KILLED @270 | aTidalListsSongsComePageByPageWithVersionsAndCovers |
| 10 | 299 | `ServiceApis$Companion.audiomackTrack` | changed conditional boundary | SURVIVED @299 | KILLED @302 | anAudiomackAlbumsSongsShareItsCoverAndUploader |
| 11 | 299 | `ServiceApis$Companion.audiomackTrack` | changed conditional boundary | SURVIVED @299 | KILLED @302 | anAudiomackAlbumsSongsShareItsCoverAndUploader |


1. Real bug fixed with a test (commit 19c915c): TIDAL paging. See Summary item 4.1. The test's fake TIDAL in `ServiceApisTest` can now give songs with no name, and it fails on a page at an offset it does not expect.
2. Killed by tests in `ServiceApisTest`: the real clock and one-off string in the Audiomack signature, a 403 from SoundCloud, Audiomack links with half their name, and the OAuth sort.
3. Rewrite: the OAuth parameters sort by name alone. A map's names are each there once, so the second key never decided.

### Not done

1. `ServiceApis.spotifyIds`, lines 154 to 159: NO_COVERAGE 7
2. `ServiceApis$spotifyIds$answer$1.invokeSuspend`, lines 155 to 156: NO_COVERAGE 2
3. `ServiceApis.spotifySong`, line 165: NO_COVERAGE 1
4. `ServiceApis$spotifySong$2.invokeSuspend`, line 166: NO_COVERAGE 2
5. `ServiceApis.spotifyArtistSongs`, line 173: NO_COVERAGE 1
6. `ServiceApis$spotifyArtistSongs$2.invokeSuspend`, line 174: NO_COVERAGE 2
7. `ServiceApis.prestoAlbums`, lines 232 to 236: NO_COVERAGE 4

These are outside the ledger. The Spotify and Presto functions are reached by other test classes than the two I gave PIT (`ServiceApisTest`, `LinkResolverTest`). A narrowed run can only show fewer kills, so these need a run with more test classes before anyone calls them gaps.

## SongNames.kt (9 rows)

Baseline run `sn1`: KILLED 64, SURVIVED 6. Final run `fsn`: KILLED 610, SURVIVED 118, NO_COVERAGE 91, TIMED_OUT 1 (275 s).

| # | Line | Class.method | Mutant | Before | After | Killed by (after) |
|---|---|---|---|---|---|---|
| 1 | 341 | `SongNames.asChinaWrites` | changed conditional boundary | KILLED @341 | KILLED @341 | kanjiAreWrittenAsChinaDoesOnlyInNamesThatHaveSome |
| 2 | 364 | `SongNames.sameButKanji` | changed conditional boundary | KILLED @364 | KILLED @364 | aNameWithSomeKanjiAsChinaWritesThemIsTheSameButForThem |
| 3 | 580 | `SongNames.onlyInstrumental` | replaced boolean return with true | SURVIVED @580 | KILLED @580 | anAlbumOfInstrumentalsSaysSo |
| 4 | 779 | `SongNames.soundsAlike` | changed conditional boundary | SURVIVED @779 | KILLED @779 | aNameInKatakanaSoundsLikeTheOneInLatinLettersItSays, otherNamesOrTooFewSoundsDontSoundAlike |
| 5 | 779 | `SongNames.soundsAlike` | changed conditional boundary | SURVIVED @779 | KILLED @779 | aNameInKatakanaSoundsLikeTheOneInLatinLettersItSays, otherNamesOrTooFewSoundsDontSoundAlike |
| 6 | 783 | `SongNames.soundsAlike` | changed conditional boundary | KILLED @783 | KILLED @783 | aNameInKatakanaSoundsLikeTheOneInLatinLettersItSays |
| 7 | 788 | `SongNames.consonants` | changed conditional boundary | KILLED @788, SURVIVED @788 | KILLED @788 | aNameInKatakanaSoundsLikeTheOneInLatinLettersItSays |
| 8 | 806 | `SongNames.distance$app` | negated conditional | KILLED @806 | KILLED @806 | oneEditApartIsADistanceOfOneAtMost |
| 9 | 884 | `SongNames.wordsMatch` | changed conditional boundary | not generated | not generated |  |


1. Killed by tests (commit df2fad7) in `SongNamesEdgesTest`, `SongNamesSoundTest` and `SongNamesVersionTest`.
2. Exclusion: `SongNames.titleWordsMatch`, "changed conditional boundary", line 884. Word sets of one size that hold each other are equal, so which one is called the shorter changes nothing.

### Not done

1. `SongNames.withoutFeaturing`, line 36: NO_COVERAGE 2
2. `SongNames.withoutFeaturing$lambda$0$0`, line 36: NO_COVERAGE 1
3. `SongNames.guestInBrackets`, lines 43 to 48: SURVIVED 2
4. `SongNames.guestWrittenOut`, line 55: SURVIVED 1
5. `SongNames.beginsWith`, line 74: SURVIVED 2
6. `SongNames.markEnd`, line 82: SURVIVED 1
7. `SongNames.markInBrackets`, lines 85 to 91: SURVIVED 2
8. `SongNames.editionTagIn`, lines 126 to 133: SURVIVED 10, TIMED_OUT 1
9. `SongNames.mayNameEdition`, lines 146 to 150: SURVIVED 14
10. `SongNames$TagLook.getStart`, line 158: SURVIVED 1
11. `SongNames.withoutArticle`, line 208: NO_COVERAGE 1
12. `SongNames.saysAnotherVersion`, lines 256 to 258: NO_COVERAGE 6
13. `SongNames.artistNames`, line 330: SURVIVED 3
14. `SongNames.saysInstrumental$says`, line 434: SURVIVED 1
15. `SongNames$ArtistBefore.<init>`, line 455: NO_COVERAGE 1
16. `SongNames$ArtistBefore.isTheirs`, lines 464 to 471: NO_COVERAGE 5, SURVIVED 2
17. `SongNames$ArtistBefore.partsAreTheirs`, line 476: NO_COVERAGE 1
18. `SongNames$ArtistBefore.nameIsTheirs`, line 479: NO_COVERAGE 2
19. `SongNames$ArtistBefore$Piece.<init>`, line 483: NO_COVERAGE 1
20. `SongNames$ArtistBefore$Piece.getText`, line 486: NO_COVERAGE 1
21. `SongNames$ArtistBefore$Piece.isTheirs`, lines 495 to 512: NO_COVERAGE 17, SURVIVED 10
22. `SongNames$ArtistBefore$Letters.areTheirs`, lines 536 to 540: NO_COVERAGE 1, SURVIVED 2
23. `SongNames$ArtistBefore$Letters.holds`, lines 548 to 553: NO_COVERAGE 3, SURVIVED 3
24. `SongNames$Covered.getArtist`, line 584: NO_COVERAGE 1
25. `SongNames$Covered.getTitle`, line 584: NO_COVERAGE 1
26. `SongNames.bareTitle`, line 674: SURVIVED 1
27. `SongNames.beforeLineBreak`, line 688: NO_COVERAGE 1
28. `SongNames.trimmedEnd`, line 692: NO_COVERAGE 1, SURVIVED 1
29. `SongNames$TrailingMarks.tagStart`, lines 724 to 729: SURVIVED 6
30. `SongNames.releasesOfOneSong`, line 745: NO_COVERAGE 4
31. `SongNames.names`, lines 754 to 760: NO_COVERAGE 6, SURVIVED 2
32. `SongNames.wordsMatch`, line 858: SURVIVED 1
33. `SongNames.wholeTitle`, line 865: NO_COVERAGE 4
34. `SongNames.wholeTitleWords`, lines 870 to 873: NO_COVERAGE 3
35. `SongNames.wholeTitleWords$lambda$0$isLetterOrDigit`, line 871: NO_COVERAGE 2
36. `SongNames.wholeTitleWords$lambda$1$0`, line 872: NO_COVERAGE 2
37. `SongNames.wholeTitleWords$lambda$1$isLetter`, line 872: NO_COVERAGE 2
38. `SongNames.titleWithoutNotes`, lines 902 to 905: NO_COVERAGE 1, SURVIVED 1
39. `SongNames.withoutBracketNotes`, line 921: SURVIVED 1
40. `SongNames.addNote`, line 933: SURVIVED 1
41. `SongNames$NoteToken.getEnd`, line 937: NO_COVERAGE 1
42. `SongNames.isRecordingLabel$app`, line 940: NO_COVERAGE 2
43. `SongNames$RecordingNotes.<init>`, lines 987 to 1015: SURVIVED 13
44. `SongNames$RecordingNotes.languageUnknown_delegate$lambda$0`, line 993: SURVIVED 2
45. `SongNames$RecordingNotes.afterDash`, line 1021: SURVIVED 5
46. `SongNames$RecordingNotes.isLabel`, line 1023: NO_COVERAGE 5
47. `SongNames$RecordingNotes.isNote`, lines 1028 to 1032: SURVIVED 2
48. `SongNames$RecordingNotes.bracketRecording`, line 1039: SURVIVED 1
49. `SongNames$RecordingNotes.lead`, lines 1043 to 1054: NO_COVERAGE 4, SURVIVED 2
50. `SongNames$RecordingNotes.location`, line 1057: NO_COVERAGE 2, SURVIVED 3
51. `SongNames$RecordingNotes.descriptor`, lines 1060 to 1066: NO_COVERAGE 1, SURVIVED 15
52. `SongNames$RecordingNotes.credit`, lines 1070 to 1071: NO_COVERAGE 2, SURVIVED 4
53. `SongNames$RecordingNotes.language`, line 1076: SURVIVED 1
54. `SongNames.noteWord`, lines 1083 to 1084: NO_COVERAGE 1, SURVIVED 1
55. `SongNames.languageVersion`, line 1098: SURVIVED 1
56. `SongNames.homeStore`, line 1158: NO_COVERAGE 2
57. `SongNames.storesWriting`, line 1168: NO_COVERAGE 1

These are outside the ledger. The run gave PIT only the four `SongNames*Test` classes. Many other tests reach `SongNames` (for example `NamesGoldenTest` and the matcher tests), so the NO_COVERAGE rows are probably covered there, and some SURVIVED rows may be killed there. They need a run with more test classes before anyone calls them gaps.

## SungReadings.kt (9 rows)

Baseline run `sr1`: KILLED 32, SURVIVED 8. Final run `fsr`: KILLED 99, SURVIVED 2, NO_COVERAGE 4 (63 s).

| # | Line | Class.method | Mutant | Before | After | Killed by (after) |
|---|---|---|---|---|---|---|
| 1 | 91 | `SungReadings.found` | Replaced integer multiplication with division | SURVIVED @91 | KILLED @90 | oneMatchedLineInThreeIsEnoughToKeep |
| 2 | 91 | `SungReadings.found` | changed conditional boundary | SURVIVED @91 | KILLED @91 | anotherSongsPageGivesNoReadings |
| 3 | 111 | `SungReadings.readPages` | changed conditional boundary | SURVIVED @111 | not generated |  |
| 4 | 113 | `SungReadings.readPages` | changed conditional boundary | KILLED @113, SURVIVED @113 | not generated |  |
| 5 | 272 | `SungReadings$Companion.matched$lambda$1$0` | negated conditional | SURVIVED @272 | not generated |  |
| 6 | 272 | `SungReadings$Companion.matched$lambda$1$0` | replaced return value with null | SURVIVED @272 | not generated |  |
| 7 | 275 | `SungReadings$Companion.matched` | negated conditional | KILLED @275, SURVIVED @275 | not generated |  |
| 8 | 277 | `SungReadings$Companion.matched` | changed conditional boundary | SURVIVED @277 | not generated |  |
| 9 | 250,251 | `SungReadings$Companion.linesOf` | replaced return value with Collections.emptyList | KILLED @251 | not generated |  |


1. Killed by tests (commit 51589ad, `SungReadingsTest`): `linesJustAsAlikeAsNeededTakeTheirReadings`, `aPageLikeOursInPartIsPassedOverForOneLikeItEnough`.
2. Rewrite: `found` gives back the first page alike enough, and nothing after `MAX_PAGES` pages. Before, a page alike in fewer than a third of the lines was kept as the best so far, but it was never given back, because the end checked the same third. The `readPages` helper and its `PagesRead` class are gone with it.

### Not done

1. `SungReadings.cachedForSavedLines`, line 62: NO_COVERAGE 3
2. `SungReadings.kept`, line 67: NO_COVERAGE 1, SURVIVED 1
3. `SungReadings.titlesOf`, line 102: SURVIVED 1

These are outside the ledger. `cachedForSavedLines` and the second branch of `kept` are reached by tests outside the four classes I gave PIT. `kept` line 67 and `titlesOf` line 102 survive. They are for the parent to file.

## Choices.kt (9 rows)

Baseline run `ch1`: KILLED 10, SURVIVED 5, NO_COVERAGE 1, TIMED_OUT 2. Final run `fch`: KILLED 15, SURVIVED 4 (140 s).

| # | Line | Class.method | Mutant | Before | After | Killed by (after) |
|---|---|---|---|---|---|---|
| 1 | 41 | `ChoicesKt.StepProgress` | Replaced float division with multiplication | SURVIVED @41 | KILLED @41 | anAppInTheWayIsListedFirstWithItsOwnPage |
| 2 | 41 | `ChoicesKt.StepProgress$lambda$0$0` | replaced float return with 0.0f | SURVIVED @41 | KILLED @41 | anAppInTheWayIsListedFirstWithItsOwnPage |
| 3 | 42 | `ChoicesKt.StepProgress` | removed call to androidx/compose/material3/ProgressIndicatorKt::LinearProgressIndicator-GJbTh5U | SURVIVED @42 | KILLED @42 | anAppInTheWayIsListedFirstWithItsOwnPage |
| 4 | 42 | `ChoicesKt.StepProgress$lambda$0$1$0` | replaced float return with 0.0f | SURVIVED @42 | KILLED @42 | anAppInTheWayIsListedFirstWithItsOwnPage |
| 5 | 44 | `ChoicesKt.StepProgress` | negated conditional | not generated | not generated |  |
| 6 | 56 | `ChoicesKt.PackageIcon-rAjV9yQ` | negated conditional | TIMED_OUT @56 | excluded |  |
| 7 | 58 | `ChoicesKt.PackageIcon-rAjV9yQ` | negated conditional | TIMED_OUT @58 | excluded |  |
| 8 | 58 | `ChoicesKt.PackageIcon-rAjV9yQ` | removed call to androidx/compose/foundation/ImageKt::Image-5h-nEew | NO_COVERAGE @58 | excluded |  |
| 9 | 72 | `ChoicesKt.appsToStop` | changed conditional boundary | SURVIVED @72 | excluded |  |


1. Killed by a test (commit 4751b42, `FixCenterTest`, helper `barAt`): the steps' bar is a third, and then two thirds, of the way.
2. Exclusions:
   1. `ChoicesKt.PackageIcon-rAjV9yQ`, all mutants: an app's own icon sits beside its name, which the row says. It is decoration.
   2. `ChoicesKt.appsToStop`, "changed conditional boundary": an empty saved name matches no package, so no row changes.
3. Rows not generated: the ledger rows of `PackageIcon` are excluded (item 2.1).

### Not done

1. `ChoicesKt.listeningService`, line 49: SURVIVED 4

This is outside the ledger, for the parent to file. The run gave PIT only `FixCenterTest`.

## ShazamSignature.kt (2 rows)

Baseline run `sh1`: KILLED 20, SURVIVED 2. Final run `fsh`: KILLED 178 (56 s).

| # | Line | Class.method | Mutant | Before | After | Killed by (after) |
|---|---|---|---|---|---|---|
| 1 | 76 | `ShazamSignature.peaks` | changed conditional boundary | SURVIVED @76 | excluded |  |
| 2 | 90 | `ShazamSignature.pickPeaks` | changed conditional boundary | SURVIVED @90 | excluded |  |


1. Exclusions (commit ee2783e), "changed conditional boundary" only:
   1. `ShazamSignature.peaks`, line 76: pass 0 sees one block at the window's far edge, which the next blocks always outweigh. So it never holds a peak.
   2. `ShazamSignature.pickPeaks`, line 90: bin 1015 is near 7.9 kHz, above every band, so a peak there is dropped anyway.
2. Both are pinned to their line, so a moved line shows its mutant again.

### Not done

None.

## Final PIT numbers

PIT on all lines of each file, at the head, with the test classes named in each section's run (`-PmutateTests`). Excluded mutants are not counted: the interceptor drops them before they run.

| File | Final run | Killed | Survived | No coverage | Timed out | Memory error |
|---|---|---|---|---|---|---|
| Practice.kt | `fpr` | 449 | 19 | 12 | 0 | 0 |
| SungWords.kt | `fsw` | 333 | 0 | 0 | 0 | 0 |
| Chords.kt | `fcd` | 529 | 0 | 0 | 4 | 2 |
| BorrowedTimings.kt | `fbt` | 122 | 0 | 0 | 0 | 0 |
| MetadataParsers.kt | `fmp` | 634 | 16 | 6 | 3 | 0 |
| SungTiming.kt | `fst` | 522 | 16 | 4 | 4 | 0 |
| ServiceApis.kt | `fsa` | 118 | 0 | 19 | 0 | 0 |
| SongNames.kt | `fsn` | 610 | 118 | 91 | 1 | 0 |
| SungReadings.kt | `fsr` | 99 | 2 | 4 | 0 | 0 |
| Choices.kt | `fch` | 15 | 4 | 0 | 0 | 0 |
| ShazamSignature.kt | `fsh` | 178 | 0 | 0 | 0 | 0 |
| All | | 3609 | 175 | 136 | 12 | 2 |

## Commands and results

1. `./gradlew :app:detekt :pitest-changed-lines:test :app:testDebugUnitTest` with `--tests` for BorrowedTimingsTest, ChordSheetsTest, FixCenterTest, JTotalWidthsTest, MetadataParsersTest, PracticeCardsTest, ServiceApisTest, SongNamesEdgesTest, SongNamesSoundTest, SongNamesVersionTest, SungReadingsTest, SungWordsTest, the other users of FakeMicrophone (SongListenerTest, UntimedSingingTest, ListeningTest), and ComposeIdleLimitTest. Result at the merged head aae5e64: exit 0 in 547 s. 1036 tests, 0 failures, 0 errors, 0 skipped (the plugin's ChangedLinesFactoryTest 28 and GeneratedCodeTest 42 among them). The detekt report is empty. Before the merge, at 26169df, the same set without ComposeIdleLimitTest gave 1023 tests and 0 failures.
2. `./gradlew --build-cache --configuration-cache :app:pitestDebug -PmutateLines=FILE -PmutateTests=CLASSES`, with `CROSSTUNE_MAVEN_MIRROR=true`, one file at a time, after `./gradlew --stop`. The lines file holds every line of the source file. All 11 final runs are at 47ecbd1, one after another, with nothing else running. Each run's time is in its file's section. Results are in the table above. A first queue at aae5e64 was stopped after Practice showed 12 timed-out minions in 10 minutes; its results are not used.
3. The measurements for Practice's TIMED_OUT rows:
   1. Before the merge, at cf4b351, in a scratch worktree with `timeoutConstInMillis` 150 000, on 19 lines: 49 KILLED, 0 other (`prt1`).
   2. At 47ecbd1's test change, on the same 19 lines: 48 KILLED, 1 TIMED_OUT (`prt2`). Then, with the `runTest` limit, on line 632: 3 KILLED (`prt3`).
   3. The line 632 mutant applied by hand, `clockEvidenceSaysWhenThePendingSeekIsCancelled` alone: failed after 60.087 s with `UncompletedCoroutinesError` (normal run, 60 s limit).
   4. `./gradlew :app:detekt :app:testDebugUnitTest` for PracticeCardsTest, PracticeTriesTest, PracticeReachTest, PracticeSessionTest and CardTypesTest at 47ecbd1: BUILD SUCCESSFUL, 184 tests, 0 failures. The detekt report is empty.
4. The Chords thread dumps: each mutant applied by hand at 47ecbd1, `./gradlew :app:testDebugUnitTest` with the ten Chords test classes of the final run, `jstack` at 60 s and 90 s, then `git checkout` of Chords.kt. `git status` was clean after all six.
5. Not run, as the brief says: the full `:app:ci`.

## Measured and inferred

1. Measured: every PIT status, count and killing test in this report, from `mutations.xml` of each run. The test results and the detekt result. The thread dump that shows the 188 boundary mutant spinning in `record`. The Practice runs `prt1`, `prt2` and `prt3`, and the 60.087 s `runTest` failure. The six Chords thread dumps.
2. Inferred, by reading the code: that each excluded mutant is equivalent, and that each rewrite keeps behavior (the old edge-case tests pass after it). That the MetadataParsers and SungTiming mutants outside the ledger that time out loop forever: I read the loop, but did not run them. For the six Chords ledger rows this is measured: the thread dumps show the same loop at 60 s and 90 s, or the run ends out of heap.
3. Inferred: that the mutants outside the ledger with NO_COVERAGE are covered by other test classes. I gave PIT a narrowed test list, as a full list ran out of memory in this sandbox (`SETUP.md`, problem 1).

## Head

`mutants/logic` is at `47ecbd1`.

