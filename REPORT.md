# Missed mutants: the screens group

Branch: `mutants/screens`. Base: dfae77b. Head: 9a5cf1ba9cad9824fe729cf54e5b5f695445e674. Ledger: `scratch/mutants-ledger` at dc8c3a8.

## Setup problem

1. `./gradlew :app:detekt` fails on a file of another group. The finding is `CyclomaticComplexMethod - 16/15 - [timedWell]` at `LyricsFinder.kt:753`. It came in with d19cfb4, before my base. Its baseline entry does not match the new signature. The same failure is on `origin/t3/fix-missed-mutants`. The brief forbids edits to `LyricsFinder.kt`, so I did not fix it. Detekt gives no other finding on my files.

## Notes

2. The row counts differ from the brief by one each. The ledger files have no header line. They have 130, 73, 45 and 23 rows. The brief said 129, 72, 44 and 22. This report covers every ledger row.
3. Line numbers in the lists below are the ledger's. The code moved after the ledger's commit. The lists give the head's line where it differs and matters.
4. A real bug was fixed. The main screen's floating Play all button had no label for a screen reader. Material's `ExtendedFloatingActionButton` clears its text's semantics, so the description on the text was lost. The button now carries the description itself, or the progress while it finds the songs (`CrosstuneScreen.kt`, `PlayButton`). `MainScreenTest.theFloatingButtonPlaysWithItsAppsIconOnlyWhileItCan` holds it.
5. No shared helper, fake or import outside my files was changed. The new test file is `MainScreenTest.kt`. It holds only screens group tests.
6. In `AppMutationExclusions.java`, the exclusions are three new file cases, one added clause for `CrosstuneScreen.kt`, two new name sets and six new methods after the existing ones. Nothing was reordered. Each exclusion has a one-line reason. Four new tests in `ChangedLinesFactoryTest` check that each matches its mutants and leaves the words and taps beside them in scope.
7. No GitHub issue was filed, because the brief forbids it. The rows marked "not done" below are the known open items.
8. One step was not done as written. "Run PIT on all lines of my files" ran with 15 test classes, without `MainActivityTest` and `TvTest`. I left those two out to keep the run near 45 minutes. They are the slowest classes, and they reach most lines. The rows that only those two classes kill were measured in three narrow runs with them (Rest, Rest2 and the first reach run). See "PIT numbers".

## Rows by file

### PracticeList.kt

The ledger has 23 rows (the brief said one fewer). Line numbers below are the ledger's. caught already: 2, bounded: 4, killed: 3, rewritten: 0, excluded: 4, not done: 10.

#### Rows caught already (2)

9. Line 107, `PracticeList$lambda$16$1$3$0$0$0`, boolean return with false for PracticeListKt::PracticeList$la. PracticeList run: KILLED by FlashcardsTest.aSongSwipedFromThePracticeListIsLetGoUntilUndone. Last run: KILLED by FlashcardsTest.aSongSwipedFromThePracticeListIsLetGoUntilUndone.
10. Line 119, `PracticeList$lambda$18$1$0`, removed call to PracticeListKt::PracticeList$lambda$12. Measured again on 1a914b4 in the Rest run: KILLED by TvTest.

#### TIMED_OUT rows bounded (4)

11. Line 68, `PracticeList$lambda$11`, return value with Collections.emptyList for PracticeListKt::P. TIMED_OUT in the first run. PracticeReachTest now ends a hung test after 20 s, and aSongsPencilOpensItsLinesToChoose opens the lines fast.
12. Line 68, `PracticeList$lambda$10$0`, return value with null for PracticeListKt::PracticeList$lambd. TIMED_OUT in the first run. PracticeReachTest now ends a hung test after 20 s, and aSongsPencilOpensItsLinesToChoose opens the lines fast.
13. Line 115, `PracticeList`, negated conditional. TIMED_OUT in the first run. Bounded as above.
14. Line 116, `PracticeList`, negated conditional. TIMED_OUT in the first run. Bounded as above.

#### Rows killed (3)

15. Line 52, `PracticeList`, negated conditional. KILLED by FlashcardsTest.thePracticeListPractisesEverySongOrOneAndLetsItsLinesGo.
16. Line 109, `PracticeList$lambda$16$1$3$3`, removed call to ComponentsKt::CoverArt-942rkJo. KILLED by FlashcardsTest.thePracticeListPractisesEverySongOrOneAndLetsItsLinesGo.
17. Lines 154 to 157, `PracticeRow`, changed conditional boundary. KILLED by FlashcardsTest.thePracticeListPractisesEverySongOrOneAndLetsItsLinesGo.

#### Rows excluded (4)

18. Line 83, `lambda_1062934023$lambda$0`, removed call to ComponentsKt::AppIcon-ww6aTOc. The glyph beside the all songs row's words. The row and its tap stay in scope.
19. Line 85, `PracticeList$lambda$16`, removed call to material3/DividerKt::HorizontalDivider-9IZ8Weo. The rule under the all songs row.
20. Line 98, `PracticeList$lambda$16$1$1`, negated conditional. What shows under a row only while it is swiped away. The removal, its undo and the screen reader action stay in scope.
21. Line 98, `PracticeList$lambda$16$1$1`, removed call to CrosstuneScreenKt::RemoveBackground. What shows under a row only while it is swiped away. The removal, its undo and the screen reader action stay in scope.

#### Rows not done (10)

22. Line 122, `PracticeList`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
23. Line 136, `PracticeRow`, Replaced bitwise AND with OR. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
24. Line 136, `PracticeRow`, Replaced bitwise AND with OR. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
25. Line 136, `PracticeRow`, Replaced bitwise AND with OR. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
26. Line 136, `PracticeRow`, Replaced bitwise AND with OR. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
27. Line 136, `PracticeRow`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
28. Line 136, `PracticeRow`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
29. Line 136, `PracticeRow`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
30. Line 136, `PracticeRow`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
31. Lines 148 to 151, `PracticeRow`, removed call to material3/TextKt::Text-Nvy7gAk. A mutant spread over several lines by an inlined call at the ledger's commit. PIT makes no Text mutant on these lines on this head. The row's count Text at line 158 is killed.

### CardTypesPanel.kt

The ledger has 45 rows (the brief said one fewer). Line numbers below are the ledger's. caught already: 0, bounded: 0, killed: 35, rewritten: 0, excluded: 5, not done: 5.

#### Rows killed (35)

