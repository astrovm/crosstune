# MainViewModel.kt missed mutants: report

Branch `mutants/viewmodel`, head `41bd2cc5`. Ledger: `origin/scratch/mutants-ledger:ledger/MainViewModel.tsv`, for PR #1315.

## Setup problems and fixes

1. Early in the session, before the rule about `.git/`, one step added the line `env.sh` to `.git/info/exclude`. The line is still there. I did not remove it, because that is also an edit under `.git/`. The environment file is now `/opt/crosstune-env.sh`, outside the checkout, and all logs and scratch files are in `/tmp/claude-0/work`. The owner can delete the line.
2. `sdkmanager` prints a deprecation warning ("Android CLI will be used instead"). It still installs `platforms;android-37.2`, `build-tools;37.0.0` and `platform-tools`. No fix was necessary.
3. Two Gradle builds at the same time (a PIT run in the second clone and a test run in the checkout) ran out of memory. PIT part B5 stopped with `PitError` and `EOFException` from its minion. Fix: one Gradle build at a time, `./gradlew --stop` before each PIT run, and B5 ran again as B5b.
4. One background command stops after 2 h. The first verify run (675 lines, 37 classes) reached that limit and gave no results. Fix: PIT runs in parts of less than 1 h each, detached from the shell.
5. My scripts waited for "done" marker files, but two scripts wrote the marker into their log, not into a file. The next scripts waited with no end. Fix: I made the files by hand and made later scripts wait for the log line.
6. Two tests failed once in PIT's clean coverage run, so PIT stopped those parts:
   a. `ListeningTest.wordsAlreadyInTheAppsLanguageSayNothingAndTheirWordsMeanWhatTheDictionarySays` (part B2). Alone it passed 8 runs of 8. Part B2b, at `7de4d45`, passed.
   b. `PracticeCardsTest.nativeSoundBindsTheFullSessionAndStopsOnlyThatSessionInTheSameApp` (part B6). Part B6b, at `7de4d45`, passed.
   c. `UntimedSingingTest.aPlayerLengthMarksTheRecordedFirstPlayComplete` (the first run of final part FINb, at `1021a907`). See the last section for the run after it.
   d. I did not find the cause of these failures, and I did not fix them. They are not in my files. The brief allows no issue, so this report is the only record.
7. The hand mutant of `MainViewModel.kt:5734` that turns `service == MusicService.YOUTUBE` into `!=` does not compile, because Kotlin then loses a smart cast. I used `service == MusicService.YOUTUBE && service != MusicService.YOUTUBE`, which acts the same for a YouTube destination, and checked that the test fails on its assertion.

## Row count

8. The ledger has 281 rows, numbered 0 to 280. The brief says 280. Row 280 is the last row: `followSavedLines`, removed call to `setUiState`, with the line field `5111,5112,...,5150` (40 line numbers in one field). So the file has 281 rows, not 280.
9. Counts by outcome (each row once):
   a. Caught already by a test that was on the branch before (KILLED): 57.
   b. Caught already as TIMED_OUT: 9.
   c. Killed by a new or changed test: 183.
   d. TIMED_OUT before, loop bounded, with a test: 2.
   e. Rewritten away: 5.
   f. Excluded as equivalent: 5.
   g. Gone from the code: 10.
   h. Not done: 10.
   i. Total: 281.

## How rows are paired with mutants

10. `pair.py` pairs a row with a mutant of the current code by class, method, descriptor, mutator and description, then the nearest instruction index, then the nearest line. Each mutant pairs with one row at most.
11. Rows 175 to 213 are now in `Tutoring.kt`. `tutmap.py` pairs them by method, line and description.
12. Six pairs of rows name the same mutant of the current code: 16 and 17, 24 and 25, 46 and 47, 51 and 52, 66 and 67, 69 and 70. Each such row takes its twin's result.
13. These rows are paired by hand, because their method changed its descriptor or class:
   a. Rows 48, 49 (`lookedUp`, negated conditional): the saved-links filter moved to `onResolved`, line 1899. The worst status of its conditionals is used.
   b. Rows 84 to 86 (`followPlayer$1$2.emit(Pair)`): the flow is now a `Triple`. Row 84 is lines 2387 and 2388, rows 85 and 86 are line 2392, with the worst status of their conditionals.
   c. Row 92 (`playerSkip`, `setUiState`): line 2513.
   d. Row 239 (`openRecent`, `setUiState`): the ledger lines point at line 5701 (`handlingIncomingLink`), the index points at line 5698 (`fromAnotherApp`). The worse of the two is used.
   e. Row 275 (`loadTrackCovers` in a lambda): now `showHistoryEntry$2`, line 5676.
   f. Row 280 (`followSavedLines`, `setUiState`): now the lambda `followSavedLines$1`, line 5102.
   g. Rows 255, 256 (`fetchKeptOffline$1`): the loop moved to `OfflineKeeping$fetchKept$2`, lines 132 (`fetchAgain = false`) and 135 (`while (fetchAgain)`).
   h. Row 190 (`explainSong`, `Job::cancel`): now `Tutoring.kt:123`. The head makes no such mutant, because it is excluded.
   i. Rows 37, 38 (`watchPlayingNow$2`, null return): both are the excluded mutant (see below).
14. Rows 88 to 90 are three `Job::cancel` calls in `closePlayer`. Before `675f20b` the method had four. The fourth, `peekJob?.cancel()`, survived and was removed in `675f20b` (see the main code changes). The three left are paired with the three rows.

## Rows caught already, with the PIT evidence

Each row below was KILLED or TIMED_OUT by a test that was on the branch before my work. The final PIT parts are named in the last section.

