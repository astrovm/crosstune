Closes #1321
Closes #1346

Part of Issue #1357 (Korean, Japanese and Chinese values). That issue stays open until the phone check below is done.

In the lyrics menu and in Settings, a label or a value was cut off or broken inside a word at a large font in a narrow window. This PR fixes the chips under **Add** and the **Show as** picker (Issue #1321), the values of a menu row such as **Translate into** (Issue #1346), and the Korean, Japanese and Chinese values of Settings (Issue #1357, in part). It also fixes three TV remote bugs in the same menus. Head: `8d31c68e`.

## What changes

Commit SHAs are on `fix/layer-chips-fit`. A test-only change says so.

### The chips and the **Show as** picker (Issue #1321)

1. The chips under **Add** (`96987638`).
   a. `LayerChips` measures each label at the current font scale. If every label fits in its equal share of the row, the chips stay in one row. If not, they go one under another, each across the menu.
   b. `LayerChip` has a second shape for the stack: icon, then label, in a row, at least 48 dp tall.
   c. A label has no `maxLines = 1` and no ellipsis any more. No string, content description or switch role changed. The floating lyrics settings use the same chips and get the same fix.
2. The **Show as** picker (`a84e8b6a`).
   a. `WordsAsPicker` measures its labels the same way. If they do not fit in one row, each choice is a pill across the menu, one under another, at least 48 dp tall, with its glyph beside its label.
   b. `AsChoice` and `WordsAsButton` hold one choice for both shapes. The ChatGPT mark on **Written** shows in both.
   c. Test-only: `WordsAsPickerTest` had a test that asserted one row at font scale 2.0 with the labels cut. It now asserts the stack.
3. Changes from the first review (`c2c8d084`, with `15105408` and `52d5e86e`).
   a. `SideBySideIfTheyFit` is the one place that picks the row or the stack, in pixels, as the layout rounds them. It is right at a density that is not a whole number.
   b. `rememberTextWidth()` is the one place that measures a label. A stacked chip's glyph sits in a fixed 24 dp slot at font scale 1.
   c. The stacked choices are one `selectableGroup` of radio buttons, and look like pills that line up with the stacked chips.
   d. Found on `main`: in the row, the ChatGPT mark was drawn over the label. It is beside the label now.
   e. Test-only: `LayerChipsFitTest` and `WordsAsPickerFitTest` (16 locales, font scale 2.0 and 3.2), `LayerChipsLayoutTest`, `WordsAsPickerLayoutTest`, `LayoutChoiceBoundaryTest`, `LayerChipLookTest`, `WordsAsPickerGlyphTest`, `FloatingWordsOptionsFitTest`, and `LyricsLayersTestSupport.kt` for the shared code. `CardToolsFitTest` takes its 16 languages from that file. `52d5e86e` replaces two `!!` in `assertOneGroup` with `checkNotNull`.
   f. `WordsAsPicker` takes a `Script` that is never null. The fallback glyph "文" is gone with its branch.
4. A narrow window (second and third review: `cd48dd71`, `486e731f`, `2125d23a`, `4798fe68`).
   a. In a stack, the mark is measured before the label, so it keeps its 14 dp.
   b. `rememberStackedSize` picks one size for each stack: the largest at which every label fits on one line, from `labelSmall` down in 0.25 sp steps to its size at the usual font. If none fits, the smallest, with an ellipsis as the last resort. The sizes come from a list, not an endless sequence.
   c. Test-only: `NarrowWindowTest` (German, Dutch, Russian, Polish and English, 200 and 240 dp windows, and below the usual font), and a German 3.2 test in `LayerChipsLayoutTest` with a plain runner. `assertWhole` also asks that the last line ends where the label does.
5. Mutation filter. `15105408` and `1a651901` put three rules for code the Compose compiler adds into `tools/pitest-changed-lines`. `764b6dad` takes them out again. `tools/` is as `main` has it (`git diff origin/main...HEAD -- tools` is empty).

### The value of a menu row (Issue #1346)

6. A value keeps its words whole (`2ea68716`, `107ce5f6`, `845727a7`, `c4b56f19`).
   a. A value breaks at its own hyphen, or is drawn in the largest size, in 0.25 sp steps, at which its widest word fits the room under the row's name. It never goes above its own size and never below its size at the usual font. Its line height scales with the size.
   b. `rememberLargestSize` and `rememberValueSize` moved to `FittingSize.kt`. The stacked labels of item 4 use the same search. The words of a value are split without a regex.
   c. Settings uses the same `MenuRow`, so its values get the same fix.
   d. Test-only: `MenuValuesFitTest` (16 languages, 200 and 240 dp, font scale 2.0; `952070fe`, `482cb246`, `4c83e3fe`, `5f297620`), `MenuValuesNarrowTest` and `MenuValuesTestSupport.kt` (`845727a7`, `604031d6`, `876df90e`).
7. A value on more lines keeps its chevron (`36ca1ade`, `aa4449a3`, `f78d424a`, `db5b2fbd`).
   a. `MarkedValue` (`LabelAndValue.kt`) measures the mark and the chevron first and gives the words what is left. The first frame has the right room. The mark is composed once. Each part is placed as a row centers it, to the pixel.
   b. A row with no limit to its width gives its words `Constraints.Infinity`.
   c. `MarkedValue`, `ValueMark` and `ValueChevron` are `@NonRestartableComposable`. The size search has one key, and the stacked size is keyed on its text measurer.
   d. Test-only: `MarkedValueTest` (`4a74ef46`, `c0fbf2bd`, `813998ac`), the chevron, the first frame, the pixel boundary, the last-resort hyphen, a fractional density and a font change in `FittingSizeTest`, `MenuValuesNarrowTest` and `SettingsValuesNarrowTest` (`1302aa3e`, `0dfb4df3`, `f28ae96f`, `fb02880c`, `f9be2b46`).
8. A value is hyphenated only where it needs it (`5faebf80`, `9df586ab`).
   a. `valueHyphens` gives `Hyphens.Auto` if the value has a hyphen of its own, or if a word of it does not fit the room. Otherwise `None`. `rememberValueStyle` gives the size, the line height and the hyphenation in one style.
   b. A Settings value has the tag `MENU_VALUE_TAG`.
   c. Test-only: `SettingsValuesHyphensTest`, `SettingsValuesFitTest` (16 languages, 200 and 240 dp, font scale 2.0 and 1.0), `FittingSizeTest`, and `MenuValuesFitTest` at the usual font.

### The TV remote (found on the TV emulator, in the same menus)

9. Focus and the focus ring (`5199da4e`, `85b85940`, `c21e7af0`, `95245cf3`, `db669055`, `6694c5d6`, `00549b3b`).
   a. When a menu closes with the remote inside it, focus goes back to the button that opened it. Before, it fell to **Schließen**.
   b. A menu row's touch area and focus ring reach 4 dp past its content, and the content does not move (`Modifier.ringRoom`, rounded up at a density that is not a whole number). Before, the ring covered the first and last pixels of an edge-to-edge row.
   c. Up from the bar lands on the speech-model offer when it shows, then on the last row of whichever card is open, even when that row is below the fold. `RemoteOnBar` holds where the remote lands.
   d. After **Nur Visuals**, Select or Back shows the words again and the remote goes to the **Visuals** button.
   e. Test-only: `LyricsMenusOnTvTest` (18 tests). `85b85940` opens **More** by its action, so a ripple does not tint the pixels the test reads.
   f. KDoc wording: "recomposed", not "redrawn", and what the keys of `rememberLargestSize` and `rememberValueStyle` hold (`5199da4e`).

### Korean, Japanese and Chinese values (Issue #1357, in part)

10. Line breaks in Settings (`ed94fa6a`, `c2df25d6`).
    a. A value with Hangul or kana gets `LineBreak.WordBreak.Phrase` (Android 13 and later). A value with Han, Hangul or kana is sized by where its lines end (`rememberLineEnds`), so no line ends inside a word.
    b. Test-only: `ValuesInLettersTest`, a tighter `SettingsValuesFitTest`, `FittingSizeTest`.
11. The counts of **Links** and **Visuals** (`bd6ee312`). They were plain `Text`. They are drawn through `MarkedValue` and `rememberValueStyle` now, and are in `SettingsValuesFitTest` and `ValuesInLettersTest`.
12. A value with no space is sized by its line ends, not by the width of the whole text (`0eb4df6a`). "システムのデフォルト" was 7.0 sp. It is 14.0 sp.
13. A line may not end inside a run of Hangul, between a letter or digit and Hangul, or before a hiragana, a small kana or "ー" (`6ba54125`). Test-only: `SettingsValuesFitOnAndroid8Test` and its Android 12 class run the Settings values at sdk 26 and 31.
14. `rememberLineEnds` says in its KDoc that the ends it measures are the drawn ones only where hyphenation is off (`d2d81b35`).
15. Japanese and Chinese counts have no space between a number and its counter (`a977d962`).
    a. `values-ja`: `visuals_list_summary` is "%2$d個中%1$d個オン", and `songs_shown`, `practice_reminder_songs` and the card plural follow. `values-zh-rCN` and `values-zh-rTW`: `setup_step`, `songs_shown`, `player_sleep_minutes`, `practice_due`, `learn_song_times`, `practice_reminder_songs` and the two plurals follow.
    b. Test-only: `CountersTest` holds every ja and zh string to it. In `ValuesInLettersTest` the ja 240 dp case is gone (the value fits on one line now) and the 200 dp case expects "6個中" over "0個オン".
16. `SettingsValuesFitTest` checks the line ends of every Hangul, kana or Han value, also one with no space (`8d31c68e`). It skipped them where one word was wider than the room, so Android 8 and 12 never checked "システムのデフォルト".

### Tests added for CI's mutants

17. Test-only, one test for each mutant of the app's own code: `FittingSizeTest` (`a40aaf39`), `MainActivityTest` (`f538ce84`), `LyricsMenusOnTvTest` (`a27a0638`, `faf149d2`).
18. `VisualsButton` takes all five parameters, with no defaults (`b6901a82`). Its one caller passes all five, and a default is a mask test that no test can reach.

## Measured

Robolectric with the native text layout, in a Claude cloud session, unless a line says where else.

1. Chips, on `origin/main`: `--tests '*LayerChips*'` gives 104 tests, 48 failed. After: 0 failed. The picker: 87 of 140 failed before, 0 after.
2. A 200 dp window at font scale 2.0, 16 languages, before item 4: the mark is 0 dp wide in ten languages. After: 14 dp in all 16, and each label is whole on one line.
3. English at the usual font: the menu's picture has no differing pixel before and after.
4. Issue #1346: `MenuValuesFitTest` failed 19 of 32 cases before and passes 32 of 32. Failures before: "App-Spra" / "che" (de), "Kingdo" / "m)" (en), "приложени" / "я" (ru), "アプリの言" / "語" (ja).
5. Hyphens: on `5faebf80`, 32 of the 32 font 1.0 cases of `SettingsValuesFitTest` failed. On `9df586ab` they pass.
6. TV: `LyricsMenusOnTvTest` fails 16 of 18 on `9df586ab` and passes 18 of 18 after. The bugs were found on the `crosstune-tv` emulator (Android 16, 960x540 dp, German, D-pad).
7. Issue #1357, 320 Settings rows and 4185 menu rows (16 languages, 200 and 240 dp, font scale 2.0 and 1.0): the lyrics menu has 0 rows changed. Settings has 14 changed: 12 changed only their line break, 2 got a smaller size (zh-rCN and zh-rTW at 240 dp, font scale 2.0, 14.0 sp to 12.75 sp). `ValuesInLettersTest` failed 11 of 11 before.
8. The phone and the emulator, by the parent, at `c2df25d6`: on the Samsung SM-S908E (ja, 240 dp, font scale 2.0) "6 個中 4 個オ" / "ン". On the Android 8 emulator (ko) "6개 중 5개 켜" / "짐" and "150개 중 150" / "개 켜짐". The causes are items 11 and 13.
9. Android 8 and 12 against Android 16 (sdk 26, 31 and 36), ko, font scale 2.0, 200 and 240 dp: before Android 13 a Korean or Japanese value gets smaller instead of breaking by phrase. "시스템 기본값" is 9.25 sp at 200 dp on Android 8 and 12, and 14.0 sp over two lines on Android 16. This is wanted.
10. Review i, finding 1, ja at 200 dp, font scale 2.0: before, "6 個中 0" over "個オン". After, "6個中" over "0個オン". At 240 dp it drew "6 個中 0" over "個オン" before. It fits on one line after. `CountersTest` lists 4 ja strings before and none after.
11. Review i, finding 2, with the CJK branch of `valueSize` cut by hand: the old guard of `SettingsValuesFitTest` fails 10 of its 96 cases (the three classes). The new guard fails 14. The 4 more are "システムのデフォルト" on Android 8 and on Android 12, at 200 and 240 dp. With the real code both guards pass.
12. At `8d31c68e`: `:app:testDebugUnitTest` 5809 tests, 4 skipped, 0 failed, and `:app:koverVerifyDebug` passes (0 lines missed at `b6901a82`). `:app:detekt` passes. `:app:lintDebug` passed at `b6901a82`, and the two later commits change strings and tests only. The detekt baseline is not changed. No `!!` or `@Suppress` added.
13. The new test classes of the first rounds take 73 s of test time together. The first versions took about 139 s.

| | Before | After |
|---|---|---|
| Chips, German at 2.0 | <img src="https://raw.githubusercontent.com/astrovm/crosstune/8c16d50c02548c88b1fde318118eebd2ee8d6a5d/shots/1321/before-de-2.0-menu.png" width="300"> | <img src="https://raw.githubusercontent.com/astrovm/crosstune/8b76a47c32534e561ba8190bdbdee17836e82bef/shots/1321/review-after-de-2.0-both-stacks-menu.png" width="300"> |
| Picker with the ChatGPT mark, German at 2.0 | <img src="https://raw.githubusercontent.com/astrovm/crosstune/8c16d50c02548c88b1fde318118eebd2ee8d6a5d/shots/1321/picker-before-de-2.0-menu.png" width="300"> | <img src="https://raw.githubusercontent.com/astrovm/crosstune/8b76a47c32534e561ba8190bdbdee17836e82bef/shots/1321/review-after-de-2.0-both-stacks-with-mark-menu.png" width="300"> |
| A 200 dp window, Dutch at 2.0, with the ChatGPT mark | <img src="https://raw.githubusercontent.com/astrovm/crosstune/5cb7ba2b9a188ee62ef0e1d8be0bf5926427cdcb/shots/1321/second-review-before-nl-200dp-2.0-mark-menu.png" width="200"> | <img src="https://raw.githubusercontent.com/astrovm/crosstune/5cb7ba2b9a188ee62ef0e1d8be0bf5926427cdcb/shots/1321/second-review-after-nl-200dp-2.0-mark-menu.png" width="200"> |

The pictures of Issue #1346 are in `shots/1346/` on `scratch/1321-shots`. The 16 pictures of Settings for Issue #1357 were drawn in the cloud session and are not committed. Not measured yet: the phone check of Issue #1357 at the latest head, a TV remote at the latest head, and Android 12 or earlier on a device.

## Mutants

PIT on the PR's changed lines. CI at `b6901a82e` (the last head CI has run on): 353 changes, 319 caught, 34 left, all 20 checks green. CI at `d2d81b35`: 367 changes, 326 caught, 41 left. I ran the same lines myself and matched each one by its line and its mutator (`scripts/mutants.py`, base `origin/main`, `main`'s own filter). The two commits after `b6901a82e` change two test files and three `strings.xml` files, no line of Kotlin in `app/src/main`, so the list is expected to stay the same. CI has not run on them yet.