32. Line 96, `CardTypesPanel`, negated conditional. KILLED by CardTypesPanelTest.aSwipeBackTakesAwayOnlyWhatsOnTopInTheOptions.
33. Line 96, `CardTypesPanel`, negated conditional. KILLED by CardTypesPanelTest.aSwipeBackTakesAwayOnlyWhatsOnTopInTheOptions.
34. Line 99, `invokeSuspend`, negated conditional. KILLED by CardTypesPanelTest.aPresetCanComeBackAsItWasOnceItsBeenChanged.
35. Line 99, `CardTypesPanel`, removed call to runtime/EffectsKt::LaunchedEffect. KILLED by CardTypesPanelTest.aPresetCanComeBackAsItWasOnceItsBeenChanged.
36. Line 105, `CardTypesPanel`, negated conditional. KILLED by CardTypesPanelTest.aSwipeBackTakesAwayOnlyWhatsOnTopInTheOptions.
37. Line 108, `CardTypesPanel$lambda$11`, negated conditional. KILLED by CardTypesPanelTest.aSwipeBackTakesAwayOnlyWhatsOnTopInTheOptions.
38. Line 112, `CardTypesPanel$lambda$11`, removed call to material3/TextKt::Text-Nvy7gAk. KILLED by CardTypesPanelTest.aTurnedCardsReadingCanBePutRightFromItsOptions.
39. Line 126, `CardTypesPanel$lambda$11$0$0$6$0$0`, Replaced integer addition with subtraction. KILLED by CardTypesPanelTest.aNewKindStartsLikeTheFirstOpensItsEditorAndCanBeNamedAndDeleted.
40. Line 126, `CardTypesPanel$lambda$11$0$0$6$0$0`, Integer return value with 0 for CardTypesPanelKt::CardTypesPa. KILLED by CardTypesPanelTest.aNewKindStartsLikeTheFirstOpensItsEditorAndCanBeNamedAndDeleted.
41. Line 136, `CardTypesPanel$lambda$11$0$0$9$0`, removed call to CardTypesPanelKt::CardTypesPanel$lambda$3. KILLED by CardTypesPanelTest.aNewKindStartsLikeTheFirstOpensItsEditorAndCanBeNamedAndDeleted.
42. Line 159, `KindRow$lambda$0`, removed call to CardTypesPanelKt::SideMarks-942rkJo. KILLED by CardTypesPanelTest.eachSidesMarksAreInTheOrderTheSideShowsThemWithTheArrowBetweenTheSides.
43. Line 163, `KindRow$lambda$0`, removed call to CardTypesPanelKt::SideMarks-942rkJo. KILLED by CardTypesPanelTest.eachSidesMarksAreInTheOrderTheSideShowsThemWithTheArrowBetweenTheSides.
44. Line 164, `KindRow$lambda$0`, removed call to ComponentsKt::AppIcon-ww6aTOc. KILLED by CardTypesPanelTest.eachSidesMarksAreInTheOrderTheSideShowsThemWithTheArrowBetweenTheSides.
45. Line 190, `SideMarks-942rkJo`, negated conditional. KILLED by CardTypesPanelTest.eachSidesMarksAreInTheOrderTheSideShowsThemWithTheArrowBetweenTheSides.
46. Line 190, `SideMarks_942rkJo$lambda$0$0`, removed call to ComponentsKt::AppIcon-ww6aTOc. KILLED by CardTypesPanelTest.eachSidesMarksAreInTheOrderTheSideShowsThemWithTheArrowBetweenTheSides.
47. Line 192, `SideMarks-942rkJo`, negated conditional. KILLED by CardTypesPanelTest.eachSidesMarksAreInTheOrderTheSideShowsThemWithTheArrowBetweenTheSides.
48. Line 193, `SideMarks-942rkJo`, negated conditional. KILLED by CardTypesPanelTest.eachSidesMarksAreInTheOrderTheSideShowsThemWithTheArrowBetweenTheSides.
49. Line 194, `SideMarks-942rkJo`, negated conditional. KILLED by CardTypesPanelTest.eachSidesMarksAreInTheOrderTheSideShowsThemWithTheArrowBetweenTheSides.
50. Line 194, `SideMarks_942rkJo$lambda$0$4`, removed call to ComponentsKt::AppIcon-ww6aTOc. KILLED by CardTypesPanelTest.eachSidesMarksAreInTheOrderTheSideShowsThemWithTheArrowBetweenTheSides.
51. Line 221, `CardTypeEditor$lambda$5`, negated conditional. KILLED by CardTypesPanelTest.theBackOfACardIsSetSeparatelyFromItsFront.
52. Line 221, `CardTypeEditor$lambda$5`, negated conditional. KILLED by CardTypesPanelTest.theBackOfACardIsSetSeparatelyFromItsFront.
53. Line 249, `CardSideEditor$lambda$4`, removed call to material3/TextKt::Text-Nvy7gAk. KILLED by CardTypesPanelTest.aLineWrittenInJapaneseCanBeShownInKanaOrLatinOrAsTheLyricsWriteIt.
54. Line 278, `WordsLayer$lambda$7$0$0`, boolean return with false for CardTypesPanelKt::WordsLayer$la. KILLED by CardTypesPanelTest.aLineCanBeMadeBiggerAndSmallerByTheActionsForThoseWhoCantPinch.
55. Line 281, `WordsLayer$lambda$9$0$0`, removed call to CardTypesPanelKt::WordsLayer$lambda$3. KILLED by CardTypesPanelTest.aLineWrittenInJapaneseCanBeShownInKanaOrLatinOrAsTheLyricsWriteIt.
56. Line 283, `WordsLayer$lambda$9$1$0$1$0`, removed call to CardTypesPanelKt::WordsLayer$lambda$3. KILLED by CardTypesPanelTest.aLineWrittenInJapaneseCanBeShownInKanaOrLatinOrAsTheLyricsWriteIt.
57. Line 284, `WordsLayer$lambda$9$1$0$2`, negated conditional. KILLED by CardTypesPanelTest.theWayTheWordsAreWrittenShowsWithACheck.
58. Line 284, `WordsLayer$lambda$9$1$0$2`, removed call to ComponentsKt::AppIcon-ww6aTOc. KILLED by CardTypesPanelTest.theWayTheWordsAreWrittenShowsWithACheck.
59. Line 305, `SoundRow`, negated conditional. KILLED by CardLayerTest.theSoundsEyeIsOpenWhileItsShownAndShutWhileItsHidden.
60. Line 305, `SoundRow`, removed call to ComponentsKt::AppIcon-ww6aTOc. KILLED by CardLayerTest.theSoundsEyeIsOpenWhileItsShownAndShutWhileItsHidden.
61. Line 339, `CardLayer$lambda$4$0`, boolean return with true for CardTypesPanelKt::CardLayer$lamb. KILLED by CardTypesPanelTest.aDragWithOneFingerOnALineChangesNothing.
62. Line 342, `CardLayer`, negated conditional. KILLED by CardLayerTest.aShownLayerIsOutlinedWholeAndItsWordsAreClearerThanAHiddenOnes.
63. Line 350, `CardLayer$lambda$7$0`, removed call to ui/semantics/SemanticsPropertiesKt::setToggleableState. KILLED by CardTypesPanelTest.aPresetCanComeBackAsItWasOnceItsBeenChanged.
64. Line 352, `CardLayer$lambda$7$0$0`, boolean return with false for CardTypesPanelKt::CardLayer$lam. KILLED by CardTypesPanelTest.aLineCanBeMadeBiggerAndSmallerByTheActionsForThoseWhoCantPinch.
65. Line 353, `CardLayer$lambda$7$0$1`, boolean return with false for CardTypesPanelKt::CardLayer$lam. KILLED by CardTypesPanelTest.aLineCanBeMadeBiggerAndSmallerByTheActionsForThoseWhoCantPinch.
66. Line 358, `CardLayer`, negated conditional. KILLED by CardLayerTest.aShownLayerIsOutlinedWholeAndItsWordsAreClearerThanAHiddenOnes.

#### Rows excluded (5)

67. Line 120, `lambda__367918779$lambda$0`, removed call to ComponentsKt::AppIcon-ww6aTOc. The glyph beside Fix reading. Its words and tap stay in scope.
68. Line 121, `lambda__367918779$lambda$0`, removed call to foundation/layout/SpacerKt::Spacer. The space after that glyph.
69. Line 130, `lambda_1897824761$lambda$0`, removed call to ComponentsKt::AppIcon-ww6aTOc. The glyph beside New kind. Its words and tap stay in scope.
70. Line 178, `KindFrame`, negated conditional. The fill of a kind that is on. Its switch state stays in scope.
71. Line 179, `KindFrame`, negated conditional. The outline of a kind that is on. Its switch state stays in scope.

#### Rows not done (5)

72. Line 210, `CardTypeEditor`, Replaced bitwise OR with AND. Compose's check of a lambda's keys. PIT makes no such mutant there on this head (not in the first run, not in the last).
73. Line 215, `CardTypeEditor`, Replaced bitwise OR with AND. As for line 210.
74. Line 215, `CardTypeEditor`, Replaced bitwise OR with AND. As for line 210.
75. Line 312, `SoundRow`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
76. Line 361, `CardLayer`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).

### PracticeScreen.kt

The ledger has 73 rows (the brief said one fewer). Line numbers below are the ledger's. caught already: 4, bounded: 0, killed: 43, rewritten: 4, excluded: 12, not done: 10.

#### Rows caught already (4)