15. Row 0: `MainActivityTest.choosingTheAppAlreadyPlayingTheSongBringsItForwardAndClosesThePicker`: KILLED at MainViewModel.kt:74, index 5.
16. Row 7: `ListeningTest.linesKeptPractisedWhileTheyreReadAgainAsTheAppStartsArePractisedAndReadAgain`: KILLED at MainViewModel.kt:549, index 29.
17. Row 12: `MainActivityTest.retryKeepsTheDestinationPickedInTheShareSheetInsteadOfTheDefault`: KILLED at MainViewModel.kt:642, index 5.
18. Row 13: `MainViewModelTest.clearingTheScreenReleasesItsPracticePlayer`: KILLED at MainViewModel.kt:654, index 36.
19. Row 14: `MainActivityTest.oneTapSetupIsOfferedWhileShizukuRuns`: KILLED at MainViewModel.kt:688, index 214.
20. Row 19: `MainViewModelTest.aDescriptionIsThreeWordsOrMore`: KILLED at MainViewModel.kt:779, index 237.
21. Row 20: `MainViewModelTest.searchingForSongsByDescriptionShowsThatAnAnswerIsPending`: KILLED at MainViewModel.kt:792, index 693.
22. Row 28: `LicensesTest.turningDuringAnOuterSettingsExitReleasesTheLicensesCache`: KILLED at MainViewModel.kt:897, index 128.
23. Row 45: `MainActivityTest.aCopiedMusicVideoShowsItsLookupUnderWay`: KILLED at MainViewModel.kt:1840, index 297.
24. Row 58: `MainActivityTest.theTopRowsShareEntrySharesTheConvertedLinkWithoutCrosstune`: KILLED at MainViewModel.kt:1978, index 227.
25. Row 64: `MainViewModelTest.aSongOfAListOpenedInQobuzsAppIsWatchedOnlyWhenOpenedByItsNumber`: KILLED at MainViewModel.kt:2114, index 762.
26. Row 72: `MainViewModelTest.openingAgainCancelsTheOpenAlreadyWaitingOnTheApp`: KILLED at MainViewModel.kt:2137, index 201.
27. Row 73: `MainViewModelTest.openingAgainCancelsTheOpenAlreadyWaitingOnTheApp`: KILLED at MainViewModel.kt:2137, index 205.
28. Row 84: `MainViewModelTest.anotherSessionOfTheSameAppSayingTheSameStationIsTakenUpOnItsOwnSession`: KILLED at MainViewModel.kt:2387, index 23.
29. Rows 85, 86: `MainViewModelTest.anotherSessionOfTheSameAppSayingTheSameStationIsTakenUpOnItsOwnSession`: KILLED at MainViewModel.kt:2392, index 71.
30. Row 88: `MainViewModelTest.theSongPlayingOnceThePlayerIsClosedDuringTheAdBringsNothingBack`: KILLED at MainViewModel.kt:2451, index 25.
31. Row 95: `MainViewModelTest.aSkipASeekOrASongUpNextPlayedFromThePlayerDropsTheSongHeard`: KILLED at MainViewModel.kt:2549, index 21.
32. Row 96: `MainViewModelTest.aStaleQueueActionCannotControlAReadOnlyStationPlayer`: KILLED at MainViewModel.kt:2549, index 31.
33. Row 98: `MainViewModelTest.aStationKeepsTheBarsButtonsAndItsPlayerWithNothingThatTakesItForASong`: KILLED at MainViewModel.kt:2574, index 28.
34. Row 106: `MainViewModelTest.openingAgainCancelsTheOpenAlreadyWaitingOnTheApp`: KILLED at MainViewModel.kt:2638, index 636.
35. Row 107: `SingingTest.wordsPutInTimeByHandArentTimedAnewByCopiesFoundWhenLookedUpAgain`: KILLED at MainViewModel.kt:2701, index 6.
36. Row 111: `MainViewModelTest.aLateLyricsAnswerCannotReplaceTheNextSongsWords`: KILLED at MainViewModel.kt:2892, index 138.
37. Row 112: `MainViewModelTest.theNextSongHeardIsFollowedOnlyOnceItsWordsAreFound`: KILLED at MainViewModel.kt:2894, index 151.
38. Row 136: `SingingTest.linesHeardInAWhilesFirstSecondsArePutInTimeBeforeTheRestIsIn`: KILLED at MainViewModel.kt:3820, index 10.
39. Row 137: `SingingTest.aFarWhilesFirstSecondsAloneArentReportedWhenTheAppStops`: KILLED at MainViewModel.kt:3820, index 18.
40. Row 146: `ListeningTest.aMusicAppsLeadTakesTheRecordingsSpeedOffItsClockOnlyOnce`: KILLED at MainViewModel.kt:4139, index 35.
41. Row 147: `UntimedSingingTest.theLengthTheAppSaysGoesFirst`: KILLED at MainViewModel.kt:4150, index 184.
42. Row 153: `MainViewModelTest.closingWordsStopsTheirAppFollowerBeforeItCanSetTheClockAgain`: KILLED at MainViewModel.kt:4305, index 252.
43. Row 154: `MainActivityTest.openingTheWordsShowsWhenAndroidAllowsTheMicrophone`: KILLED at MainViewModel.kt:4319, index 131.
44. Row 156: `ListeningTest.theVisualsCanBeDarkenedOrSkippedAndTheBarMakesWayAfterAWhile`: KILLED at MainViewModel.kt:4386, index 67.
45. Row 157: `ListeningTest.theVisualsCanBeDarkenedOrSkippedAndTheBarMakesWayAfterAWhile`: KILLED at MainViewModel.kt:4386, index 132.
46. Row 158: `FixCenterTest.closedForGoodCrosstuneLetsTheGuideGo`: KILLED at MainViewModel.kt:4430, index 181.
47. Row 164: `MainViewModelTest.aLateLyricsAnswerCannotReopenClosedWords`: KILLED at MainViewModel.kt:4942, index 53.
48. Row 167: `MainViewModelTest.aLineTimedAgainKeepsItsIntroOnlyWithNoAppPlayingIt`: KILLED at MainViewModel.kt:5084, index 310.
49. Row 168: `ListeningTest.linesKeptFollowTheSongsWordsWhenTheyChangeAndAreTranslatedAsTheyAreNow`: KILLED at MainViewModel.kt:5093, index 534.
50. Row 195: `MainViewModelTest.switchingModelsStopsTheOldExplanationsAndTranslatesAgain`: KILLED at Tutoring.kt:138, index 18.
51. Row 213: `MainViewModelTest.whatAnOlderAnswerWroteLastNeverLandsOnTheNextQuestionAboutALine`: KILLED at Tutoring.kt:241, index 74.
52. Row 229: `MainViewModelTest.closingLyricsStopsTheChordsReadingsAndTranslationForThoseWords`: KILLED at MainViewModel.kt:5471, index 154.
53. Row 233: `MainViewModelTest.switchingModelsStopsTheOldExplanationsAndTranslatesAgain`: KILLED at MainViewModel.kt:5557, index 10.
54. Row 239: `MainActivityTest.backFromASongTheWidgetShowedLeavesForTheHomeScreen`: KILLED at MainViewModel.kt:5698, index 333.
55. Row 252: `MainActivityTest.customDestinationsCanBeAddedUsedAndRemoved`: KILLED at MainViewModel.kt:5920, index 42.
56. Row 257: `MainActivityTest.firstLaunchOpensOnTheMainScreenAskingWhatAndroidHasToAllow`: KILLED at MainViewModel.kt:5991, index 128.
57. Row 260: `UnsungTest.aPhonePlayerWaitsForSingingBeforeItPreviewsMarkedWords`: KILLED at MainViewModel.kt:1706, index 44.
58. Row 261: `ListeningTest.aLineKeptWithNothingPutRightFollowsItsWordsWhenTheyChange`: KILLED at MainViewModel.kt:5070, index 522.
59. Row 263: `ListeningTest.aJapaneseSongsNameDoesntGoToUtaTenWithItsWordsShownAsWritten`: KILLED at MainViewModel.kt:5316, index 20.
60. Row 264: `ListeningTest.wordsAreTranslatedIntoTheAppsLanguageAsItIsNow`: KILLED at MainViewModel.kt:5357, index 1204.
61. Row 265: `ListeningTest.wordsOpenedAgainShowAtOnceAsTheyWereLeft`: KILLED at MainViewModel.kt:5356, index 1125.
62. Row 266: `ListeningTest.signedInWithChatGptTheSongIsTranslatedWholeLinesExplainedAndWordsLookedUpInThem`: KILLED at MainViewModel.kt:5356, index 1042.
63. Row 267: `ListeningTest.signedInWithChatGptTheSongIsTranslatedWholeLinesExplainedAndWordsLookedUpInThem`: KILLED at MainViewModel.kt:5356, index 1037.
64. Row 268: `ListeningTest.signedInWithChatGptTheSongIsTranslatedWholeLinesExplainedAndWordsLookedUpInThem`: KILLED at MainViewModel.kt:5356, index 1033.
65. Row 269: `ListeningTest.wordsOpenedAgainShowAtOnceAsTheyWereLeft`: KILLED at MainViewModel.kt:5358, index 1429.
66. Row 271: `MainActivityTest.theWidgetsPlayOnAPlaylistWithoutSongsSearchesItsNameWhenSetTo`: KILLED at MainViewModel.kt:5743, index 357.
67. Row 273: `MainActivityTest.aCopiedMusicVideoShowsItsLookupUnderWay`: KILLED at MainViewModel.kt:1823, index 7.
68. Row 274: `SingingTest.farHearingWithASureClockKeepsItsReportUntilTheLyricsReopen`: KILLED at MainViewModel.kt:4657, index 47.
69. Row 276: `MainActivityTest.aSongsWordsLookedUpAsItShowsAreTheOnesOpened`: KILLED at MainViewModel.kt:2923, index 275.
70. Row 279: `SingingTest.pickedUpPartwayLinesMovedByOneWrongWhileDontGoBackByOneHeardJustFarEnoughFromWhereTheyreKept`: KILLED at MainViewModel.kt:3883, index 53.
71. Row 40: TIMED_OUT at MainViewModel.kt:1511, index 66.
72. Row 41: TIMED_OUT at MainViewModel.kt:1553, index 354.
73. Row 42: TIMED_OUT at MainViewModel.kt:1553, index 362.
74. Row 123: TIMED_OUT at MainViewModel.kt:3142, index 19.
75. Row 124: TIMED_OUT at MainViewModel.kt:3142, index 23.
76. Row 125: TIMED_OUT at MainViewModel.kt:3142, index 27.
77. Row 126: TIMED_OUT at MainViewModel.kt:3194, index 475.
78. Row 255: TIMED_OUT at OfflineKeeping.kt:132, index 19.
79. Row 256: TIMED_OUT at OfflineKeeping.kt:135, index 63.

## Rows killed by new tests

Each test was run with its mutant applied by hand (a `sed` edit of the line) and failed on its assertion, and it passed on clean code. Test classes are in `app/src/test/java/com/astrovm/crosstune/`. The commit is the first commit that added or changed the test.