1. The 34 at `b6901a82e`: 33 are Compose's own code, 1 is equivalent, none is the app's own logic.
   a. Compose's (33): `updateScope` at the end of a restart group (`LyricsScreen.kt:1168`, `:1278`, `:1536`, `:1552`, `:1597`; `SettingsScreen.kt:756`); `$default` mask tests (`LyricsScreen.kt:1285` 2, `:1792` 2, `:1883` 8 with `$changed`, `:1905` 9; `SettingsScreen.kt:675` 2, `:763` 2); `changed(a) | changed(b)`, the keys of an `onClick` lambda (`:882`) and two `$dirty` tests ORed for `remember` (`:1560`). That is 33 (by line: 1, 1, 1, 2, 1, 1, 1, 1, 2, 8, 9, 2, 1, 2). `REPORT.md` has the table.
   b. Equivalent (1): `LyricsScreen.kt:326`, `LaunchedEffect(state.lyrics.isEmpty())`. Negated, the key changes at the same moments, so the effect starts at the same moments. No test can tell the two apart.
2. The 41 at `d2d81b35` come to 34 so: 8 killed by tests added after it (`FittingSize.kt:92` by `FittingSizeTest.theStartAndTheEndOfATextSplitNoWord`; `SettingsScreen.kt:750` by `MainActivityTest.theSourcesCountLeavesOutSitesWithNoSwitch`; `LyricsScreen.kt:466` by `LyricsMenusOnTvTest.theRemoteOnTheBarGoesUpWhenTheBarGoes`; `:756` and `:757` by `theLearnMenuShowsNothingOnceTheWordsAreGone` and `theStudyMenuShowsNothingOnceTheWordsAreGone`; `:1214` 3 by `moreIsExpandedAndCollapsedByItsActionsWhichSayTheyTook`), 2 gone with the rewrite of `VisualsButton` (`:1782`, `b6901a82`), and 3 (`:882`, `:1792`) that the later CI list has and the earlier did not. 41 - 8 - 2 + 3 = 34.
3. Each of the 8 fails by hand with its line changed back. For `SettingsScreen.kt:750`, my first test passed with the mutant. It turned one source on and now fails.
4. With the filter of PR #1315 (`git checkout b1c855b4 -- tools` in a copy of the checkout, not committed here), none of the 34 is left, and the 8 stay killed. PR #1315's rule for a default parameter that reads another parameter (`selected: Boolean = on`) is missing. Item 18 of **What changes** removes the one default that showed it.
5. Earlier lists. CI's first list (14 of 50) was 11 changes of the app's own code, each killed by a plain-runner test (`LayoutChoiceBoundaryTest`, `LayerChipLookTest`, `WordsAsPickerGlyphTest`, `WordsAsPickerLayoutTest`), 2 gone with the non-null `Script`, and 3 that were Compose's. PIT cannot run the cases of a `ParameterizedRobolectricTestRunner` class, so the exact-boundary checks are plain `@Config` methods. On `486e731f`, with `main`'s filter, 89 changes: 78 caught, and 11 Compose's left.