77. Line 170, `Progress`, Changed increment from 1 to -1. MEMORY_ERROR in the first and the last run. PIT counts it as detected: the loop never ends.
78. Line 197, `Card`, negated conditional. PracticeScreen run: KILLED by PracticeScreenTest.aLineWithItsSoundPlaysAgainOnceItHasPlayed. Last run: KILLED by PracticeScreenTest.aCardWithNoVideoHasNoPlayer.
79. Line 197, `Card`, negated conditional. PracticeScreen run: KILLED by PracticeScreenTest.aLineWithItsSoundPlaysAgainOnceItHasPlayed. Last run: KILLED by PracticeScreenTest.aCardWithNoVideoHasNoPlayer.
80. Line 454, `Bars-kHDZbjc`, Changed increment from 1 to -1. MEMORY_ERROR in the first and the last run, as above.

#### Rows killed (43)

81. Line 112, `PracticeScreen`, removed call to runtime/EffectsKt::LaunchedEffect. KILLED by CardTypesPanelTest.aSideBeingSetShowsOnTheCardOnlyWhileTheOptionsAreOpenAndANewCardPutsThemAway (line 112, the effect that puts the options away on a new card).
82. Line 112, `invokeSuspend`, removed call to PracticeScreenKt::access$PracticeScreen$lambda$3. KILLED by CardTypesPanelTest.aSideBeingSetShowsOnTheCardOnlyWhileTheOptionsAreOpenAndANewCardPutsThemAway (line 112, the effect that puts the options away on a new card).
83. Line 113, `PracticeScreen`, negated conditional. KILLED by PracticeScreenTest.theScreenAndTheSongTakeTheCardsCoverNotTheLastSongs.
84. Line 114, `PracticeScreen$lambda$10`, long return with 0 for PracticeScreenKt::PracticeScreen$lambd. KILLED by PracticeScreenTest.aLinePlayedHasNoRingAroundItsButton.
85. Line 124, `PracticeScreen$lambda$11`, removed call to foundation/layout/SpacerKt::Spacer. KILLED by PracticeScreenTest.caughtUpShowsItAndOffersTheCardOptionsOnALineKept.
86. Line 141, `invoke`, return value with "" for PracticeScreenKt$PracticeScreen$3$1$. KILLED by PracticeScreenTest.aNewCardAndACardMissedSlideInButATurnDoesNot.
87. Line 158, `shownAs`, return value with "" for PracticeScreenKt::shownAs. KILLED by PracticeScreenTest.aNewCardAndACardMissedSlideInButATurnDoesNot.
88. Line 159, `shownAs`, negated conditional. KILLED by PracticeScreenTest.aNewCardAndACardMissedSlideInButATurnDoesNot.
89. Line 170, `Progress`, changed conditional boundary. KILLED by PracticeScreenTest.theProgressHasABarForEachCardWithTheOnesDoneLitAndThisOneBrighterThanTheRest.
90. Line 170, `Progress`, negated conditional. KILLED by PracticeScreenTest.theProgressHasABarForEachCardWithTheOnesDoneLitAndThisOneBrighterThanTheRest.
91. Line 172, `Progress`, changed conditional boundary. KILLED by PracticeScreenTest.theProgressHasABarForEachCardWithTheOnesDoneLitAndThisOneBrighterThanTheRest.
92. Line 172, `Progress`, negated conditional. KILLED by PracticeScreenTest.theProgressHasABarForEachCardWithTheOnesDoneLitAndThisOneBrighterThanTheRest.
93. Line 173, `Progress`, negated conditional. KILLED by PracticeScreenTest.theProgressHasABarForEachCardWithTheOnesDoneLitAndThisOneBrighterThanTheRest.
94. Line 176, `Progress`, removed call to foundation/layout/BoxKt::Box. KILLED by PracticeScreenTest.theProgressHasABarForEachCardWithTheOnesDoneLitAndThisOneBrighterThanTheRest.
95. Line 197, `Card`, negated conditional. KILLED by CardTypesPanelTest.aKindBeingSetShowsOnTheCardInPlaceOfTheLinesOwn.
96. Line 287, `Grades$lambda$0$0`, negated conditional. KILLED by PracticeScreenTest.aTurnedCardOffersEachGradeInTheDarkToo.
97. Line 287, `Grades$lambda$0$0`, removed call to ui/hapticfeedback/HapticFeedback::performHapticFeedbac. KILLED by PracticeScreenTest.aTurnedCardOffersEachGradeInTheDarkToo.
98. Line 296, `Grades`, negated conditional. KILLED by PracticeScreenTest.aTurnedCardOffersEachGradeInTheDarkToo.
99. Line 353, `SideWords`, negated conditional. KILLED by PracticeScreenTest.aLinesFrontIsBiggerThanItsBackAndAWordKeptIsBiggestOfAll.
100. Line 353, `SideWords`, negated conditional. KILLED by PracticeScreenTest.aLinesFrontIsBiggerThanItsBackAndAWordKeptIsBiggestOfAll.
101. Line 365, `ReadingFields$lambda$0$0`, return value with Collections.emptyList for PracticeScreenKt:. KILLED by PracticeScreenTest.readingsTypedSoFarAreKeptOnATurn.
102. Line 365, `ReadingFields$lambda$1$0`, return value with null for PracticeScreenKt::ReadingFields$la. KILLED by PracticeScreenTest.readingsTypedSoFarAreKeptOnATurn.
103. Line 375, `ReadingFields`, negated conditional. KILLED by PracticeScreenTest.aReadingIsSavedOnlyWhenEveryKanjiHasOneInKana.
104. Line 375, `ReadingFields`, negated conditional. KILLED by PracticeScreenTest.aReadingIsSavedOnlyWhenEveryKanjiHasOneInKana.
105. Line 375, `ReadingFields`, negated conditional. KILLED by PracticeScreenTest.aReadingIsSavedOnlyWhenEveryKanjiHasOneInKana.
106. Line 429, `SoundButton`, removed call to runtime/EffectsKt::LaunchedEffect. KILLED by PracticeScreenTest.whileTheLinePlaysItsRingFillsOverTheLinesLength.
107. Line 430, `invokeSuspend`, Replaced long subtraction with addition. KILLED by PracticeScreenTest.whileTheLinePlaysItsRingFillsOverTheLinesLength.
108. Line 430, `invokeSuspend`, negated conditional. KILLED by PracticeScreenTest.whileTheLinePlaysItsRingFillsOverTheLinesLength.
109. Line 430, `invokeSuspend`, negated conditional. KILLED by PracticeScreenTest.whileTheLinePlaysItsRingFillsOverTheLinesLength.
110. Line 430, `invokeSuspend`, negated conditional. KILLED by PracticeScreenTest.whileTheLinePlaysItsRingFillsOverTheLinesLength.
111. Line 434, `SoundButton`, negated conditional. KILLED by PracticeScreenTest.whileTheLinePlaysItsRingFillsOverTheLinesLength.
112. Line 434, `SoundButton`, removed call to material3/ProgressIndicatorKt::CircularProgressIndicat. KILLED by PracticeScreenTest.whileTheLinePlaysItsRingFillsOverTheLinesLength.
113. Line 434, `SoundButton$lambda$2$0$0`, float return with 0.0f for PracticeScreenKt::SoundButton$lamb. KILLED by PracticeScreenTest.whileTheLinePlaysItsRingFillsOverTheLinesLength.
114. Line 492, `gradeColors`, negated conditional. KILLED by PracticeScreenTest.aTurnedCardOffersEachGradeInTheDarkToo.
115. Line 493, `gradeColors`, negated conditional. KILLED by PracticeScreenTest.aTurnedCardOffersEachGradeInTheDarkToo.
116. Line 494, `gradeColors`, negated conditional. KILLED by PracticeScreenTest.aTurnedCardOffersEachGradeInTheDarkToo.
117. Line 495, `gradeColors`, negated conditional. KILLED by PracticeScreenTest.aTurnedCardOffersEachGradeInTheDarkToo.
118. Line 517, `waitText`, changed conditional boundary. KILLED by PracticeSessionTest.howLongALineWaitsIsWrittenShortInMinutesHoursDaysMonthsOrYears.
119. Line 518, `waitText`, changed conditional boundary. KILLED by PracticeSessionTest.howLongALineWaitsIsWrittenShortInMinutesHoursDaysMonthsOrYears.
120. Line 520, `waitText`, changed conditional boundary. KILLED by PracticeSessionTest.howLongALineWaitsIsWrittenShortInMinutesHoursDaysMonthsOrYears.
121. Lines 501 to 504, `GradeLabel`, removed call to material3/TextKt::Text-Nvy7gAk. KILLED by PracticeScreenTest.aTurnedCardOffersEachGradeInTheDarkToo.
122. Lines 546 to 549, `Done$lambda$0$1$0`, removed call to ComponentsKt::CoverArt-942rkJo. KILLED by PracticeScreenTest.whenDoneItOffersTheMusicThatPlayedBeforeUnlessPracticeLeftOffThere.
123. Lines 466 to 469, `SongChip`, removed call to ComponentsKt::CoverArt-942rkJo. KILLED by PracticeScreenTest.aLinePlayedHasNoRingAroundItsButton.

