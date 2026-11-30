# Issue #1321: layer chip labels cut off at the largest font

Fix branch: `fix/layer-chips-fit` (one commit, `96987638`, `fix(lyrics): fit the layer chips' labels at the largest font`).
This branch, `scratch/1321-shots`, holds only this report, the PNGs in `shots/1321/` and the test that drew them
(`LayerChipsShotsTest`, by hand, not for the PR). It sits on top of the fix commit.

## What failed before

New tests `LayerChipsFitTest` (104 cases) and `LayerChipsLayoutTest`, run against `origin/main`'s `LyricsScreen.kt`:

```
./gradlew :app:testDebugUnitTest --tests '*LayerChips*'
104 tests completed, 48 failed
  LayerChipsFitTest: 46 of the 96 language/font/chip-count cases fail
    Lesungen in de at 2.0 is cut short
    Tłumaczenie in pl at 2.0 is cut short
    Readings in en at 2.0 is cut short
    拉丁字母 in zh-rCN at 2.0 is cut short   (and ru, hi, ja, ko, tr, ... see below)
  LayerChipsLayoutTest.inGermanAtTheLargestFontTheChipsGoOneUnderAnotherEachAcrossTheRow FAILED (they were three wide, one row)
  LayerChipsLayoutTest.stackedTheRemoteGoesDownThem FAILED (Down did not reach the next chip: they sit in one row)
```

"Cut short" is `TextLayoutResult.isLineEllipsized`. Of the 32 cases with 3 chips, 31 fail; of the 32 with 2 chips, 15 fail (the short labels pass); the 32 with 1 chip all pass, as that chip has the whole row. English at 2.0 fails too ("Readings"), so the bug is not only German.
The picture before: `shots/1321/before-de-2.0-menu.png` ("Lesun…", "Latein…", "Übers…").

## What I changed (`LyricsScreen.kt`, tests)

1. `LayerChips` measures each label (`rememberTextMeasurer`, `labelSmall`, at the current font scale) inside a `BoxWithConstraints`.
   If every label plus the chip's 4 dp side padding fits in its equal share of the row, the chips stay in the same `Row` with `weight(1f)` as before.
   Otherwise they go in a `Column`, each across the whole row, 8 dp apart.
2. `LayerChip` has two shapes: icon over label (the same as before), or, stacked, icon then label in a row, 48 dp tall at least, so three stacked chips are about 160 dp, not 3 x 56 dp+.
3. The label no longer has `maxLines = 1` and `TextOverflow.Ellipsis`. A label cannot be cut now; if one word still did not fit even across the row, it would wrap, never end in "…".
4. Strings are untouched. Semantics are untouched (same content descriptions, `Role.Switch`, toggle).
5. Why measure and not `FlowRow` or intrinsic sizes: a flow row would put two chips on one line and one under it, which is neither a clean row nor a clean stack, and a single-word label cannot wrap to help.
   Measuring keeps the usual layout pixel-identical: `before-en-1.0-menu.png` and `after-en-1.0-menu.png` are byte-for-byte the same file.

Also affects the floating lyrics' settings, which call the same `WordsOptions`.

## Checks

1. `./gradlew :app:testDebugUnitTest --tests '*LayerChips*'` with the fix: 104 tests, all pass.
   - `LayerChipsFitTest`: 16 locales (en, es, pt-BR, de, fr, it, nl, pl, ru, tr, in, hi, ja, ko, zh-CN, zh-TW) x font scale 2.0 and 3.2 x 3, 2 and 1 chips, at 360 dp x 800 dp.
     Each label: not ellipsized, no overflow in height, never broken inside a word, inside its chip; each chip 48 dp tall at least, on the screen, not over another.
     Bounds are the unclipped ones, as the menu scrolls at 3.2.
   - `LayerChipsLayoutTest`: English 1.0 is one row of three equal chips, 56 dp tall at least; German 1.0 is still one row; German 2.0 is a column of three equal chips, each under 64 dp; Korean (2 chips) is one row; Latin-letter words give the Translation chip alone; tapping a stacked chip switches its layer; with the remote (keyboard input mode, activity rule) Right, Right goes across the row, and in the stacked layout Down, Down goes down it.