## Review

Each round was read by a fresh agent unless the heading says otherwise. A finding is **Taken** with its SHA, or **Not taken** with the reason.

### Review 1 (9 findings, the first two commits)

1. One `selectableGroup` for the picker. Taken, `c2c8d084`.
2. A pill look when stacked. Taken, `c2c8d084`.
3. One helper for the chips and the picker, with the label measured by `widthOf`. Taken, `c2c8d084`.
4. The fit check in pixels, at a fractional density. Taken, `c2c8d084` and `15105408`.
5. The floating settings test and the remote test. Taken, `c2c8d084`.
6. The segments share top and bottom. Taken, `c2c8d084`.
7. The ChatGPT mark beside the label. Taken, `c2c8d084`.
8. Test time. Taken, `c2c8d084`: 73 s in nine classes.
9. Shared test code, one class per file. Taken, `c2c8d084`.

### Review 2 (the full diff at `764b6dad7`, 5 findings)

1. The mark was gone in a 200 dp window in ten languages. Taken, `cd48dd71`.
2. A long stacked label broke inside a word. Taken, `cd48dd71` and `486e731f`: it gets smaller, to no less than its size at the usual font.
3. The stacked glyph at font scale 1 was held only by parameterized tests. Taken, `cd48dd71`.
4. `WordsAsPickerGlyphTest` compared its own list with itself. Taken, `cd48dd71`.
5. The pixel read in `LayerChipLookTest` is exact only at 1 px per dp. Not taken. The first pixel row of the chip is the outline color at 1.0, 2.625, 2.8125 and 3.0 px per dp, and the other pixel tests are pinned to `xxhdpi`, not `mdpi`.