#### Rows rewritten (4)

124. Line 109, `invokeSuspend`, negated conditional. The effect that cleared the side being set is gone. `remember(optionsOpen)` now starts it clear. Test: CardTypesPanelTest.aSideBeingSetShowsOnTheCardOnlyWhileTheOptionsAreOpenAndANewCardPutsThemAway.
125. Line 109, `PracticeScreen`, removed call to runtime/EffectsKt::LaunchedEffect. The effect that cleared the side being set is gone. `remember(optionsOpen)` now starts it clear. Test: CardTypesPanelTest.aSideBeingSetShowsOnTheCardOnlyWhileTheOptionsAreOpenAndANewCardPutsThemAway.
126. Line 109, `invokeSuspend`, removed call to PracticeScreenKt::access$PracticeScreen$lambda$6. The effect that cleared the side being set is gone. `remember(optionsOpen)` now starts it clear. Test: CardTypesPanelTest.aSideBeingSetShowsOnTheCardOnlyWhileTheOptionsAreOpenAndANewCardPutsThemAway.
127. Line 123, `PracticeScreen$lambda$11`, changed conditional boundary. `practice.total > 0 &&` is gone: a card on screen is always counted. Test: PracticeScreenTest.theProgressShowsOnlyWhileThereIsACard.

#### Rows excluded (12)

128. Line 185, `CaughtUp`, removed call to material3/IconKt::Icon-ww6aTOc. The check beside All caught up. Its words stay in scope.
129. Line 276, `CardFace`, removed call to material3/DividerKt::HorizontalDivider-9IZ8Weo. The rule between a card's sides.
130. Line 296, `Grades`, changed conditional boundary. Equivalent: no theme's surface is exactly halfway between dark and light, so dark or light text there are both right.
131. Line 454, `Bars-kHDZbjc`, changed conditional boundary. The bars that move while a line plays. Its label and its stop tap stay in scope.
132. Line 454, `Bars-kHDZbjc`, negated conditional. As above.
133. Line 455, `Bars-kHDZbjc`, Replaced integer multiplication with division. As above.
134. Line 455, `Bars_kHDZbjc$lambda$0$0$0`, float return with 0.0f for PracticeScreenKt::Bars_kHDZbjc$lam. As above.
135. Line 456, `Bars-kHDZbjc`, removed call to foundation/layout/BoxKt::Box. As above.
136. Lines 546 to 549, `Done$lambda$0$1$0`, removed call to ComponentsKt::AppIcon-ww6aTOc. The play glyph beside the song to go back to. Its words and tap stay in scope.
137. Lines 528 to 531, `Done`, removed call to foundation/layout/SpacerKt::Spacer. The check beside the count done, and the spaces that center it.
138. Lines 528 to 531, `Done`, removed call to foundation/layout/SpacerKt::Spacer. The check beside the count done, and the spaces that center it.
139. Lines 528 to 531, `Done`, removed call to material3/IconKt::Icon-ww6aTOc. The check beside the count done, and the spaces that center it.

#### Rows not done (10)

140. Line 197, `Card`, Replaced bitwise AND with OR. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
141. Line 197, `Card`, Replaced bitwise AND with OR. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
142. Line 197, `Card`, Replaced bitwise AND with OR. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
143. Line 198, `Card`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
144. Line 280, `ComeBackOffer`, negated conditional. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill.
145. Line 445, `SoundButton`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
146. Line 507, `GradeLabel`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
147. Line 558, `Done`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
148. Lines 421 to 422, `AppLoading`, removed call to foundation/ImageKt::Image-5h-nEew. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill.
149. Lines 421 to 422, `AppLoading`, removed call to material3/ProgressIndicatorKt::CircularProgressIndicat. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill.

### CrosstuneScreen.kt

The ledger has 130 rows (the brief said one fewer). Line numbers below are the ledger's. caught already: 21, bounded: 0, killed: 46, rewritten: 2, excluded: 13, not done: 48.

#### Rows caught already (21)