2. Wider run, all green: `--tests '*LayerChips*' '*LyricsWordsOptionsTest*' '*CardTypesPanelTest*' '*FlashcardsTest*' '*ListeningTest*' '*LyricsToolsTest*' '*TvTest*'` (BUILD SUCCESSFUL, 2m 47s). These are the classes that click the chips or open the menu.
3. `./gradlew :app:detekt`: BUILD SUCCESSFUL, baseline untouched.
4. `./gradlew :app:lintDebug`: BUILD SUCCESSFUL.
5. Coverage: both layouts and all three chips run in the new tests, so each new line is run. I did not run `:app:ci` or Kover (the whole suite is too long here); CI will say.
6. Pictures, by `LayerChipsShotsTest` (Robolectric, native graphics, w360dp xxhdpi, Japanese words, readings and translation on, Latin off):
   `shots/1321/{before,after}-{de-2.0,en-1.0}-{menu,screen}.png`.
   `menu` is the menu card alone; `screen` is the whole lyrics screen. After, in German at 2.0, "Lesungen", "Lateinisch" and "Übersetzung" are whole.

## States checked

1, 2 and 3 chips; each chip on and off (the shots show both: Latin off, the others on); English at 1.0 unchanged; German at 1.0 still a row; 2.0 and 3.2 in 16 locales; a TV (`Phone.TV`), focus order across the row and down the stack; no RTL locale, so no RTL check.

## Not checked

1. A real phone (the Samsung SM-S908E at Android 16): the parent's job. Robolectric draws with its own font, so the real widths differ a little; the measurer uses the same font as the drawn text, so the choice should hold.
2. Light and pure black themes were not drawn; colours are unchanged from the old chip.
3. TV was checked with Robolectric key events, not a real remote.
4. Kover and `:app:ci` as a whole.

## Second commit: the Show as picker (`a84e8b6a`)

The bug I found while on the chips: the **Show as** picker (`WordsAsPicker`, a segmented row) cut its labels the same way.
In German at 2.0 the buttons read "Origi…" and "Latei…" (`picker-before-de-2.0-picker.png`).
After: three pills, one under the other, "Original", "Kana", "Lateinisch", all whole (`picker-after-de-2.0-picker.png`).

### What failed before

`WordsAsPickerFitTest` (new) on the old picker: 84 of its 128 fit cases failed, and 3 of the 12 other tests failed, so 87 of 140 in all.
Every failure was "label cut short" (ellipsis) or the layout test that asked for whole labels.
The cases are 16 locales x font scale 2.0 and 3.2 x every set of choices the picker shows, at 360 dp.

### What changed (`LyricsScreen.kt`)

1. `WordsAsPicker` measures its labels in a `BoxWithConstraints`. If each label plus its side room fits in an equal share of the row, it stays the same `SingleChoiceSegmentedButtonRow` as before.
   If not, it is a `Column` of one-choice segmented rows, 8 dp apart, each 48 dp tall at least, with the glyph beside its label. Strings, content descriptions and selected state are untouched.
2. `AsChoice` and `WordsAsButton` hold one choice and its look for both layouts, so the two cannot drift apart. The ChatGPT mark on **Written** (when the words come from romaji) shows in both.
3. `rememberTextWidth()` is the one place that measures a label. The chips from the first commit use it too, so there is no second copy.
4. Old test `WordsAsPickerTest` asserted a one-row layout at 2.0 with the labels cut. It now asserts the stacked layout (equal width left and right, in order), and is renamed `longLabelsAtDoubleFontSizeGoOneUnderAnotherAcrossTheRowRatherThanBeCutShort`. That is the only old test I changed, and only because it described the bug.

### Callers checked

1. The lyrics menu (`WordsOptions`): fixed and tested.
2. The floating lyrics settings (`WordsOptions` again): a test opens them at 2.0 in German and checks the picker fits their width.
3. The practice card sides do not use `WordsAsPicker`, so nothing to change there.

### Checks