### Review 3 (`764b6dad7..486e731f`, 5 findings)

1. The label checks could not fail. Taken, `2125d23a`. I removed the shrinking by hand and all 8 checks passed. They also ask that the last line ends where the label does now, and 7 of 10 `NarrowWindowTest` tests fail without the shrinking.
2. A label cut with no sign. Taken, `2125d23a`: the ellipsis is back as the last resort.
3. Each label chose its own size. Taken, `2125d23a` and `4798fe68`: one size for a stack.
4. A label gets smaller against the font size the user set. Not taken. It never goes below its size at the usual font, and it happens only in a window narrower than a phone. Two lines with hyphens at the user's size break words and make the pills of one stack differ in height.
5. A wrong comment about `minOf`. Taken, `2125d23a`.

### Review 4 (`486e731f..f28ae96f`, 5 findings)

1. A value on two or more lines had no chevron. Taken, `36ca1ade`, test `fb02880c`.
2. The first frame had a width of 0. Taken, `aa4449a3`, test `fb02880c`.
3. A last-resort hyphenation or only a hyphen of the value's own text? Taken as a decision: hyphenation as a last resort is wanted, as a cut letter is worse. A named test holds it (`fb02880c`). `5faebf80` made the code say the same.
4. The surviving mutant, `<=` to `<` in `valueSize`. Taken, `fb02880c`: `FittingSizeTest.aRoomAsWideAsTheWidestWordKeepsTheSizeAndAPixelLessTakesAStepOff`.
5. The room could be a pixel too large at fractional densities. Taken, `aa4449a3` and `f78d424a`.