80. Rows 1, 2: `MainActivityTest.thePlayerKeepsTheSongsLinkToolsInAMenuItsAppIconOpensItsAppAndSwipesMoveBetweenLayers` (`a7e9fc04`): KILLED at MainViewModel.kt:74, index 5.
81. Row 5: `MainViewModelTest.theWordsOfTwentySongsAreKeptTheOldestOneIncluded` (`a7e9fc04`): KILLED at MainViewModel.kt:242, index 10.
82. Row 6: `MainViewModelTest.settingUpInOneTapWaitsForAndroidToLetItFollowMusicAppsButNotForever` (`a7e9fc04`): KILLED at MainViewModel.kt:481, index 197.
83. Row 8: `MainViewModelTest.signingOutWhileTheBrowserIsOpenStopsWaitingForIt` (`a7e9fc04`): KILLED at MainViewModel.kt:630, index 21.
84. Rows 9 to 11: `MainActivityTest.retryPlaysAnIncomingLinkButDoesNotStartATypedLink` (`a7e9fc04`): KILLED at MainViewModel.kt:642, index 5.
85. Row 15: `MainViewModelTest.aDefaultChangedWhileAwayFindsTheShownSongWhereItNowGoes` (`a7e9fc04`): KILLED at MainViewModel.kt:689, index 224.
86. Rows 16, 17: `MainViewModelTest.wordsTypedOverALinkFromAnotherAppAreNoLongerThatLink` (`7397e766`): KILLED at MainViewModel.kt:740, index 128.
87. Row 18: `MainViewModelTest.aSongSearchStopsTheLookupItReplaces` (`a7e9fc04`): KILLED at MainViewModel.kt:762, index 53.
88. Row 21: `MainViewModelTest.aDescriptionIsAlsoAskedOfChatGptAndItsSongsLeadAsAPlaylist` (`fe1f75a1`): KILLED at MainViewModel.kt:790, index 494.
89. Row 22: `MainViewModelTest.aDescriptionIsAlsoAskedOfChatGptAndItsSongsLeadAsAPlaylist` (`fe1f75a1`): KILLED at MainViewModel.kt:794, index 919.
90. Row 23: `MainViewModelTest.aDescriptionIsAlsoAskedOfChatGptAndItsSongsLeadAsAPlaylist` (`fe1f75a1`): KILLED at MainViewModel.kt:794, index 926.
91. Rows 24, 25: `MainViewModelTest.songsLikeOneAreFoundInTheCatalogueAndSayWhenNoneAre` (`a7e9fc04`): KILLED at MainViewModel.kt:828, index 162.
92. Row 27: `MainViewModelTest.theNameOfASongInRecentByItsLinkIsNotTakenForThatSong` (`a7e9fc04`): KILLED at MainViewModel.kt:891, index 18.
93. Row 29: `MainViewModelTest.aSongFromAnotherAppStillGoesBackThereOnceItsPlayerClosesOnItsCard` (`61d1c728`): KILLED at MainViewModel.kt:915, index 141.
94. Row 30: `MainViewModelTest.wordsThatNameNothingStopTheLookupTheyReplace` (`a7e9fc04`): KILLED at MainViewModel.kt:953, index 8.
95. Row 31: `MainViewModelTest.aSongPastedAsNowPlayingSharesItFillsInItsNameRatherThanItsSearch` (`e5752ba3`): KILLED at MainViewModel.kt:981, index 55.
96. Row 32: `MainViewModelTest.aLinkPastedWithWordsAroundItFillsInTheLinkAloneAndWordsWithNoLinkFillInAsTheyAre` (`556cb15d`): KILLED at MainViewModel.kt:981, index 63.
97. Row 33: `MainViewModelTest.aLinkPastedWithWordsAroundItFillsInTheLinkAloneAndWordsWithNoLinkFillInAsTheyAre` (`556cb15d`): KILLED at MainViewModel.kt:981, index 193.
98. Row 34: `MainViewModelTest.aSongPastedByNameAfterALinkFromAnotherAppIsNoLongerThatLink` (`a7e9fc04`): KILLED at MainViewModel.kt:984, index 325.
99. Row 35: `MainViewModelTest.aListenThatHearsNothingLeavesWhereTheSongBeforeWasHeardOutOfTheWordsPutInTimeByHand` (`a7e9fc04`): KILLED at MainViewModel.kt:1057, index 127.
100. Row 36: `MainViewModelTest.aSongIsOfferedAsSoonAsItsAppNamesItBeforeItSaysHowItPlays` (`a7e9fc04`): KILLED at MainViewModel.kt:1160, index 37.
101. Row 39: `ListeningTest.radioGardenLogsAnUnverifiedTitleAsForgottenWhenItsPlaybackGoesAway` (`f1927884`): KILLED at MainViewModel.kt:1452, index 7.
102. Row 44: `MainActivityTest.aCopiedYouTubeVideoIsOnlyLookedUpOnceYouTubeMusicSaysItsMusic` (`a7e9fc04`): KILLED at MainViewModel.kt:1837, index 155.
103. Rows 46, 47: `MainActivityTest.aYouTubeVideoThatIsntMusicOpensInYouTubeAsUsual` (`a7e9fc04`): KILLED at MainViewModel.kt:1843, index 320.
104. Rows 48, 49: `MainViewModelTest.openingTheOriginalClosesTheAppsOfferedForTheLink` (`3fb5737d`): KILLED at MainViewModel.kt:1899, index 5.
105. Rows 51, 52: `MainViewModelTest.aPlaylistsSongsShowTheirCoversAsFoundKeepThemInRecentWhenLeftPartwayAndFindTheRestWhenOpenedAgain` (`0398b106`): KILLED at MainViewModel.kt:1944, index 171.
106. Row 53: `MainViewModelTest.aSongOfAListStillLookedUpIsDroppedForTheWholeListOrAnotherApp` (`ba010e3d`): KILLED at MainViewModel.kt:1960, index 4.
107. Row 54: `MainViewModelTest.choosingAnotherAppStopsTheOpenAlreadyWaitingOnTheApp` (`ba010e3d`): KILLED at MainViewModel.kt:1962, index 24.
108. Row 55: `MainViewModelTest.choosingAnotherAppStopsTheOpenAlreadyWaitingOnTheApp` (`ba010e3d`): KILLED at MainViewModel.kt:1962, index 28.
109. Row 59: `MainViewModelTest.aListWhoseAppPlaysNothingIsNotPlayedOn` (`fe1f75a1`): KILLED at MainViewModel.kt:2025, index 69.
110. Row 60: `MainViewModelTest.aSongOfAListStillLookedUpIsDroppedForTheWholeListOrAnotherApp` (`ba010e3d`): KILLED at MainViewModel.kt:2028, index 102.
111. Row 61: `MainViewModelTest.aSongOfAListStillLookedUpIsDroppedForTheWholeListOrAnotherApp` (`ba010e3d`): KILLED at MainViewModel.kt:2057, index 21.
112. Row 62: `MainViewModelTest.aSongOfAListStillLookedUpNeverOpensOnceAnotherIsTapped` (`ba010e3d`): KILLED at MainViewModel.kt:2094, index 14.
113. Row 63: `MainViewModelTest.aSongOfAListStillLookedUpNeverOpensOnceAnotherIsTapped` (`ba010e3d`): KILLED at MainViewModel.kt:2107, index 412.
114. Row 65: `MainViewModelTest.aSongOfAListStillLookedUpNeverOpensOnceAnotherIsTapped` (`ba010e3d`): KILLED at MainViewModel.kt:2111, index 610.
115. Rows 66, 67: `MainViewModelTest.aSongOfAListStillLookedUpNeverOpensOnceAnotherIsTapped` (`ba010e3d`): KILLED at MainViewModel.kt:2111, index 736.
116. Row 68: `MainViewModelTest.aSongOpenedOrPlayedWithNoAppPickedMakesItsAppTheOneLinksGoTo` (`ba010e3d`): KILLED at MainViewModel.kt:2129, index 29.
117. Rows 69, 70: `MainViewModelTest.aSongOpenedOrPlayedWithNoAppPickedMakesItsAppTheOneLinksGoTo` (`ba010e3d`): KILLED at MainViewModel.kt:2133, index 195.
118. Row 71: `MainViewModelTest.aSongOpenedOrPlayedWithNoAppPickedMakesItsAppTheOneLinksGoTo` (`ba010e3d`): KILLED at MainViewModel.kt:2135, index 50.
119. Row 74: `MainViewModelTest.aSongOpenedOrPlayedWithNoAppPickedMakesItsAppTheOneLinksGoTo` (`ba010e3d`): KILLED at MainViewModel.kt:2149, index 42.
120. Row 75: `MainViewModelTest.onATvTheOneTapThatAllowsTheWordsOverTheAppGoesOnToPlay` (`ba010e3d`): KILLED at MainViewModel.kt:2154, index 5.
121. Row 76: `MainViewModelTest.playingAgainDoesNotBringBackAnAppThatStopsAsItsOpenedAgain` (`69dc3e5d`): KILLED at MainViewModel.kt:2198, index 54.
122. Row 77: `MainViewModelTest.anotherBuildOfTheAppPlayingTheSongIsNotTakenForTheAppItWasOpenedIn` (`812f9333`): KILLED at MainViewModel.kt:2288, index 13.
123. Row 79: `MainViewModelTest.whatAnotherBuildOfTheAppPlaysIsNotTakenForTheSongTheAskedAppWasOn` (`ba010e3d`): KILLED at MainViewModel.kt:2328, index 13.
124. Row 80: `MainViewModelTest.withoutItsOwnAppWhatTheTvAppPlaysIsTheSongTheAskedAppWasOn` (`812f9333`): KILLED at MainViewModel.kt:2328, index 13.
125. Row 81: `MainViewModelTest.wordsReadFromDiskWhileThePlayerLooksThemUpStayOverWhatTheLookupFindsLater` (`b6df9477`): KILLED at MainViewModel.kt:2345, index 10.
126. Row 82: `MainViewModelTest.wordsWithNoTimesShowTheirFirstLineUnderThePlayer` (`fe1f75a1`): KILLED at MainViewModel.kt:2367, index 78.
127. Row 83: `MainViewModelTest.wordsWithNoTimesShowTheirFirstLineUnderThePlayer` (`fe1f75a1`): KILLED at MainViewModel.kt:2367, index 130.
128. Row 87: `MainViewModelTest.theSameSessionSayingTheSameStationAgainKeepsItsPlayerOnIt` (`fe1f75a1`): KILLED at MainViewModel.kt:2433, index 101.
129. Row 89: `MainViewModelTest.closingThePlayerDoesNotBringBackAnAppThatStopsOnceLeft` (`69dc3e5d`): KILLED at MainViewModel.kt:2450, index 10.
130. Row 90: `MainViewModelTest.aClosedPlayerNoLongerFollowsItsSongSoTheNextOneKeepsItsLink` (`69dc3e5d`): KILLED at MainViewModel.kt:2452, index 40.
131. Row 91: `MainViewModelTest.thePlayersAppOpensInFrontFromTheAppItFollowsOrElseTheOneItWasOpenedWith` (`f1927884`): KILLED at MainViewModel.kt:2461, index 21.
132. Rows 92, 93: `MainViewModelTest.aSongMovedOnToFromThePlayerShowsThereEvenIfItsTheOneTheAppWasOnWhenAsked` (`ba010e3d`): KILLED at MainViewModel.kt:2513, index 181.
133. Row 94: `MainViewModelTest.aSongMovedOnToFromThePlayerShowsThereEvenIfItsTheOneTheAppWasOnWhenAsked` (`ba010e3d`): KILLED at MainViewModel.kt:2542, index 180.
134. Row 97: `MainViewModelTest.aSongMovedOnToFromThePlayerShowsThereEvenIfItsTheOneTheAppWasOnWhenAsked` (`ba010e3d`): KILLED at MainViewModel.kt:2551, index 272.
135. Row 99: `MainViewModelTest.aSongFromAnotherAppStillGoesBackThereOnceItsPlayerClosesOnItsCard` (`61d1c728`): KILLED at MainViewModel.kt:2576, index 59.
136. Row 100: `MainViewModelTest.openingTheSongPlayingNowShowsItsCardAndItsPlayerOnce` (`61d1c728`): KILLED at MainViewModel.kt:2574, index 41.
137. Row 101: `MainViewModelTest.aSongFromAnotherAppStillGoesBackThereOnceItsPlayerClosesOnItsCard` (`61d1c728`): KILLED at MainViewModel.kt:2576, index 77.
138. Row 102: `MainViewModelTest.aSongFromAnotherAppStillGoesBackThereOnceItsPlayerClosesOnItsCard` (`61d1c728`): KILLED at MainViewModel.kt:2576, index 90.
139. Row 103: `MainViewModelTest.aSongMovedOnToFromThePlayerShowsThereEvenIfItsTheOneTheAppWasOnWhenAsked` (`ba010e3d`): KILLED at MainViewModel.kt:2576, index 97.
140. Row 108: `MainViewModelTest.theWordsOfWhatsPlayingStopAListenByHandForTheSongOnTheBar` (`b1d5c91b`): KILLED at MainViewModel.kt:2889, index 96.
141. Row 110: `MainViewModelTest.wordsLeftForTheNextSongTheAppPlaysAreKeptLikeWordsClosed` (`f1927884`): KILLED at MainViewModel.kt:2891, index 128.
142. Row 113: `MainViewModelTest.keptWordsTimedForAnotherReleaseThanTheOneOpenedAreStillOfferedToPutInTimeByHand` (`7397e766`): KILLED at MainViewModel.kt:2918, index 58.
143. Row 115: `MainViewModelTest.keptWordsTimedForAnotherReleaseThanTheOneOpenedAreStillOfferedToPutInTimeByHand` (`7397e766`): KILLED at MainViewModel.kt:3061, index 569.
144. Row 116: `MainViewModelTest.aLineKeptFromOtherWordsMovesToItsLineInTheKeptWordsOpenedAgain` (`f1927884`): KILLED at MainViewModel.kt:3062, index 574.
145. Row 117: `MainViewModelTest.aLineKeptBeforeItCouldBeTimedIsTimedByKeptWordsOpenedInTheNextSession` (`c2b89519`): KILLED at MainViewModel.kt:3063, index 582.
146. Row 118: `MainViewModelTest.keptWordsOpenedAgainAreTranslatedWhenTranslationWasTurnedOnSince` (`f1927884`): KILLED at MainViewModel.kt:3065, index 586.
147. Row 119: `MainViewModelTest.keptWordsOpenedAgainLookUpChordsTurnedOnSince` (`c2b89519`): KILLED at MainViewModel.kt:3068, index 601.
148. Row 120: `SingingTest.aLineKeptFromOtherWordsMovesToWhereItsSungOnceCopiesTimeTheWordsAnew` (`7397e766`): KILLED at MainViewModel.kt:3099, index 444.
149. Row 121: `ListeningTest.anotherReleaseLinedUpByEarAgainBackInSightIsNotOfferedToPutInTimeByHandMeanwhile` (`7397e766`): KILLED at MainViewModel.kt:3135, index 164.
150. Row 122: `ListeningTest.anotherReleaseLinedUpByEarAgainBackInSightIsNotOfferedToPutInTimeByHandMeanwhile` (`7397e766`): KILLED at MainViewModel.kt:3135, index 299.
151. Row 127: `ListeningTest.hearingNothingAgainRestsTheMicrophoneTwiceAsLongEachTime` (`f1927884`): KILLED at MainViewModel.kt:3194, index 476.
152. Row 128: `ListeningTest.hearingNothingAgainRestsTheMicrophoneTwiceAsLongEachTime` (`f1927884`): KILLED at MainViewModel.kt:3195, index 481.
153. Row 132: `ListeningTest.aHearingUpToTwoSecondsOffChangesNothingAndOneFurtherOffOnlyOnceTheNextAgrees` (`f1927884`): KILLED at MainViewModel.kt:3420, index 46.
154. Row 133: `ListeningTest.aHearingUpToTwoSecondsOffChangesNothingAndOneFurtherOffOnlyOnceTheNextAgrees` (`f1927884`): KILLED at MainViewModel.kt:3420, index 52.
155. Row 134: `ListeningTest.aHearingUpToTwoSecondsOffChangesNothingAndOneFurtherOffOnlyOnceTheNextAgrees` (`f1927884`): KILLED at MainViewModel.kt:3422, index 94.
156. Row 141: `SingingTest.aStartSaidJustFarEnoughInIsStillSure` (`e83c9d17`): KILLED at MainViewModel.kt:4040, index 28.
157. Row 142: `SingingTest.aStartSaidJustLateEnoughIsStillSure` (`e83c9d17`): KILLED at MainViewModel.kt:4040, index 35.
158. Row 143: `SingingTest.aClockSaidJustCloseEnoughToWhereItPlayedOnToHasntJumped` (`e83c9d17`): KILLED at MainViewModel.kt:4052, index 115.
159. Row 144: `ListeningTest.aHearingAMinuteOldStillGuessesHowFarTheVideoIsAhead` (`e83c9d17`): KILLED at MainViewModel.kt:4093, index 66.
160. Row 145: `ListeningTest.aPausedVideoOfASongHeardGoesByWhereItWasHeardTillItsLinedUp` (`7de4d45d`): KILLED at MainViewModel.kt:4119, index 82.
161. Row 149: `MainViewModelTest.aRepeatedLineGoesBackRightAtItsEndOnceTheAppHadASecondToMove` (`0398b106`): KILLED at MainViewModel.kt:4183, index 98.
162. Row 150: `ListeningTest.aLeadKeptAsFarAheadAsAVideoOfTheseWordsCouldBeIsKeptTo` (`e83c9d17`): KILLED at MainViewModel.kt:4197, index 410.
163. Row 151: `ListeningTest.aLeadKeptAsFarBehindAsAVideoOfTheseWordsCouldBeIsKeptTo` (`e83c9d17`): KILLED at MainViewModel.kt:4197, index 414.
164. Row 152: `MainViewModelTest.theWordsSkipOnlyTheWayTheAppLetsThem` (`fe022907`): KILLED at MainViewModel.kt:4279, index 16.
165. Row 155: `MainViewModelTest.theVisualsShadeShowsAtEachStepOfTheSliderAndIsKeptOnceItsLetGo` (`f1927884`): KILLED at MainViewModel.kt:4381, index 4.
166. Row 159: `ListeningTest.aGapAsFarAsOneCanBeIsStillLearntByHand` (`e83c9d17`): KILLED at MainViewModel.kt:4814, index 151.
167. Row 160: `ListeningTest.aWordLookedUpInTheRomajiClosesOnceTheyreWrittenInJapanese` (`f1927884`): KILLED at MainViewModel.kt:4874, index 90.
168. Row 161: `ListeningTest.japaneseWrittenFromRomajiIsReadAndHasItsChordsLookedUpAgain` (`f1927884`): KILLED at MainViewModel.kt:4882, index 308.
169. Row 162: `ListeningTest.japaneseWrittenFromRomajiIsReadAndHasItsChordsLookedUpAgain` (`f1927884`): KILLED at MainViewModel.kt:4883, index 313.
170. Row 163: `MainViewModelTest.theWordsOfWhatsPlayingStopAListenByHandForTheSongOnTheBar` (`b1d5c91b`): KILLED at MainViewModel.kt:4928, index 50.
171. Row 165: `MainViewModelTest.closedWordsSkipNeitherWayTillTheAppLetsThemAgain` (`e1903e5f`): KILLED at MainViewModel.kt:4947, index 216.
172. Row 166: `MainViewModelTest.replacingOrClosingAWordCancelsItsRequestEvenWhenTheOldAnswerIsOnItsWay` (`f1927884`): KILLED at MainViewModel.kt:4948, index 220.
173. Row 169: `MainViewModelTest.practiceOverTheWordsOfASongPlayingGoesBackToItInItsAppAndStopsRepeatingALine` (`e1903e5f`): KILLED at MainViewModel.kt:5180, index 4.
174. Row 170: `MainViewModelTest.practiceOverTheWordsOfASongPlayingGoesBackToItInItsAppAndStopsRepeatingALine` (`e1903e5f`): KILLED at MainViewModel.kt:5182, index 24.
175. Row 171: `MainViewModelTest.practiceOverTheWordsOfASongPlayingGoesBackToItInItsAppAndStopsRepeatingALine` (`e1903e5f`): KILLED at MainViewModel.kt:5182, index 27.
176. Row 172: `MainViewModelTest.practiceOverTheWordsOfASongPlayingGoesBackToItInItsAppAndStopsRepeatingALine` (`e1903e5f`): KILLED at MainViewModel.kt:5182, index 36.
177. Row 173: `MainViewModelTest.practiceOverTheWordsOfASongPlayingGoesBackToItInItsAppAndStopsRepeatingALine` (`e1903e5f`): KILLED at MainViewModel.kt:5183, index 109.
178. Row 174: `MainViewModelTest.practiceOverTheWordsOfASongPlayingGoesBackToItInItsAppAndStopsRepeatingALine` (`e1903e5f`): KILLED at MainViewModel.kt:5183, index 57.
179. Row 175: `MainViewModelTest.sentencesStillOnTheirWayStopOnceAnotherWordIsLookedUpOrTheWordIsClosed` (`82369238`): KILLED at Tutoring.kt:41, index 49.
180. Row 176: `MainViewModelTest.sentencesStillOnTheirWayStopOnceAnotherWordIsLookedUpOrTheWordIsClosed` (`82369238`): KILLED at Tutoring.kt:60, index 25.
181. Row 177: `MainViewModelTest.replacingOrClosingAWordCancelsItsRequestEvenWhenTheOldAnswerIsOnItsWay` (`f1927884`): KILLED at Tutoring.kt:61, index 198.
182. Row 178: `MainViewModelTest.askingAgainStopsTheAnswerStillOnItsWayAndShowsWhatsAskedAtOnce` (`c05dc074`): KILLED at Tutoring.kt:72, index 52.
183. Row 179: `MainViewModelTest.aLineQuestionUsesOnlyFinishedAnswersAndTheExplanationOfThatLine` (`90a4659c`): KILLED at Tutoring.kt:73, index 71.
184. Rows 180 to 183: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at Tutoring.kt:77, index 8.
185. Row 184: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at Tutoring.kt:77, index 60.
186. Row 185: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at Tutoring.kt:82, index 224.
187. Rows 186 to 188: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at Tutoring.kt:102, index 10.
188. Row 189: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at Tutoring.kt:102, index 42.
189. Rows 191 to 193: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at Tutoring.kt:127, index 8.
190. Row 194: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at Tutoring.kt:127, index 36.
191. Row 196: `MainViewModelTest.aLineQuestionUsesOnlyFinishedAnswersAndTheExplanationOfThatLine` (`90a4659c`): KILLED at Tutoring.kt:151, index 48.
192. Row 197: `MainViewModelTest.whatAnOlderAnswerWroteLastNeverLandsOnTheNextQuestionAboutTheSong` (`f6e1ca88`): KILLED at Tutoring.kt:154, index 194.
193. Row 198: `MainViewModelTest.whatAnOlderAnswerWroteLastNeverLandsOnTheNextQuestionAboutTheSong` (`f6e1ca88`): KILLED at Tutoring.kt:155, index 216.
194. Rows 199 to 201: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at Tutoring.kt:158, index 10.
195. Row 202: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at Tutoring.kt:158, index 41.
196. Row 203: `MainViewModelTest.askingAgainStopsTheAnswerStillOnItsWayAndShowsWhatsAskedAtOnce` (`c05dc074`): KILLED at Tutoring.kt:176, index 104.
197. Rows 204, 205: `MainViewModelTest.linesOfTheWordsAreKeptAndLetGo` (`c05dc074`): KILLED at Tutoring.kt:193, index 194.
198. Row 206: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at Tutoring.kt:203, index 88.
199. Rows 207 to 209: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at Tutoring.kt:206, index 8.
200. Row 210: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at Tutoring.kt:206, index 36.
201. Row 211: `MainViewModelTest.askingAgainStopsTheAnswerStillOnItsWayAndShowsWhatsAskedAtOnce` (`c05dc074`): KILLED at Tutoring.kt:224, index 65.
202. Row 212: `MainViewModelTest.askingAgainStopsTheAnswerStillOnItsWayAndShowsWhatsAskedAtOnce` (`c05dc074`): KILLED at Tutoring.kt:225, index 82.
203. Row 214: `MainViewModelTest.repeatingAnotherLineStopsRepeatingTheOneBefore` (`f1927884`): KILLED at MainViewModel.kt:5257, index 131.
204. Row 215: `MainViewModelTest.aRepeatedLineGoesBackRightAtItsEndOnceTheAppHadASecondToMove` (`0398b106`): KILLED at MainViewModel.kt:5267, index 81.
205. Row 216: `MainViewModelTest.aRepeatedLineGoesBackRightAtItsEndOnceTheAppHadASecondToMove` (`0398b106`): KILLED at MainViewModel.kt:5267, index 94.
206. Row 217: `ListeningTest.readingsMadeBeforeUniDicCameAreReadWithItWhenTheWordsShowAgain` (`f1927884`): KILLED at MainViewModel.kt:5299, index 68.
207. Row 218: `ListeningTest.wordsWaitForUniDicOnThePhoneToBeReadRatherThanBeingReadWithoutItFirst` (`f1927884`): KILLED at MainViewModel.kt:5300, index 131.
208. Row 219: `MainViewModelTest.aSongWithNoWordsFoundHasNothingTranslatedNotEvenItsName` (`f1927884`): KILLED at MainViewModel.kt:5323, index 248.
209. Row 220: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at MainViewModel.kt:5325, index 179.
210. Row 221: `ListeningTest.songsInALanguageTheUserReadsArentTranslated` (`0398b106`): KILLED at MainViewModel.kt:5331, index 640.
211. Row 222: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at MainViewModel.kt:5340, index 20.
212. Row 223: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at MainViewModel.kt:5340, index 27.
213. Row 224: `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt` (`90a4659c`): KILLED at MainViewModel.kt:5340, index 193.
214. Row 225: `MainViewModelTest.keptWordsOpenedAgainLookUpChordsTurnedOnSince` (`c2b89519`): KILLED at MainViewModel.kt:5442, index 406.
215. Row 226: `MainViewModelTest.chordsSwitchedOffWhileTheyreLookedUpStopBeingLookedUp` (`f1927884`): KILLED at MainViewModel.kt:5469, index 52.
216. Row 227: `MainViewModelTest.chordsSwitchedOffWhileTheyreLookedUpStopBeingLookedUp` (`f1927884`): KILLED at MainViewModel.kt:5469, index 60.
217. Row 228: `MainViewModelTest.chordsSwitchedOffWhileTheyreLookedUpStopBeingLookedUp` (`f1927884`): KILLED at MainViewModel.kt:5471, index 141.
218. Row 230: `MainViewModelTest.japaneseWordsAreReadOnceRomajiIsTurnedOn` (`f1927884`): KILLED at MainViewModel.kt:5507, index 216.
219. Row 231: `MainViewModelTest.japaneseWordsAreReadOnceTheyShowInKana` (`f1927884`): KILLED at MainViewModel.kt:5539, index 221.
220. Row 234: `MainViewModelTest.aWordLookedUpClosesWhenTheLanguageTranslatedIntoChanges` (`f1927884`): KILLED at MainViewModel.kt:5579, index 221.
221. Row 235: `MainViewModelTest.aSongOfAListStillLookedUpIsDroppedForTheWholeListOrAnotherApp` (`ba010e3d`): KILLED at MainViewModel.kt:5629, index 31.
222. Row 236: `MainViewModelTest.openingTheOriginalClosesTheAppsOfferedForTheLink` (`3fb5737d`): KILLED at MainViewModel.kt:5631, index 164.
223. Row 238: `MainViewModelTest.aSongOpenedFromItsShortcutInRecentLeavesSettings` (`3fb5737d`): KILLED at MainViewModel.kt:5694, index 194.
224. Row 240: `MainViewModelTest.aVideoFromTheWidgetGoingStraightToItsAppOpensAsItselfThereAndStopsTheOpenAlreadyWaiting` (`3939592f`): KILLED at MainViewModel.kt:5706, index 8.
225. Row 241: `MainViewModelTest.aVideoFromTheWidgetGoingStraightToItsAppOpensAsItselfThereAndStopsTheOpenAlreadyWaiting` (`3939592f`): KILLED at MainViewModel.kt:5729, index 72.
226. Row 242: `MainViewModelTest.aVideoFromTheWidgetGoingStraightToItsAppOpensAsItselfThereAndStopsTheOpenAlreadyWaiting` (`3939592f`): KILLED at MainViewModel.kt:5730, index 91.
227. Row 243: `MainActivityTest.theWidgetsPlayOnAYouTubeMusicPlaylistOpensItAsItselfInYouTube` (`3939592f`): KILLED at MainViewModel.kt:5734, index 123.
228. Row 246: `MainViewModelTest.aSongOfAListStillLookedUpIsDroppedForTheWholeListOrAnotherApp` (`ba010e3d`): KILLED at MainViewModel.kt:5853, index 22.
229. Row 247: `MainViewModelTest.aSongOpenedOrPlayedWithNoAppPickedMakesItsAppTheOneLinksGoTo` (`ba010e3d`): KILLED at MainViewModel.kt:5870, index 10.
230. Row 248: `MainViewModelTest.aFreshInstallOpensTheStartingSourcesLinksAndAsksToAllowThemBeforeAndroidAnswers` (`3fb5737d`): KILLED at MainViewModel.kt:5900, index 323.
231. Row 249: `MainViewModelTest.aSourceTurnedOnAsksToAllowItsLinksAndAndroidIsAskedAgainWhatItAllows` (`3fb5737d`): KILLED at MainViewModel.kt:5912, index 101.
232. Row 250: `MainViewModelTest.aSourceTurnedOnAsksToAllowItsLinksAndAndroidIsAskedAgainWhatItAllows` (`3fb5737d`): KILLED at MainViewModel.kt:5912, index 105.
233. Row 251: `MainViewModelTest.aSourceTurnedOnAsksToAllowItsLinksAndAndroidIsAskedAgainWhatItAllows` (`3fb5737d`): KILLED at MainViewModel.kt:5913, index 159.
234. Row 253: `MainViewModelTest.aFrontendMovedToAnotherSiteForgetsTheLinksRecentKeptForTheOldOneAtOnce` (`3fb5737d`): KILLED at MainViewModel.kt:5927, index 156.
235. Row 254: `MainViewModelTest.onlyMusicVideosTurnedOffShowsOffAndStaysOff` (`3fb5737d`): KILLED at MainViewModel.kt:5945, index 128.
236. Row 258: `MainViewModelTest.copyKeepsTheSameYouTubeVideoOrUsesThePreparedAndFallbackLinks` (`ba010e3d`): KILLED at MainViewModel.kt:1954, index 80.
237. Row 262: `ListeningTest.wordsReadAsReadingsAreTurnedOffShowNoReadingAndAreReadAgainOnceOn` (`e1903e5f`): KILLED at MainViewModel.kt:5316, index 16.
238. Row 275: `MainViewModelTest.aPlaylistsSongsShowTheirCoversAsFoundKeepThemInRecentWhenLeftPartwayAndFindTheRestWhenOpenedAgain` (`0398b106`): KILLED at MainViewModel.kt:5676, index 217.
239. Row 280: `MainViewModelTest.aLineKeptFromOtherWordsMovesToItsLineInTheKeptWordsOpenedAgain` (`f1927884`): KILLED at MainViewModel.kt:5102, index 325.
240. Row 43: `untilByEar` waits at least 1 ms (`coerceAtLeast(1)`). Test: `MainViewModelTest.nothingHeardShowsTheStationAgainAndRestsLongerEachTime`. Final PIT: KILLED at MainViewModel.kt:1597, index 56 by `MainViewModelTest.backInSightMidRestTheNextListenIsOnTime`.
241. Row 114: `keep` joins the busy job, then keeps (`ebc97bd`). Test: `MainViewModelTest.wordsLeftWhileStillLookedUpAreKeptOnceFound`. Final PIT: KILLED at MainViewModel.kt:3003, index 79 by `MainActivityTest.interceptedPagesCrosstuneCantConvertGoStraightToTheirApp`.