1. `WordsAsPickerFitTest` (128 cases) and `WordsAsPickerLayoutTest` (8 tests), with the fix: all pass. Each label is not ellipsized, never broken inside a word and inside its button; each button is 48 dp tall at least and on the screen; buttons do not overlap (the shared 1 dp border is allowed).
   Layout tests: English 1.0 is one row of equal buttons; German 1.0 stays a row; German 2.0 is a stack; Chinese and Korean (2 choices) are checked; the `fromRomaji` mark shows; tapping a stacked choice selects it; with the remote (keyboard input mode) Right goes across the row and Down goes down the stack.
2. Wider run, all green: the picker and chips classes with `*WordsAsPickerTest*`, `*LyricsWordsOptionsTest*`, `*TvTest*` and the other classes that open the menu.
3. `./gradlew :app:detekt`: BUILD SUCCESSFUL, baseline untouched. `./gradlew :app:lintDebug`: BUILD SUCCESSFUL.
4. Coverage: both layouts and all three kinds of choice run in the new tests, so each new line is run. I did not run Kover or `:app:ci` (too long here); CI will say.
5. English 1.0: `picker-before-en-1.0-menu.png` and `picker-after-en-1.0-menu.png` are byte-for-byte the same file (`cmp` says identical). The picker is at the top of that image.
   In the full-screen English 1.0 pictures from the first round, a small region of the bottom bar differs by rendering noise; it is not in the menu or the picker.
6. Pictures: `shots/1321/picker-{before,after}-{de-2.0,en-1.0}-menu.png`, and `picker-{before,after}-de-2.0-picker.png` (the picker cropped, Japanese words, so Original, Kana, Latin).

### States checked (picker)

Japanese (3 choices), Chinese and Korean (2 choices), the `fromRomaji` mark, selected and not selected, 16 locales at 2.0 and 3.2, TV focus with Robolectric key events (Right across the row, Down down the stack), the floating settings width.

### Not checked (picker)

1. A real phone and a real remote.
2. Light and pure black themes.
3. Kover and `:app:ci` as a whole.

## Other bugs

None found and left open in this round.

## Mutants (PIT, the 14 not caught on PR #1338)

PIT ran on the changed lines of `LyricsScreen.kt` (`git diff origin/main -U0`, 196 lines), with `-PmutateTests=` set to the tests that can kill them, after `./gradlew --stop`.

| Run | Generated | Killed | Not killed |
|---|---|---|---|
| 1, the new tests, parameterized ones included | 89 | 62 | 27 |
| 2, the boundary test made plain `@Config` methods, `updateScope` and the ternary operand rules in the filter | 83 | 78 | 5 |
| 3 (final), the restart-scope null check and unnamed `$default` mask rules in the filter | 69 | 69 (100%) | 0 |

The final run is 756 tests for 69 mutants. Last commit it ran on: `1a651901` (plus `52d5e86e`, a test-only edit afterwards).

Finding: PIT cannot run the cases of a `ParameterizedRobolectricTestRunner` class, so those cases killed nothing. Run 1 had 27 survivors for that reason. The exact-boundary checks are now plain `@Config` methods (`LayoutChoiceBoundaryTest`, commit `15105408`). The parameterized `*FitTest` classes stay as the 16-locale sweep.

The 14, one by one (line numbers are from `a84e8b6a`; the lines moved):