### Review 5 (`f28ae96f..f78d424a`, and the parent's second part)

1. Hyphens in Settings. Taken, `5faebf80` and `9df586ab`, with one change to the decision: a value with a hyphen of its own keeps `Hyphens.Auto`, as Android breaks at a hyphen only with hyphenation on.
2. An unbounded width. Taken, `5faebf80`.
3. `minIntrinsicWidth = maxIntrinsicWidth`. Not taken. A comment says why: how the words wrap is known only once they are measured in a room.
4. `@NonRestartableComposable` on three composables. Not taken. None reads state in its own body, and each KDoc says so.
5. `rememberLargestSize` lost its `widthOf` key. Taken, `5faebf80`.
6. A room narrower than the mark and the chevron gives the words 0 px. Not taken. It needs a row under about 84 dp, which no window gives, and the old `Row` did the same.
7. The last assertion of the density test. Not taken, by measurement: on `f28ae96f` it fails (`expected:<218.0> but was:<242.0>`), so it can fail.

### Review 6 (`9df586ab..00549b3b`, 3 nits)

1. The KDocs of `FittingSize.kt` name their keys. Taken, `5199da4e`.
2. "redrawn" is "recomposed" in `LabelAndValue.kt`, `SettingsScreen.kt` and `CrosstuneScreen.kt`. Taken, `5199da4e`.
3. The imports of `MarkedValueTest.kt` are sorted. Taken, `5199da4e`.