150. Line 547, `invokeSuspend`, negated conditional. CrosstuneScreenReach run: KILLED by TvTest.onATvBackLandsOnTheWordsButtonThatOpenedAScreenNotOnSettingsPassedBefore. Measured again on 9a5cf1b in the Rest2 run: KILLED by TvTest.onATvBackLandsOnTheWordsButtonThatOpenedAScreenNotOnSettingsPassedBefore (head line 546).
151. Line 551, `invokeSuspend`, negated conditional. CrosstuneScreenReach run: KILLED by TvTest.onATvBackFromAStationsPlayerGoesStraightToTheBarNotByWhatMainWasLeftOn. Measured again on 1a914b4 in the Rest run: KILLED by TvTest.
152. Line 688, `buildLabel`, return value with "" for CrosstuneScreenKt::buildLabel. CrosstuneScreenReach run: KILLED by MainActivityTest.twoAppsWithOneNameAreToldApartInChooseApp. Measured again on 1a914b4 in the Rest run: KILLED by MainActivityTest.
153. Line 1062, `Handoff$lambda$0$0$1`, removed call to ComponentsKt::CoverArt-942rkJo. CrosstuneScreenReach run: KILLED by MainActivityTest.theHandoffKeepsTheCoverAndArtistVisibleAndAnnouncesWhereItWillOpen. Last run: KILLED by MainScreenTest.aLinkHandedOnShowsItsSongWhereItGoesAndIsReadOutOnItsWay.
154. Line 1069, `Handoff$lambda$0$0$1`, negated conditional. CrosstuneScreenReach run: KILLED by MainActivityTest.theHandoffKeepsTheCoverAndArtistVisibleAndAnnouncesWhereItWillOpen. Last run: KILLED by MainScreenTest.aLinkHandedOnShowsItsSongWhereItGoesAndIsReadOutOnItsWay.
155. Line 1069, `Handoff$lambda$0$0$1`, negated conditional. CrosstuneScreenReach run: KILLED by MainActivityTest.theHandoffKeepsTheCoverAndArtistVisibleAndAnnouncesWhereItWillOpen. Last run: KILLED by MainScreenTest.aLinkHandedOnShowsItsSongWhereItGoesAndIsReadOutOnItsWay.
156. Line 1070, `Handoff$lambda$0$0$1`, removed call to material3/TextKt::Text-Nvy7gAk. CrosstuneScreenReach run: KILLED by MainActivityTest.theHandoffKeepsTheCoverAndArtistVisibleAndAnnouncesWhereItWillOpen. Last run: KILLED by MainScreenTest.aLinkHandedOnShowsItsSongWhereItGoesAndIsReadOutOnItsWay.
157. Line 1082, `Handoff$lambda$0`, removed call to material3/ProgressIndicatorKt::LinearProgressIndicator. CrosstuneScreenReach run: KILLED by MainActivityTest.theHandoffKeepsTheCoverAndArtistVisibleAndAnnouncesWhereItWillOpen. Last run: KILLED by MainScreenTest.aLinkHandedOnShowsItsSongWhereItGoesAndIsReadOutOnItsWay.
158. Line 1099, `Handoff$lambda$0$0$2$0`, removed call to ui/semantics/SemanticsPropertiesKt::setLiveRegion-hR3w. CrosstuneScreenReach run: KILLED by MainActivityTest.theHandoffKeepsTheCoverAndArtistVisibleAndAnnouncesWhereItWillOpen. Last run: KILLED by MainScreenTest.aLinkHandedOnShowsItsSongWhereItGoesAndIsReadOutOnItsWay.
159. Line 1242, `LinkField$lambda$13$0`, negated conditional. CrosstuneScreenReach run: KILLED by TvTest.onAPhoneTheLinkFieldTakesTypingAndKeysAsEver. Last run: KILLED by MainScreenTest.aLinkLookedUpPutsTheKeyboardAwayAndTakesTheCursorOutOfTheField.
160. Line 1254, `invoke-ZmokQxo`, negated conditional. CrosstuneScreenReach run: KILLED by TvTest.onATvLeftAndRightReachTheLinkFieldsButtons. Measured again on 1a914b4 in the Rest run: KILLED by TvTest.
161. Line 1264, `invoke-ZmokQxo`, negated conditional. CrosstuneScreenReach run: KILLED by TvTest.onATvTheKeyboardShowsOnlyOnceTheLinkFieldIsPressed. Measured again on 9a5cf1b in the Rest2 run: KILLED by TvTest.onATvTheKeyboardShowsOnlyOnceTheLinkFieldIsPressed (head line 1265).
162. Line 1473, `ResultCard`, negated conditional. KILLED by CardButtonsLayoutTest.rightToLeftTheAppIsAtTheOtherEnd in the first all-lines run (CrosstuneScreenAll1) and in FinalAll. TIMED_OUT in FinalHead (head line 1471), which PIT counts as detected.
163. Line 1473, `ResultCard`, negated conditional. KILLED by CardButtonsLayoutTest.rightToLeftTheAppIsAtTheOtherEnd in the first all-lines run (CrosstuneScreenAll1) and in FinalAll. TIMED_OUT in FinalHead (head line 1471), which PIT counts as detected.
164. Line 1853, `PlayButton$lambda$0$0`, negated conditional. CrosstuneScreenReach run: KILLED by MainActivityTest.aLongPlaylistPlaysThroughInQueuesOfWhatYouTubeTakes. Last run: KILLED by MainScreenTest.aSongListsFloatingButtonWaitsForItsOwnToScrollAwayAndItsLastSongScrollsClearOfIt.
165. Line 1864, `QueueProgress$lambda$1`, return value with null for CrosstuneScreenKt::QueueProgress$l. CrosstuneScreenReach run: detected (1862:TIME:). Last run: KILLED by MainScreenTest.playAllSaysHowFarItGotAndKeepsItsLastCountWhileItFades.
166. Line 1865, `invokeSuspend`, negated conditional. CrosstuneScreenReach run: detected (1863:TIME:). Last run: KILLED by MainScreenTest.playAllSaysHowFarItGotAndKeepsItsLastCountWhileItFades.
167. Line 1868, `QueueProgress$lambda$4$0$0$0`, Replaced float division with multiplication. CrosstuneScreenReach run: KILLED by MainActivityTest.aLongPlaylistPlaysThroughInQueuesOfWhatYouTubeTakes. Last run: KILLED by MainScreenTest.playAllSaysHowFarItGotAndKeepsItsLastCountWhileItFades.
168. Line 1868, `QueueProgress$lambda$4$0$0$0`, float return with 0.0f for CrosstuneScreenKt::QueueProgress$l. First run: KILLED by MainActivityTest at line 1866. Last run: KILLED by MainScreenTest.
169. Line 1985, `HistorySection$lambda$8$3`, negated conditional. CrosstuneScreenReach run: KILLED by MainActivityTest.evenOneRecentSongCanBeSearchedAndBackClosesTheSearch. Measured again on 9a5cf1b in the Rest2 run: KILLED by MainActivityTest.evenOneRecentSongCanBeSearchedAndBackClosesTheSearch (head line 1984).
170. Line 2170, `PlaylistSongs$lambda$2`, negated conditional. CrosstuneScreenReach run: KILLED by ListeningTest.songsLikeOneAreAPlaylistOfThoseInTheCatalogue. Last run: KILLED by MainScreenTest.anAlbumsSongsAreNumberedFromOneAndAPlaylistsShowTheirCovers.

#### Rows killed (46)