1. `layers.size - 1` (1052): the fit helper's gap count. Killed by `LayoutChoiceBoundaryTest`, which fails one pixel either side of the row/stack boundary with 1, 2 and 3 chips.
2. `<=` (1056): same helper, the fit comparison. Killed by the same test at the exact width (row) and one pixel less (stack).
3. `48.dp else 56.dp` (1150): the chip's minimum height. Killed by `LayerChipLookTest` (48 dp stacked, at least 56 dp in a row).
4. Background versus border (1151): killed by `LayerChipLookTest`, which reads pixels: a chip that is on is filled, off is outlined.
5. Content colour (1154): killed by `LayerChipLookTest` (the label and icon colours on and off, at xxhdpi).
6. and 7. `script?.glyph ?: "文"` (1371, two mutants): gone. `WordsAsPicker` now takes a non-null `Script` (`WordsOptions` never shows it without one), so there is no fallback glyph to mutate. `WordsAsPickerGlyphTest` checks each script's own glyph.
8. and 9. Mark condition (1383, two mutants): killed by `WordsAsPickerLayoutTest` (the ChatGPT mark is there with `fromRomaji = true` and only on the written choice, in both layouts).
10. `<=` (1384): the picker's fit comparison. Killed by `LayoutChoiceBoundaryTest` at the exact width and one pixel less.
11. `AsChoice.getGlyph` replaced by "" (1406): killed by `WordsAsPickerGlyphTest` and `WordsAsPickerLayoutTest`.
12. "Replaced bitwise OR with AND" (1422): Compose's own `$changed | 1` code, not the app's. It was not covered by the existing filter. `GeneratedCode` now treats the last `int` parameter after the `Composer` as Compose's, even when it has no name in the local variable table (`$default`), and the ternary operand of a Compose check. Tests: `GeneratedCodeTest`.
13. Removed glyph `Text` (1428): killed by `WordsAsPickerGlyphTest` and `LayerChipsLayoutTest` (the glyph and the letter are shown, in a row and in a stack).
14. `updateScope` removed, no coverage (1440): Compose's restart of a composable, not the app's. `ChangedLinesFactory.isJunk` now drops `ScopeUpdateScope::updateScope`; `GeneratedCode` drops the `dup; ifnull` on the `endRestartGroup()` result. Tests: `ChangedLinesFactoryTest.composesRestartOfAComposableOnChangedLinesIsntMutatedButTheAppsOwnCallIs` and `GeneratedCodeTest` (the app's own call and the app's own null checks are still mutated).

Note for the parent: `AppMutationExclusions.java` does not exist on `main` or on `fix/layer-chips-fit`. It is only on the unmerged `mutants/*` branches. I fixed the rule that does exist (`GeneratedCode` in `tools/pitest-changed-lines`, and `isJunk`) instead, narrowly, each with a test that keeps the app's own code mutated.

## Review (9 items from the read-only review of PR #1338)

All nine were real. None rejected.