### Review 7 (Review g, 6 items)

1. A flaky test: the ripple of a tap on **More** tinted pixels the test read. Taken, `85b85940`.
2. Up from the bar lands on the last row of whichever card is open. Taken, `c21e7af0`.
3. Up goes to the speech-model offer when it shows. Taken, `c21e7af0`.
4. `fromVisuals`, `showWords` and `landOn` out of `LyricsScreen`. Taken, `95245cf3`.
5. The ring's room is rounded up, through one modifier. Taken, `db669055`.
6. A wrong sentence in the report about `SettingsScreen.kt:527`. Taken: `REPORT.md` is corrected. No code changed.

### Review 8 (the phone check of Issue #1357 and Review h, 4 items)

1. The phone: the counts of **Links** and **Visuals** were plain `Text`. Taken, `bd6ee312`.
2. Japanese values at the smallest size (h 1). Taken, `0eb4df6a`.
3. Android 12 and earlier make Korean smaller (h 2). Not taken as a change: it is wanted. `REPORT.md` is corrected.
4. The line-end check accepted a boundary before a particle (h 3). Taken, `6ba54125`.
5. The measured ends and the drawn ones (h 4). Taken, `d2d81b35`.

### Review 9 (Review i, at `b6901a82e`; no user-visible regression)