171. Line 817, `MainScreen$lambda$3`, boolean return with false for CrosstuneScreenKt::MainScreen$l. KILLED by MainScreenTest.aSongListsFloatingButtonWaitsForItsOwnToScrollAwayAndItsLastSongScrollsClearOfIt.
172. Line 882, `MainScreen$lambda$13$2`, removed call to foundation/layout/SpacerKt::Spacer. KILLED by MainScreenTest.aSongListsFloatingButtonWaitsForItsOwnToScrollAwayAndItsLastSongScrollsClearOfIt.
173. Line 1155, `LinkField$lambda$0$0`, negated conditional. KILLED by MainScreenTest.aLinkLookedUpPutsTheKeyboardAwayAndTakesTheCursorOutOfTheField.
174. Line 1155, `LinkField$lambda$0$0`, removed call to ui/platform/SoftwareKeyboardController::hide. KILLED by MainScreenTest.aLinkLookedUpPutsTheKeyboardAwayAndTakesTheCursorOutOfTheField.
175. Line 1156, `LinkField$lambda$0$0`, removed call to ui/focus/FocusManager::clearFocus$default. KILLED by MainScreenTest.aLinkLookedUpPutsTheKeyboardAwayAndTakesTheCursorOutOfTheField.
176. Line 1182, `LinkField`, negated conditional. KILLED by MainScreenTest.onATvTheLinkFieldIsRingedWhileTheRemoteIsOnItAndTypedInOnceItsLetGo.
177. Line 1182, `LinkField`, negated conditional. KILLED by MainScreenTest.onATvTheLinkFieldIsRingedWhileTheRemoteIsOnItAndTypedInOnceItsLetGo.
178. Line 1248, `invoke-ZmokQxo`, negated conditional. KILLED by MainScreenTest.onATvTheLinkFieldIsRingedWhileTheRemoteIsOnItAndTypedInOnceItsLetGo.
179. Line 1268, `invoke-ZmokQxo`, negated conditional. KILLED by MainScreenTest.onATvTheLinkFieldIsRingedWhileTheRemoteIsOnItAndTypedInOnceItsLetGo.
180. Line 1321, `SongSearchSheet$lambda$2`, negated conditional. KILLED by MainScreenTest.aNameSearchedListsEachSongWithItsCoverAndSingerAndMarksChatGptsPicks.
181. Line 1321, `SongSearchSheet$lambda$2`, removed call to material3/ProgressIndicatorKt::LinearProgressIndicator. KILLED by MainScreenTest.aNameSearchedListsEachSongWithItsCoverAndSingerAndMarksChatGptsPicks.
182. Line 1343, `SongSearchSheet$lambda$2`, removed call to ComponentsKt::CoverArt-942rkJo. KILLED by MainScreenTest.aNameSearchedListsEachSongWithItsCoverAndSingerAndMarksChatGptsPicks.
183. Line 1347, `SongSearchSheet$lambda$2`, removed call to material3/TextKt::Text-Nvy7gAk. KILLED by MainScreenTest.aNameSearchedListsEachSongWithItsCoverAndSingerAndMarksChatGptsPicks.
184. Line 1349, `SongSearchSheet$lambda$2`, negated conditional. KILLED by MainScreenTest.aNameSearchedListsEachSongWithItsCoverAndSingerAndMarksChatGptsPicks.
185. Line 1390, `ErrorCard$lambda$0$0`, removed call to ui/semantics/SemanticsPropertiesKt::setLiveRegion-hR3w. KILLED by MainScreenTest.aLinkThatFailsIsReadOutAsItFails.
186. Line 1537, `ResultCard$lambda$2$2`, removed call to CrosstuneScreenKt::DestinationIcon-6a0pyJM. KILLED by MainScreenTest.aSongNotWhereItGoesShowsThatAppsIconBesideSayingSo.
187. Line 1850, `PlayButton$lambda$0$1`, removed call to CrosstuneScreenKt::DestinationIcon-6a0pyJM. KILLED by MainScreenTest.theFloatingButtonPlaysWithItsAppsIconOnlyWhileItCan (now line 1852).
188. Line 1865, `invokeSuspend`, removed call to CrosstuneScreenKt::access$QueueProgress$lambda$2. KILLED by MainScreenTest.playAllSaysHowFarItGotAndKeepsItsLastCountWhileItFades.
189. Line 1866, `QueueProgress`, negated conditional. KILLED by MainScreenTest.playAllSaysHowFarItGotAndKeepsItsLastCountWhileItFades.
190. Line 1942, `HistorySection$lambda$7$0`, negated conditional. KILLED by MainScreenTest.closingTheRecentSearchPutsTheKeyboardAwayAndTakesTheCursorWithIt.
191. Line 1942, `HistorySection$lambda$7$0`, removed call to ui/platform/SoftwareKeyboardController::hide. KILLED by MainScreenTest.closingTheRecentSearchPutsTheKeyboardAwayAndTakesTheCursorWithIt.
192. Line 1943, `HistorySection$lambda$7$0`, removed call to ui/focus/FocusManager::clearFocus$default. KILLED by MainScreenTest.closingTheRecentSearchPutsTheKeyboardAwayAndTakesTheCursorWithIt.
193. Line 1974, `HistorySection$lambda$8$1`, removed call to runtime/EffectsKt::LaunchedEffect. KILLED by MainScreenTest.closingTheRecentSearchPutsTheKeyboardAwayAndTakesTheCursorWithIt.
194. Line 2054, `HistoryRow$lambda$2$1$0$0`, boolean return with false for CrosstuneScreenKt::HistoryRow$l. KILLED by MainScreenTest.aRecentRowShowsItsCoverSaysWhenItsNotASongAndCanBeRemovedWithoutASwipe.
195. Line 2058, `HistoryRow$lambda$2`, removed call to ComponentsKt::CoverArt-942rkJo. KILLED by MainScreenTest.aRecentRowShowsItsCoverSaysWhenItsNotASongAndCanBeRemovedWithoutASwipe.
196. Line 2157, `PlaylistSongs$lambda$2`, negated conditional. KILLED by MainScreenTest.anAlbumsSongsAreNumberedFromOneAndAPlaylistsShowTheirCovers.
197. Line 2157, `PlaylistSongs$lambda$2`, negated conditional. KILLED by MainScreenTest.anAlbumsSongsAreNumberedFromOneAndAPlaylistsShowTheirCovers.
198. Line 2157, `PlaylistSongs$lambda$2`, negated conditional. KILLED by MainScreenTest.anAlbumsSongsAreNumberedFromOneAndAPlaylistsShowTheirCovers.
199. Line 2163, `PlaylistSongs$lambda$2`, removed call to material3/TextKt::Text-Nvy7gAk. KILLED by MainScreenTest.anAlbumsSongsAreNumberedFromOneAndAPlaylistsShowTheirCovers.
200. Line 2164, `PlaylistSongs$lambda$2`, Replaced integer addition with subtraction. KILLED by MainScreenTest.anAlbumsSongsAreNumberedFromOneAndAPlaylistsShowTheirCovers.
201. Line 2182, `PlaylistSongs$lambda$2`, removed call to ComponentsKt::AppIcon-ww6aTOc. KILLED by MainScreenTest.anAlbumsSongsAreNumberedFromOneAndAPlaylistsShowTheirCovers.
202. Line 2201, `shortList`, changed conditional boundary. KILLED by MainScreenTest.aMenuOfAppsIsShortOnlyWhenSomeAreLeftOut.
203. Line 2217, `MoreChoice`, removed call to material3/AndroidMenu_androidKt::DropdownMenuItem. KILLED by MainScreenTest.theAppsMenuListsThoseOnThePhoneThenMoreForTheRest.
204. Line 2218, `lambda__809978783$lambda$0`, removed call to material3/TextKt::Text-Nvy7gAk. KILLED by MainScreenTest.theAppsMenuListsThoseOnThePhoneThenMoreForTheRest.
205. Line 2241, `DestinationIcon-6a0pyJM`, negated conditional. Head line 2240, `app?.let`. KILLED by MainScreenTest.anAppOnThePhoneShowsItsOwnIconNotTheServicesLogo (commit 9a5cf1b, Icon run).
206. Line 2255, `DestinationIcon-6a0pyJM`, negated conditional. KILLED by MainScreenTest (line 2254, the letter tile). These two survived the first run; a third mutant there was already caught.
207. Line 2255, `DestinationIcon-6a0pyJM`, negated conditional. KILLED by MainScreenTest (line 2254, the letter tile). These two survived the first run; a third mutant there was already caught.
208. Line 2272, `DestinationPicker$lambda$1`, negated conditional. KILLED by MainScreenTest.theAppPickerSaysWhatItsFor.
209. Line 2274, `DestinationPicker$lambda$1`, removed call to ComponentsKt::CoverArt-942rkJo. KILLED by MainScreenTest.theAppPickerSaysWhatItsFor.
210. Line 2276, `DestinationPicker$lambda$1`, removed call to material3/TextKt::Text-Nvy7gAk. KILLED by MainScreenTest.theAppPickerSaysWhatItsFor.
211. Line 2277, `DestinationPicker$lambda$1`, negated conditional. KILLED by MainScreenTest.theAppPickerSaysWhatItsFor.
212. Line 2277, `DestinationPicker$lambda$1`, removed call to material3/TextKt::Text-Nvy7gAk. KILLED by MainScreenTest.theAppPickerSaysWhatItsFor.
213. Line 2354, `NotFoundDialog$lambda$2`, removed call to CrosstuneScreenKt::DestinationIcon-6a0pyJM. KILLED by MainScreenTest.aSongMissingFromItsAppIsOfferedByThatAppsIconAndName.
214. Line 2355, `NotFoundDialog$lambda$3`, removed call to material3/TextKt::Text-Nvy7gAk. KILLED by MainScreenTest.aSongMissingFromItsAppIsOfferedByThatAppsIconAndName.
215. Line 2377, `PracticeButton$lambda$0`, changed conditional boundary. Head line 2390, the practice badge. KILLED by MainScreenTest.practiceShowsHowManyAreDueInABadgeAndNoneWhenNoneAre.
216. Line 2377, `PracticeButton$lambda$0$0`, removed call to material3/TextKt::Text-Nvy7gAk. Head line 2390, the badge's count. KILLED by MainScreenTest.practiceShowsHowManyAreDueInABadgeAndNoneWhenNoneAre.

#### Rows rewritten (2)

217. Line 1849, `PlayButton$lambda$0$2$0`, negated conditional. Bug fix: the floating Play all button had no label for a screen reader. The label is now on the button. Tests: MainScreenTest.aSongListsFloatingButtonWaitsForItsOwnToScrollAwayAndItsLastSongScrollsClearOfIt and MainScreenTest.theFloatingButtonPlaysWithItsAppsIconOnlyWhileItCan. The new check in its place is TIMED_OUT in PIT; by hand, that mutant fails MainScreenTest at once.
218. Line 1993, `HistorySection`, changed conditional boundary. The filter of empty words is gone: an empty word is in every row. Test: MainScreenTest.recentIsSearchedWordByWordWhateverTheSpacesBetweenThem.