## Rows rewritten

Each rewrite is simpler code with the same behavior. The named test shows the behavior.

242. Row 26: `chooseSong` no longer calls `dismissSongSearch()`: `resolve` calls `cancelContentWork`, which does it. Test: `MainViewModelTest.aSongSearchShowsWhatTheCatalogueHoldsAndChoosingOneResolvesItsOwnLink`.
243. Row 50: `loadTrackCovers` no longer cancels `coverJob`: `cancelContentWork` stops it first (`ba010e3`). Test: `MainViewModelTest.aPlaylistsSongsShowTheirCoversAsFoundKeepThemInRecentWhenLeftPartwayAndFindTheRestWhenOpenedAgain`.
244. Rows 56, 57: `prepareResultDestination` no longer sets `isMatching = false`: `cancelTrackWork` does it (`ba010e3`). Test: `MainViewModelTest.aSongOfAListStillLookedUpIsDroppedForTheWholeListOrAnotherApp`.
245. Row 232: `retryTranslation` no longer clears `translationFailed`: the translation it starts clears it at once (`a32bc9c`). Test: `MainViewModelTest.aTranslationThatFailedIsAskedForAgainOnRetry`.

## Rows excluded

Each exclusion in `tools/pitest-changed-lines/src/main/java/com/astrovm/crosstune/pitest/AppMutationExclusions.java` matches the class, method, descriptor and exact description, has a one-line reason, and has a tool test in `ChangedLinesFactoryTest.java`.