1. One `selectableGroup`: fixed, `c2c8d084`. The picker's row is one `SingleChoiceSegmentedButtonRow` (its buttons are selectable already) and the stack is one `Column(...).selectableGroup()` of `selectable(role = RadioButton)` pills, so a screen reader counts three in one group in both layouts. `assertOneGroup` (in `LyricsLayersTestSupport`) checks one parent, a selectable group, and exactly one selected, for the chips and the choices, in `WordsAsPickerLayoutTest` and `LayerChipsLayoutTest`.
2. A pill look when stacked: fixed, `c2c8d084`. Stacked choices are `CircleShape` pills, outlined, the selected one filled with the container colour, glyph and label at the same x as a stacked chip's (24 dp glyph slot, then `STACKED_GAP`). Test: `WordsAsPickerLayoutTest.stackedChoicesAndChipsStartTheirGlyphsAndLabelsAtTheSameEdges`, and `LayerChipLookTest` reads the pixels. Picture: `shots/1321/review-after-de-2.0-both-stacks-menu.png` (German, 2.0, both stacks in view).
3. One helper, chips measured by `widthOf`: fixed, `c2c8d084`. `SideBySideIfTheyFit(needs, gap, ...)` is used by `LayerChips` and `WordsAsPicker`; `CHIP_GLYPH_WIDTH` is gone; the chips' glyph is measured (`glyphWidth`). One finding on the way: a glyph slot as wide as the widest glyph made "Übersetzung" and "Tłumaczenie" break inside a word at 3.2 in de and pl, so the glyph sits in a fixed 24 dp slot and is drawn at font scale 1.
4. The fit check in px, at a fractional density: fixed, `c2c8d084` and `15105408`. `rememberTextWidth()` returns px, and the helper's share is `(maxWidth - gapPx * (n - 1)) / n` in integers, as the layout rounds it (each `Dp.roundToPx()` rounded apart). `LayoutChoiceBoundaryTest` measures that a row at `whole` px fits and a stack at `whole - 1` px comes out stacked, at 1.0, 2.625 (420dpi) and 2.8125 (450dpi) px per dp, in English and German, and for Japanese at font 0.85 where the icon is wider than the label. Chips 1 to 3, and the picker with and without romaji.
5. (a) The floating settings test: fixed, `c2c8d084`. `FloatingWordsOptionsFitTest` runs the real `FloatingOverApps` at German 2.0, taps `floating_customize` then `lyrics_learn`, and checks the choices stay inside the panel (the panel's edge is the right edge of the first choice). (b) The remote test: fixed. `LayerChipsLayoutTest.theRemoteGoesAcrossTheRowAndOnDownOutOfIt` presses Down from the last chip of the row and asserts focus lands below all the chips, not back along the row. The stacked layout's Down, Down is `stackedTheRemoteGoesDownThem`, and the picker's is `WordsAsPickerLayoutTest.stackedTheRemoteGoesDownThem`.
6. Segments share top and bottom: fixed, `c2c8d084`. `WordsAsPickerLayoutTest` at English 1.3 with `fromRomaji = true`: every segment has the same top and bottom.
7. The ChatGPT mark beside the label, no overlap: fixed, `c2c8d084`. Measured first: on `main` the mark overlaps the label in the row layout (`SegmentedButton` puts its content's children over one another). The Column and the mark are now in a Row. The test asserts the mark's left edge is at or past the label's right edge in the row and the stack. Picture: `shots/1321/review-after-de-2.0-both-stacks-with-mark-menu.png`.
8. Test time: fixed, `c2c8d084`. The fit classes use `WordsOptions` alone with `createComposeRule` (one case per locale and scale: 16 x 2 = 32 per class); the real-screen classes are plain and few.

   | Class | Tests | Time |
   |---|---|---|
   | `LayerChipsFitTest` | 32 | 19.0 s |
   | `WordsAsPickerFitTest` | 32 | 17.1 s |
   | `LayerChipLookTest` | 8 | 13.4 s |
   | `FloatingWordsOptionsFitTest` | 1 | 12.8 s |
   | `LayerChipsLayoutTest` | 13 | 4.7 s |
   | `LayoutChoiceBoundaryTest` | 6 | 2.6 s |
   | `WordsAsPickerLayoutTest` | 13 | 1.8 s |
   | `WordsAsPickerTest` | 4 | 1.7 s |
   | `WordsAsPickerGlyphTest` | 4 | 0.3 s |

   The nine together: 73 s of test time (class-by-class sums). Before, the four classes of the PR's first two commits took about 139 s (the old `LayerChipsFitTest` with 96 full-screen cases, the old picker fit class, and the two layout classes). So the PR adds about 66 s less than it did, not more, and the target (under 1 minute added to CI) holds: the new classes replace the old ones.
9. Shared code, one class per file: fixed, `c2c8d084`. `LyricsLayersTestSupport.kt` holds `textLayout()`, the word-break check, `APP_LANGUAGES` (the 16 locales; `CardToolsFitTest` uses it too), `OptionsHost`, `assertChipsFit`, `assertChoicesFit` and `assertOneGroup`. Each test class is in its own file named after it.

## Checks on the last commit (`52d5e86e`)

1. PIT on the changed lines: 69 mutants, 69 killed.
2. `:app:detekt`, `:app:lintDebug`, `:app:noUnsafeCalls`: BUILD SUCCESSFUL. The baseline did not grow; no `@Suppress`, no `!!` (the `assertOneGroup` helper had two, replaced by `checkNotNull`, in `52d5e86e`).
3. The touched classes (LayerChips*, WordsAsPicker*, LayoutChoiceBoundary, FloatingWordsOptionsFit, LayerChipLook, LyricsWordsOptionsTest, TvTest, FloatingMenuTest, LyricsToolsTest, CardToolsFitTest, LyricsOptionsTest) and `:pitest-changed-lines:test` (23 tests): pass.
4. Kover: not the whole suite (too long here). With the touched classes only, every changed line of `LyricsScreen.kt` has an instruction covered (115 instrumented changed lines, 0 uncovered). CI runs the real gate.
5. English 1.0 picture: pixel-identical to the "before" picture (`review-after-en-1.0-menu.png` against `picker-before-en-1.0-menu.png`, no differing pixel; the PNG bytes differ only in encoding).
6. Not checked: a real phone, light and pure black themes, RTL (no RTL locale), a real remote.