#### Rows excluded (13)

219. Line 238, `_init_$lambda$37`, boolean return with true for ScreenActions::_init_$lambda$37. A stand-in for a screen drawn without the app. MainActivity always passes its own.
220. Line 240, `_init_$lambda$39`, boolean return with true for ScreenActions::_init_$lambda$39. As above.
221. Line 1325, `lambda_603765026$lambda$0`, removed call to ComponentsKt::AppIcon-ww6aTOc. The glyph beside Make a playlist. Its words stay in scope.
222. Line 1538, `ResultCard$lambda$2$2`, removed call to foundation/layout/BoxKt::Box. The line across the icon of an app a song is missing from. The icon and the words that say so stay in scope.
223. Line 1964, `lambda__521640490$lambda$0`, removed call to ComponentsKt::AppIcon-ww6aTOc. The glyph in the Recent search. Its words stay in scope.
224. Line 2035, `HistoryRow$lambda$0`, negated conditional. What shows under a Recent row only while it is swiped away. The removal stays in scope.
225. Line 2035, `HistoryRow$lambda$0`, removed call to CrosstuneScreenKt::RemoveBackground. What shows under a Recent row only while it is swiped away. The removal stays in scope.
226. Line 2093, `HistoryRow$lambda$2$2$3`, removed call to ComponentsKt::AppIcon-ww6aTOc. The play glyph on a Recent row's button, which says what it opens.
227. Line 2109, `RemoveBackground`, negated conditional. What shows under a swiped row, as above.
228. Line 2111, `RemoveBackground`, removed call to ComponentsKt::AppIcon-ww6aTOc. As above.
229. Line 2131, `lambda_1205451222$lambda$0`, removed call to ComponentsKt::AppIcon-ww6aTOc. The glyph beside an album's Play all. Its words stay in scope.
230. Line 2219, `lambda__1712586204$lambda$0`, removed call to ComponentsKt::AppIcon-ww6aTOc. The glyph beside More. Its words stay in scope.
231. Line 2302, `DestinationPicker$lambda$1`, removed call to ComponentsKt::AppIcon-ww6aTOc. The glyph beside More in the app picker. Its words stay in scope.

#### Rows not done (48)

232. Line 0, `DefaultDestinationMenu$lambda$5`, removed call to foundation/layout/SpacerKt::Spacer. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DefaultDestinationMenu)
233. Line 1317, `SongSearchSheet$lambda$2`, removed call to material3/ProgressIndicatorKt::LinearProgressIndicator. The code changed before my base: the line now calls Waiting, so there is no such call to remove.
234. Line 1317, `SongSearchSheet$lambda$2$0$0$0`, removed call to ui/semantics/SemanticsPropertiesKt::setLiveRegion-hR3w. The code changed before my base: the line now calls Waiting, so there is no such call to remove.
235. Line 1780, `KeepOffline`, negated conditional. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (KeepOffline)
236. Line 1811, `mainAction`, return value with null for CrosstuneScreenKt::mainAction. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (mainAction)
237. Line 1814, `mainAction`, negated conditional. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (mainAction)
238. Line 1858, `PlayButton`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
239. Line 1868, `QueueProgress$lambda$4`, removed call to material3/ProgressIndicatorKt::LinearProgressIndicator. The code changed before my base: the bar is now drawn by Waiting. Its removal at line 1866 is KILLED by MainScreenTest.
240. Line 1868, `QueueProgress$lambda$4$0$1$0`, removed call to ui/semantics/SemanticsPropertiesKt::setLiveRegion-hR3w. As above.
241. Line 1886, `DestinationChip`, negated conditional. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DestinationChip)
242. Line 1929, `ToolAction`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
243. Line 1984, `DefaultDestinationMenu$lambda$5`, removed call to ComponentsKt::AppIcon-ww6aTOc. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DefaultDestinationMenu)
244. Line 2033, `HistoryRow`, Replaced bitwise OR with AND. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
245. Line 2098, `HistoryRow`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
246. Line 2113, `RemoveBackground`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
247. Line 2206, `DefaultDestinationMenu$lambda$5$0$2`, boolean return with false for CrosstuneScreenKt::DefaultDesti. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DefaultDestinationMenu)
248. Line 2206, `DefaultDestinationMenu$lambda$5$0$2`, boolean return with true for CrosstuneScreenKt::DefaultDestin. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DefaultDestinationMenu)
249. Line 2207, `DefaultDestinationMenu$lambda$5$0$5`, negated conditional. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DefaultDestinationMenu)
250. Line 2209, `MenuChoice$lambda$1`, negated conditional. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DefaultDestinationMenu, MenuChoice)
251. Line 2209, `DefaultDestinationMenu$lambda$5$0$5$1$1$0`, removed call to CrosstuneScreenKt::DefaultDestinationMenu$lambda$2. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DefaultDestinationMenu, MenuChoice)
252. Line 2209, `DefaultDestinationMenu$lambda$5`, removed call to CrosstuneScreenKt::DestinationIcon-6a0pyJM. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DefaultDestinationMenu, MenuChoice)
253. Line 2211, `DefaultDestinationMenu$lambda$5$0$5`, negated conditional. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DefaultDestinationMenu)
254. Line 2211, `DefaultDestinationMenu$lambda$5$0$4$0`, removed call to CrosstuneScreenKt::DefaultDestinationMenu$lambda$2. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DefaultDestinationMenu)
255. Line 2211, `DefaultDestinationMenu$lambda$5$0$5$2$0`, removed call to CrosstuneScreenKt::DefaultDestinationMenu$lambda$5$0$3. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DefaultDestinationMenu)
256. Line 2211, `DefaultDestinationMenu$lambda$5$0$5`, removed call to CrosstuneScreenKt::MoreChoice. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DefaultDestinationMenu)
257. Lines 1558 to 1560, `ResultCard`, changed conditional boundary. The code moved before my base: these calls are now in MainButton, not inlined in ResultCard. There is no such mutant in ResultCard on this head.
258. Lines 1558 to 1560, `ResultCard$lambda$2$5$0`, removed call to foundation/layout/SpacerKt::Spacer. The code moved before my base: these calls are now in MainButton, not inlined in ResultCard. There is no such mutant in ResultCard on this head.
259. Lines 1558 to 1560, `ResultCard$lambda$2$5$0`, removed call to ComponentsKt::AppIcon-ww6aTOc. The code moved before my base: these calls are now in MainButton, not inlined in ResultCard. There is no such mutant in ResultCard on this head.
260. Lines 1558 to 1560, `ResultCard$lambda$2$4$2`, removed call to CrosstuneScreenKt::DestinationIcon-6a0pyJM. The code moved before my base: these calls are now in MainButton, not inlined in ResultCard. There is no such mutant in ResultCard on this head.
261. Lines 1805 to 1807, `mainAction`, Replaced bitwise OR with AND. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (mainAction)
262. Lines 1805 to 1807, `mainAction`, return value with null for CrosstuneScreenKt::mainAction. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (mainAction)
263. Lines 2020 to 2022, `HistoryRow`, Replaced bitwise AND with OR. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
264. Lines 2020 to 2022, `HistoryRow`, Replaced bitwise AND with OR. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
265. Lines 2020 to 2022, `HistoryRow`, Replaced bitwise AND with OR. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
266. Lines 2020 to 2022, `HistoryRow`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
267. Lines 2020 to 2022, `HistoryRow`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
268. Lines 2020 to 2022, `HistoryRow`, negated conditional. The ledger puts it on a parameter list or a closing brace, where Compose adds its own bookkeeping. PIT makes no such mutant there on this head (not in the first run, not in the last).
269. Lines 1874 to 1876, `DestinationChip$lambda$3$6$1$1`, negated conditional. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DestinationChip)
270. Lines 1874 to 1876, `DestinationChip$lambda$3$6`, negated conditional. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DestinationChip)
271. Lines 1874 to 1876, `DestinationChip$lambda$3$6`, negated conditional. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DestinationChip)
272. Lines 1874 to 1876, `DestinationChip$lambda$3$6$1$0$0`, removed call to ui/semantics/SemanticsPropertiesKt::setSelected. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DestinationChip)
273. Lines 1874 to 1876, `DestinationChip$lambda$3$5$0`, removed call to CrosstuneScreenKt::DestinationChip$lambda$2. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DestinationChip)
274. Lines 1874 to 1876, `DestinationChip$lambda$3$6$1$2$0`, removed call to CrosstuneScreenKt::DestinationChip$lambda$2. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DestinationChip)
275. Lines 1874 to 1876, `DestinationChip$lambda$3$6$2$0`, removed call to CrosstuneScreenKt::DestinationChip$lambda$3$4. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DestinationChip)
276. Lines 1874 to 1876, `DestinationChip$lambda$3$6$1$3`, removed call to CrosstuneScreenKt::DestinationIcon-6a0pyJM. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DestinationChip)
277. Lines 1874 to 1876, `DestinationChip$lambda$3$6`, removed call to CrosstuneScreenKt::MoreChoice. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DestinationChip)
278. Lines 1874 to 1876, `DestinationChip$lambda$3$3`, boolean return with false for CrosstuneScreenKt::DestinationC. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DestinationChip)
279. Lines 1874 to 1876, `DestinationChip$lambda$3$3`, boolean return with true for CrosstuneScreenKt::DestinationCh. The function is gone from this head: an earlier commit removed it, so there is no mutant to kill. (DestinationChip)