246. Rows 37, 38: `watchPlayingNow$2` returns the last `launch` Job of its scope, and the caller drops it. Tool test: `ChangedLinesFactoryTest.theDroppedJobOfWatchingWhatPlaysDoesNotExcludeItsWork`.
247. Row 190: `explainSong` explains again only once the last explanation is over, so its cancel does nothing. Tool test: `onlyStoppingTheLastSongExplanationIsExcluded`.
248. Rows 244, 245: the Recent undo id only has to change, so +1 and -1 act the same. Tool test: `onlyTheStepOfTheRecentUndoIdIsExcluded`.

## Rows gone from the code

249. Rows 3, 4: the `_init_$lambda$0` and `$1` mutants are not in the code at `dfae77b` and later.
250. Rows 104, 105: `open$there$2$2$1` is not in the code; the method has no Boolean-return mutant.
251. Row 109: `leaveWords()` now returns a value (`sendAfterLeaving`), so PIT makes no void-call mutant.
252. Row 259: `playResult$2$there$2$1` is not in the code; the method has no Boolean-return mutant.
253. Row 270: `rereadSavedLines` is no longer called in `learn`; it moved to `readWords`.
254. Row 272: `endOf` has no comparison now.
255. Rows 277, 278: `heardAlong` has no ordering comparison now.