1. "6 個中 0" over "個オン" in Japanese at 200 and 240 dp, font scale 2.0. Taken, `a977d962`. The line-end rule let the break through only because the string had a space between the digit and the counter. I removed the spaces, as Japanese is written, and did the same in zh-rCN, zh-rTW and the other ja strings. I did not change the rule: a line end after a digit and a space is a valid break in a Latin string such as "6 of 8 on".
2. `SettingsValuesFitTest` skipped the line-end check where one word was wider than the room. Taken, `8d31c68e`. It fails with the CJK branch of `valueSize` cut by hand, on Android 8 and 12 too.
3. The trouble icon gap in **Links** is 6 dp, the ja rule refuses a line end before any hiragana, and a CJK value with no space gets `Hyphens.Auto`. Not taken, nothing to fix. They are the intended result of `bd6ee312`, `6ba54125` and `0eb4df6a`.

## Not fixed

1. Issue #1376: titles and descriptions (`LabelText`) break inside a word in Chinese, Japanese and Korean. They are not values.
2. Issue #1357 stays open for two cases that remain: zh-rCN and zh-rTW at 240 dp, font scale 1.0, "在 YouTube Music 中播" over "放". The value is already at its usual size, and Android has no phrase rule for Chinese. `SettingsValuesFitTest` allows exactly this break.
3. Needs an issue: `UntranslatedRow`'s value (the list of language names) is a plain `Text`, with no size search and no phrase rule. I found no case that breaks.
4. Needs an issue: names of rows in Chinese, Japanese and Korean wrap between letters ("找不到歌曲" / "时"). Issue #1376 may cover it: the user decides.
5. Needs an issue (for PR #1315): its filter has no rule for a default parameter that reads another parameter.
6. Needs an issue, low: a row narrower than about 84 dp gives the words 0 px. No window does this.
7. Not checked, so not fixed: light and pure black themes, an RTL language, a real remote on a real TV.

## Done when

- [x] A test fails before each fix and passes after (chips 48 of 104, picker 87 of 140, `MenuValuesFitTest` 19 of 32, `LyricsMenusOnTvTest` 16 of 18, `ValuesInLettersTest` 11 of 11, `CountersTest` and the Android 8 and 12 line ends of Review 9)
- [ ] CI is green on the latest commit (`8d31c68e`). All 20 checks passed at `b6901a82e`
- [x] Each mutant on CI's list is explained (the 34 at `b6901a82e`: 33 Compose's, 1 equivalent). CI's list for `8d31c68e` is not in yet
- [ ] Tried on the Samsung for Issue #1357: ko, ja, zh-rCN and zh-rTW at the largest font, windows of about 200 and 240 dp, on Android 13 or later, and once on Android 12 or earlier. The last check was at `c2df25d6`, before items 11 to 16
- [ ] Tried on the TV emulator with a remote at the latest head. The TV bugs were found there at `9df586ab`
- [ ] Agent review finds nothing new (Review 9 found 2 findings, both taken)