## PIT numbers

PIT counts TIMED_OUT and MEMORY_ERROR as detected. Each run below passed `-PmutateTests=` and followed `./gradlew --stop`.

280. FinalHead, on the head 9a5cf1b, all lines of the 4 files (3483 lines), 15 test classes: Generated 1380, Killed 994 (72%), no coverage 119, test strength 79%, line coverage 6509/6881 (95%), 2759 s, rc=0. No ledger row's mutant survives in it. The lists above call it "the last run".
281. Per file in FinalHead:
    a. `CardTypesPanel.kt`: 166 KILLED.
    b. `CrosstuneScreen.kt`: 544 KILLED, 8 TIMED_OUT, 248 SURVIVED, 119 NO_COVERAGE. The survivors and the mutants with no coverage are on lines outside the ledger. Most of the lines with no coverage are reached only by `MainActivityTest` or `TvTest`, which this run did not hold.
    c. `PracticeList.kt`: 41 KILLED, 5 SURVIVED (outside the ledger).
    d. `PracticeScreen.kt`: 232 KILLED, 2 MEMORY_ERROR, 1 TIMED_OUT, 14 SURVIVED (outside the ledger).
282. FinalAll, on 1a914b4, the same lines and classes: Generated 1380, Killed 989 (72%), no coverage 120, test strength 78%, line coverage 6507/6881 (95%), 2567 s, rc=0. The head changes only `MainScreenTest.kt` after 1a914b4.
283. Rest, on 1a914b4, PracticeList 119 and CrosstuneScreen 549, 687, 1255, 1321 and 1551, with `MainActivityTest` and `TvTest`: Generated 9, Killed 9, 150 s, rc=0.
284. Icon, on 9a5cf1b, CrosstuneScreen 2238 to 2240, with `MainScreenTest`, `IconLettersTest` and `MainActivityTest`: Generated 6, Killed 6, 120 s, rc=0. `anAppOnThePhoneShowsItsOwnIconNotTheServicesLogo` killed 5, `aSiteWithNoIconOfItsOwnGetsItsFirstLetterOnATile` killed 1.
285. Rest2, on 9a5cf1b, CrosstuneScreen 545, 546, 1265, 1983 and 1984, with `MainActivityTest` and `TvTest`: Generated 6, Killed 5 (83%), 170 s, rc=0.
    a. 546, 1265 ×2 and 1984: KILLED (ledger rows 547, 1264 and 1985).
    b. 545: TIMED_OUT. It is not a ledger row.
    c. 1983 negated conditional (`HistorySection`, the close or search glyph): SURVIVED with all three classes that reach it (`MainScreenTest` in FinalAll, `MainActivityTest` and `TvTest` here). It is not a ledger row. It picks which of two glyphs shows. The content description on the same button is chosen by line 1984, which is killed. I left it as it is.
286. The base runs, on dfae77b before my changes: `PracticeList`, `CardTypesPanel`, `PracticeScreen`, `CrosstuneScreenReach` (the ledger's lines with every class that reaches them, `MainActivityTest` and `TvTest` included) and `CrosstuneScreenAll1` (all lines, fewer classes). "Caught already" above means one of these runs detected the row's mutant before any change of mine.

## Commands and results

287. `/root/.cache/agent-cache/crosstune-mutants/pit.sh NAME LINESFILE TESTS`. It runs `./gradlew --stop`, then `./gradlew --build-cache --configuration-cache :app:pitestDebug -PmutateLines=LINESFILE -PmutateTests=TESTS`. The script, its logs and the line files are outside the checkout. All runs above ended with rc=0.
288. `./gradlew --build-cache --continue :app:testDebugUnitTest --tests '*.CardLayerTest' --tests '*.CardTypesPanelTest' --tests '*.FlashcardsTest' --tests '*.MainScreenTest' --tests '*.PracticeReachTest' --tests '*.PracticeScreenTest' --tests '*.PracticeSessionTest' :app:detekt :pitest-changed-lines:test`, on 9a5cf1b:
    a. CardLayerTest 3, CardTypesPanelTest 23, FlashcardsTest 40, MainScreenTest 21, PracticeReachTest 13, PracticeScreenTest 36, PracticeSessionTest 7: all pass, 0 failures, 0 errors, 0 skipped.
    b. `:pitest-changed-lines:test`: ChangedLinesFactoryTest 28 and GeneratedCodeTest 34 pass. Gradle took it UP-TO-DATE from the run on 1a914b4; the tool did not change after that.
    c. `:app:detekt`: FAILED, with the one `LyricsFinder.kt` finding in "Setup problem". No finding on my files. The detekt baseline was not changed.
289. Hand mutations, in a worktree outside the checkout, to check a new test before PIT: 12 changes in `CrosstuneScreen.kt` (for example the TV check, the badge, the floating button's text and its null check, and the app icon). `MainScreenTest` failed on each. For example, `app.takeIf { it == null }?.let` in `DestinationIcon` fails `anAppOnThePhoneShowsItsOwnIconNotTheServicesLogo` with "expected:<-16711936> but was:<-1>".
290. Not run, as the brief says: the full `:app:ci`. Kover's line gate was therefore not run here. Every mutant on the app lines I changed is KILLED in FinalHead (`CrosstuneScreen.kt` 1845 to 1853, `PracticeScreen.kt` 109 and 123). Three changed lines have no mutant (`CrosstuneScreen.kt` 1992, `PracticeScreen.kt` 108 and 134). I infer they run, as each sits in straight code between lines that are killed.

## Measured and inferred

291. Measured: each "killed" and "caught already" verdict names the PIT run and the test that killed the mutant.
292. Measured: each exclusion's match, by the `ChangedLinesFactoryTest` cases and by the mutant's absence from FinalHead.
293. Measured: the "not done" rows. No mutant of that kind is on that line or in that method in the base runs or in FinalHead.
294. Inferred: which head mutant is a given ledger row. The match is by method, mutator, description and a line offset (the code moved after the ledger's commit). Where two mutants on a line had the same description, I matched them by count.
295. Measured: the "caught already" rows that only `MainActivityTest` or `TvTest` kill were measured again on my commits, in Rest and Rest2.
296. Inferred: that the Play all fix is all that the label bug needed. A screen reader on a phone was not used; `MainScreenTest` checks the node's content description.

## Head

297. `mutants/screens` head: 9a5cf1ba9cad9824fe729cf54e5b5f695445e674.