## Rows not done

256. Row 78: final PIT: SURVIVED at MainViewModel.kt:2313, index 10. `watchLeft`, removed call to `leftJob?.cancel()`. Its only caller path, `playThere` then `leftOrNot`, cancels `leftJob` and `adJob` first, and a new play cancels the job of the play before. So the mutant is probably equivalent. Measured: `MainActivityTest.aSongPlaysInItsAppWithoutLeavingCrosstuneOrOpensThereWhenItCant` passes with the mutant 3 times of 3. Inferred from the code, not proven for a list and a song played at the same time, so no exclusion and no rewrite.
257. Row 129: final PIT: SURVIVED at MainViewModel.kt:3316, index 68. `songMayNotHaveStarted`, changed conditional boundary. The test clock moves on past the exact millisecond before the check reads it, so no test through a public entry lands on the bound. Not killed.
258. Row 130: final PIT: NO_COVERAGE at MainViewModel.kt:3328, index 26. `learnsGap`, the `lyricsFor` null branch (NO_COVERAGE). Inferred unreachable: `learnsGap` runs only while words are shown, so `lyricsFor` is set. An exclusion cannot be narrow: the same class, method, descriptor and description also match two mutants of this method that tests kill.
259. Row 131: final PIT: SURVIVED at MainViewModel.kt:3345, index 109. `learnGap`, removed call to `stopListeningAlong`. Listening along also stops later in the same hearing, so the mutant is probably equivalent. Inferred, not proven for the early returns, so no exclusion.
260. Row 135: final PIT: SURVIVED at MainViewModel.kt:3435, index 163. `keepInTime`, removed call to `hearSinging`. Other callers start the same hearing. Not proven, so no exclusion.
261. Row 138: final PIT: SURVIVED at MainViewModel.kt:3821, index 59. `placeHeard`, changed conditional boundary. `OWN_LINE_MS` and `SINGING_NUDGE_MS` are both 150 ms, so at the bound the other branch gives the same place. Inferred equivalent at the bound, not proven, so no exclusion.
262. Row 139: final PIT: NO_COVERAGE at MainViewModel.kt:3834, index 15. `stillPlays`, the null branch of `following` (NO_COVERAGE). Measured: an app that stops leaves a paused clock, not a null one. Only `stopFollowing` sets `following` to null, and it cancels the hearing first. Inferred unreachable, so no test can reach it.
263. Row 140: final PIT: SURVIVED at MainViewModel.kt:3991, index 142. `placeForGood` returns false. With false, the loop ends at its next `untilSung` check, which uses the same window. It differs only at a playback speed other than 1 or a hearing heard straight on. Inferred, not proven, so no exclusion.
264. Row 148: final PIT: SURVIVED at MainViewModel.kt:4169, index 4. `follow`, removed call to `stopFollowing`. `showLyricsFor` calls `stopFollowing` just before `follow`, so the second call repeats the first. The test that killed it at `dfae77b` passes with the mutant now. Inferred equivalent from those callers, not proven for every caller, so no exclusion.
265. Row 237: final PIT: SURVIVED at MainViewModel.kt:5639, index 132. Probably equivalent in every state the app reaches. The picker opens in two ways. For a link from the user's own app, the result's app is the link's own service, so `prepareDestination` returns the link as it is and remembers nothing. From the player's Open with, the result was played, and playing it already prepared its link. In both, closing the picker without a choice has nothing left to prepare. Two tests I wrote (a link from another app with no app picked, and a song from Recent) never showed the picker, and I read the player's path. I found no state where the call changes what shows. I did not exclude it, because I did not prove it.

## Items from the first CI message

266. `origin/t3/fix-missed-mutants` (head `6a21166` then) is merged into `mutants/viewmodel` in `1e97280`, with no force push.
267. The CI rows MainViewModel.kt:642 (`getOpenWhenReady` true and false, `getHere` true and false, `getDestination` null) and Tutoring.kt 77, 101, 102, 127, 158 and 206 are KILLED in the final PIT. See the last section.
268. The flaky kill of 643 (now 642): `TvTest.onATvTheSongsANameTurnsUpOpenOnTheFirstSoOkPicksIt` waited for the song's name, but the name was on screen before the retry. So the wait ended at once, and the last focus check raced the lookup. Measured: the old test killed `getOpenWhenReady` → true in 5 runs of 5. With the answer 1.5 s slower, it passed with the mutant in 2 runs of 2. The fix (`3f239da`) waits until the loading text is gone. It kills the mutant in 2 runs of 2 with the delay and in 3 runs of 3 without it. `MainActivityTest.retryPlaysAnIncomingLinkButDoesNotStartATypedLink` also kills it, in 4 runs of 4.
269. This report.

## Item from the second CI message: Tutoring.kt at `b1c855b42`

270. Cause of the 20 survivors (measured): `b1c855b42` does not have `MainViewModelTest.eachAnswerShowsAsChatGptWritesIt`. That test is on `mutants/viewmodel` since `90a4659`, and it is the test that kills these mutants. `b1c855b42` has only `whatAnOlderAnswerWroteLastNeverLandsOnTheNextQuestionAboutALine` and `...AboutTheSong`.
271. (a) A piece shown while the answer is written: `eachAnswerShowsAsChatGptWritesIt` holds the fake answer after its first piece. It then checks that the piece shows with `writing` true, for the line's explanation, the line question, the song's explanation, the song question and the artist. Hand mutants, each run alone against that test, each failed:
   a. Line 77: the `asWritten` call removed, the `setExplanation` call removed, `== true` negated, `it.index == index` negated, `it.writing` negated.
   b. Line 101: the `asWritten` call removed.
   c. Line 127: the `asWritten` call removed, the `setSongExplanation` call removed, `== true` negated, the null check negated.
   d. Line 158: the `asWritten` call removed, the `setSongQuestions` call removed, `== true` negated.
   e. Line 206: the `asWritten` call removed, the `setArtist` call removed, `== true` negated, the null check negated.
272. (b) A piece that comes after its answer is dropped or asked again does not replace what is shown. New tests in `MainViewModelTest` (`f6e1ca88`), next to the two tests from `ed1934899`:
   a. `whatAnOlderExplanationWroteLastNeverLandsOnTheSameLineExplainedAgain`
   b. `whatTheSongsExplanationWroteLastNeverLandsOnTheOneAnotherModelWrites`
   c. `whatTheArtistsAnswerWroteLastNeverLandsOnTheOneAskedOnceTheWordsAreOpenedAgain`
   d. Each test holds the first answer after a half-written piece, asks again, then lets the old piece go. It checks that the new answer shows empty with `writing` true, and then shows only its own text.
   e. The matching mutant is `launch { show() }` in `asWritten` changed to `scope.launch { show() }` (the bug that `ed1934899` fixed). All five tests (these three and the two from `ed1934899`) failed with it. Each new test passed 3 runs of 3 on clean code.
273. "After the answer is done" is not a separate case. The last piece and the finished answer go to the main thread in order, so a piece cannot come after its own finished answer. The tests cover "after another question is asked" for each kind of answer.
274. No test showed a bug in `Tutoring.kt`, so `Tutoring.kt` has no change.
275. `b1c855b42` is merged into `mutants/viewmodel` in `1021a907`, with no force push, so that `ComposeWaitsTest` and `waitUntilRunningMain` are on the branch. One conflict, in `TvTest.onATvTheSongsANameTurnsUpOpenOnTheFirstSoOkPicksIt`: `b1c855b42` waits until the song's name shows, and `3f239da` waits until the loading text is gone. The merge keeps the wait of `3f239da` (the name is on screen before the retry, see the flaky kill of 643 above) and uses `waitUntilRunningMain` for it.
276. My tests use no `compose.waitUntil(` or `composeRule.waitUntil(`. Their own `waitUntil` helpers call `waitUntilRunningMain`, and `MainViewModelTest.until` idles the main looper. `ComposeWaitsTest` checks this (see the checks below).
277. Not changed, for the owner to judge: changing the ChatGPT model stops the explanations (`stopExplaining`) but not the artist's answer (`artistJob`).

## Main code changes on the branch

278. `chooseSong` no longer calls `dismissSongSearch()`: resolving the song closes the search (row 26).
279. `untilByEar` waits at least 1 ms (`coerceAtLeast(1)`), so a check never repeats with no time gone by (row 43).
280. `loadTrackCovers` no longer cancels `coverJob`: `cancelContentWork` stops it first (row 50, `ba010e3`).
281. `prepareResultDestination` no longer sets `isMatching = false`: `cancelTrackWork` does it (rows 56, 57, `ba010e3`).
282. `keep` joins one busy job at a time, then keeps (row 114, `ebc97bd`).
283. `retryTranslation` only calls `learn()` (row 232, `a32bc9c`).
284. `closePlayer` no longer cancels `peekJob` (`675f20b`). The next player stops the words still loading before it starts its own, and no screen shows them while no player is open. The mutant survived every test. Row 88, 89 or 90 may have named it (see item 14).
285. `AppMutationExclusions.java`: the exclusions for rows 37 and 38, 190, 244 and 245, each with a tool test.

## Survivors outside the ledger

The PIT parts ran every line of the methods that have rows, so they also found mutants that no ledger row names. The brief is the ledger, so I worked only on the two that a new test for a row also kills.

286. Lines 2620, `open`, two negated conditionals (indexes 171 and 173), in the `ASK` case of a song not in its app: SURVIVED in the first final run at `1021a907`. The new test `MainViewModelTest.aSongKnownByNameAndMissingFromItsAppWaitsHereWhenItCameInAndIsSearchedThereWhenTapped` (`e5752ba3`) kills both, checked by hand and in the final run.
287. These survived and I did not work on them (all in `MainViewModel.kt`; status from the part that ran the line last):
   a. 1142, `watchPlayingNow`, removed call to `MutableStateFlow::setValue`.
   b. 2902 and 2903, `showLyricsFor`, two removed calls to `Job::cancel`.
   c. 3087, `retime`, negated conditional.
   d. 3212, `listeningAlong`, replaced return value with null.
   e. 4180, `emit` (a flow in the class), negated conditional.
   f. 4817, 4820, 4822, `moveGap`, removed calls to `TimingLog::note`, `placeHeard` and `keepInTime`.
   g. 4934 and 4937, `dismissLyrics`, removed calls to `setFollowingRadioLyrics` and `Job::cancel`.
   h. 5319, `learn`, removed call to `setUiState` (index 215).
   i. 5668, `showHistoryEntry`, removed call to `setUiState` (index 161).
   j. 5901, `preselectSources`, removed call to `loadSystemState`.

## Final PIT

288. Head: `41bd2cc5`. The final parts ran in a second clone of the checkout at that commit, after `./gradlew --stop`, one Gradle build at a time.
289. Command of each part: `./gradlew --build-cache --configuration-cache :app:pitestDebug -PmutateLines=LINESFILE -PmutateTests=CLASSES`. `CLASSES` is the 38 test classes of `all-tests.txt`, given each time.
290. Results (measured):
   a. Part FINa, 76 lines of `MainViewModel.kt`: 63 mutants, 62 KILLED, 1 SURVIVED (line 2313, row 78). 742 s.
   b. Part FINb, 76 lines of `MainViewModel.kt` and `Tutoring.kt`: 113 mutants, 110 KILLED (79 in `MainViewModel.kt`, 31 in `Tutoring.kt`), 3 SURVIVED (line 5639, row 237; lines 5319 and 5668, outside the ledger). 1053 s.
   c. Part FINc, `MainViewModel.kt:5102`, `Tutoring.kt:123`, `OfflineKeeping.kt:132` and `135`: 5 mutants, 3 KILLED, 2 TIMED_OUT (rows 255 and 256). No mutant of the excluded cancel on `Tutoring.kt:123` (row 190) is made. 546 s.
   d. Total: 181 mutants, 175 KILLED, 2 TIMED_OUT, 4 SURVIVED.
291. The 152 lines of FINa and FINb are the lines of the rows that my later commits could change, the CI rows of the first message (`MainViewModel.kt:642` and `643`), and the `Tutoring.kt` lines of the second message (41, 60, 77, 101 to 103, 127, 158, 206).
292. CI rows (measured at `41bd2cc5`):
   a. `MainViewModel.kt:642`: 5 mutants (`getOpenWhenReady` true and false, `getHere` true and false, `getDestination` null), all KILLED.
   b. `Tutoring.kt` 77, 101, 102, 127, 158 and 206: 27 mutants, all KILLED.
293. The other rows take their status from parts B1, B2b, B3, B4, B5b and B6b. They ran with the same 38 classes after `675f20b2`, the last commit that changes `MainViewModel.kt`, `Tutoring.kt` or `OfflineKeeping.kt` (measured: `git log` and `git diff 7de4d45 HEAD` show no change to those files). So their code is the code at the head.
294. Inferred, not measured: that these B-part results still hold at the head. Tests changed after those runs (the merge `1021a907` and my later test commits). A changed test can change a result. The final parts ran again every line that my later commits could affect.
295. Not run: one PIT run over all lines of `MainViewModel.kt` at the head. The B parts and the final parts together cover all lines. Also not run: the full `:app:ci`, as the brief says.
296. Checks before the push:
   a. At `1021a907`: `MainViewModelTest`, `MainActivityTest`, `ListeningTest`, `TvTest`, `SingingTest`, `ComposeWaitsTest`, `ChatGptTest`, `ExplanationPartsTest`, `LyricsLineSheetTest`, `LyricsSongSheetTest`: 1406 tests, 0 failed. `:pitest-changed-lines:test` passed. `:app:detekt` passed.
   b. At `41bd2cc5`: `MainViewModelTest` (322 tests) and `ComposeWaitsTest` (2 tests), 0 failed. `:app:detekt` passed (up to date, its inputs did not change).
   c. Kover on the changed code lines of `MainViewModel.kt` against `b1c855b42` (1600, 3002, 3003): all covered, both branches of 3003 covered. The other changed lines are comments or removed lines.
   d. `MainViewModelTest` ran 3 times in a row at `41bd2cc5` (before the commit), 0 failed each time.
297. The first final run at `1021a907` found the 2620 mutants and row 31 (line 981, index 55) alive. The new test commits `e5752ba3` and `41bd2cc5` kill them. The first run of FINb also stopped once on `UntimedSingingTest` (see the setup problems).
