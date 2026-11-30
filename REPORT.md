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

## Second review (the full diff, on `fix/layer-chips-fit`)

Head after this round: see the last line of this section. Test counts at the end. Pictures: `shots/1321/second-review-{before,after}-{de,nl}-200dp-2.0-mark-menu.png` (a 200 dp window, font scale 2.0, ChatGPT's mark shown, the lyrics menu card; "before" is the code at `764b6dad`).

### What I measured (findings 1 and 2)

"Width" is the width the options have. The lyrics menu has 64 dp less than its window (296 dp in a 360 dp window), so a 200 dp window is 136 dp of options and a 240 dp window is 176 dp. I also drew 200 and 240 dp of options, as the finding says. Font scale 2.0 throughout, the Show as picker with ChatGPT's mark on the written choice, and the three layer chips, all stacked at these widths. "Breaks" is a label that takes a second line inside a word, or is cut with an ellipsis.

| Language | Options width | Mark drawn (before) | Words that break (before) |
|---|---|---|---|
| en, es, fr, it, nl, pl, pt-BR, tr, de, ru | 136 dp (200 dp window) | 0 x 14 dp (gone) | the written choice's label (Original, Originale, Origineel, Oryginał, Orijinal, Оригинал) in every one of them; also the chips' labels (Readings, Translation, Übersetzung, Tłumaczenie, Перевод, ...) |
| in, ja, ko, zh-CN, zh-TW, hi | 136 dp | 14 x 14 dp | ja, ko, zh-CN, zh-TW: the Latin-letters label (4 characters over 2 lines); in: Bacaan, Terjemahan |
| ru | 176 dp (240 dp window) | 4 x 14 dp (cut) | none |
| every other language | 176 dp | 14 x 14 dp | the translation chip's label only: Translation (en), Traducción (es), Übersetzung (de), Traduzione (it), Tłumaczenie (pl), Terjemahan (in) |
| all 16 | 200 dp and 240 dp | 14 x 14 dp | none |

So finding 1 is real, and finding 2 is real at 136 dp and, for the translation chip, at 176 dp. At 200 and 240 dp of options (which is what the finding names, read as the options' width) both hold. In a 200 dp window (136 dp of options) the mark was gone in ten languages.

After the fix (`cd48dd71`, `486e731f`): the mark is 14 x 14 dp in all 16 languages at 136, 176, 200 and 240 dp; no label breaks inside a word or is cut, on one line each (checked in a probe over the 16 languages and 4 widths, then held by `NarrowWindowTest` in de, nl, ru, pl, en).

### What I changed

1. Finding 1: fixed, `cd48dd71`. In `StackedWords` the label has `Modifier.weight(1f, fill = false)`, so the mark is measured first and the label takes what is left. `WordsAsButton`'s `Column` has the same weight, for a row. a. Measured first (the table). b. The tests below fail without the fix: `NarrowWindowTest` fails 6 of 6 on the code at `764b6dad` ("the mark's width in 136.0.dp expected 14.0 but was 0.0", and 4.0 in Russian at 176 dp). c. `NarrowWindowTest` holds the narrow case in de, nl, ru, pl and en, and below the usual font (0.85); the 360 dp test stays.
2. Finding 2: fixed, `cd48dd71`, with a small change and not a limit. A label that does not fit shrinks (`TextAutoSize.StepBased`, one line, 0.25 sp steps) down to its size at the usual font, which is the size it has at font scale 1, and no further, before it would break inside a word. At 136 dp the German "Übersetzung" is drawn at 72 px and still whole. A label that fits is unchanged: English at 1.0 is pixel-identical to the old picture (no differing pixel against `picker-before-en-1.0-menu.png`). The cost: in a very narrow stack a long label (Origineel) is smaller than a short one (Kana), as the Dutch picture shows. I chose that over a broken word. `486e731f` takes the smaller of the two sizes with `minOf`, with no branch, so that no mutant is left on a comparison that gives the same value when the two sizes are equal.
3. Finding 3: fixed, `cd48dd71`. `LayerChipsLayoutTest.inGermanAtThreeAndAFifthTheStackedChipsLettersStayInTheirSlotAndTheLabelsAreOnOneLine`, plain runner, German at 3.2: each stacked chip's label on one line, starting 48 dp from the chip's start, and each letter (あ and Aa) on one line and no wider than its 24 dp slot. Without the `Density(..., fontScale = 1f)` override it fails: "Aa is on more than a line, expected 1 but was 2". With it, it passes.
4. Finding 4: fixed, `cd48dd71`. `WordsAsPickerGlyphTest` no longer compares the test's own list to itself: it looks for each glyph by its choice's content description among the drawn nodes, and checks that the other glyphs are not in that choice. By hand, with the glyph `Text` removed, 2 of its 4 tests fail; with `AsChoice.glyph` returning "", 4 of 4 fail.
5. Finding 5: rejected, nothing changed. The finding says the check on the outline pixel (`getPixel(chip.width / 2, 0) == outlineVariant`) is exact only at 1 px per dp, and that the other pixel tests are pinned to `mdpi`. I measured: the first pixel row of the chip is the outline colour at 1.0 (mdpi), 2.625 (420dpi), 2.8125 (450dpi) and 3.0 (xxhdpi) px per dp (`ffd9d5e3` in all four, the outline's colour; the border is 1 dp, so 1, 3, 3 and 3 rows of it). And the other pixel tests are pinned to `xxhdpi`, not `mdpi`: their offsets (`hasIn(..., scale = 3, ...)`) are in 3 px per dp. Pinning this test to `mdpi` would not make it more exact, and the two tests that read the same chip would no longer share a density.

### Test counts

1. `:app:detekt`, `:app:lintDebug`, `:app:noUnsafeCalls`: BUILD SUCCESSFUL; the detekt baseline did not grow; no `@Suppress`, no `!!`.
2. The changed and touched classes (LayerChipsFitTest, LayerChipsLayoutTest, WordsAsPickerFitTest, WordsAsPickerLayoutTest, WordsAsPickerGlyphTest, WordsAsPickerTest, LayoutChoiceBoundaryTest, FloatingWordsOptionsFitTest, LayerChipLookTest, LyricsWordsOptionsTest, NarrowWindowTest, TvTest, FloatingMenuTest, LyricsToolsTest, CardToolsFitTest, LyricsOptionsTest): 462 tests in 16 classes, 0 failed, 0 skipped. `NarrowWindowTest` is 7 of them; `LayerChipsLayoutTest` has one test more.
3. Kover, with those classes only: 120 changed instrumented lines in `LyricsScreen.kt`, none without a covered instruction.
4. `tools/pitest-changed-lines` on the branch is `main`'s, as the parent pushed it (`git diff origin/main...HEAD -- tools` is empty).

## Mutants on 764b6dad7

Method. PIT on the 205 changed lines of `LyricsScreen.kt` (`git diff origin/main -U0`), `-PmutateTests=` the nine plain-runner classes that can kill them, after `./gradlew --stop`, at `486e731f`, with `main`'s own filter (not mine):

| Filter | Generated | Killed | Not killed |
|---|---|---|---|
| `main`'s (as on the branch) | 89 | 78 | 11 |
| mine from `1a651901`, put back in the working tree for one run, not committed | 69 | 69 | 0 |

The 11 that survive on `main`'s filter are all code the Compose compiler adds, none the app's own (below). The 20 that my rules take out are those 11 and 9 more that the tests kill anyway. Note on the CI list: its line numbers (1052, 1056, 1150, 1371, 1384, 1406, 1422, 1428, 1440) are the ones of `a84e8b6a`. At `764b6dad7` those lines hold other code (1052 is `})`, 1150 is an `AppIcon`), so the list reads as the run on `a84e8b6a`; the code moved with the refactor in `c2c8d084`. I matched each by its code. The "now" column is the line at `486e731f`.

| # | CI line, mutant | What it is | Now | Test that fails on it, or the rule that covers it |
|---|---|---|---|---|
| 1 | 1052 integer subtraction to addition | the app's: the gap count of the fit check, `needs.size - 1` | 1082 | `LayoutChoiceBoundaryTest`. By hand (`+ 1`): 6 of its 6 tests fail |
| 2 | 1056 changed conditional boundary | the app's: `it <= share`, chips | 1083 (one helper now for chips and picker) | `LayoutChoiceBoundaryTest`. By hand (`<`): 6 of 6 fail. The two sides differ by one pixel and are reached: a row at the exact width `whole`, a stack at `whole - 1` px, at 1.0, 2.625 and 2.8125 px per dp |
| 3 | 1150 negated conditional | the app's: chip height `if (stacked) 48.dp else 56.dp` | 1166 | `LayerChipLookTest` (48 dp stacked, at least 56 dp in a row) |
| 4 | 1151 negated conditional | the app's: filled when on, outlined when off | 1167 | `LayerChipLookTest` (pixels of both) |
| 5 | 1154 negated conditional | the app's: the content colour on and off | 1170 | `LayerChipLookTest` (pixels) |
| 6, 7 | 1371 negated conditional, twice | the app's: `script?.glyph ?: "文"` | gone | `WordsAsPicker` takes a non-null `Script`, so there is no branch and no fallback glyph; `WordsAsPickerGlyphTest` holds each script's own glyph |
| 8, 9 | 1383 negated conditional, twice | the app's: the mark's room counts only for the written choice with a mark | 1424 (two) | `LayoutChoiceBoundaryTest` (killed in PIT) |
| 10 | 1384 changed conditional boundary | the app's: the picker's `<=` | 1083, the same helper as 2 | `LayoutChoiceBoundaryTest`, picker with and without the mark, at the exact width and one pixel less |
| 11 | 1406 `AsChoice.getGlyph` replaced by "" | the app's | 1445 | `WordsAsPickerGlyphTest`. By hand (`glyph` returns ""): 4 of 4 fail |
| 12 | 1422 bitwise OR to AND | Compose's: `WordsAsButton`, line 1466, a `$dirty` comparison ORed with another | 1466 | bytecode below; my rule `GeneratedCode` "a mask compared, ORd with another check, is Compose" (`aMaskComparedAndOrdWithAnotherCheckIsCompose`, in `15105408`) |
| 13 | 1428 removed call to `Text` | the app's: the glyph's `Text` in a segment | 1474 | `WordsAsPickerGlyphTest`. By hand (the `Text` removed): 2 of its 4 fail (Japanese and Korean in a row) |
| 14 | 1440 removed call to `updateScope`, no coverage | Compose's: the end of a restart group | 1502 (and 4 more like it) | my rule `isJunk`: `ScopeUpdateScope::updateScope` (`composesRestartOfAComposableOnChangedLinesIsntMutatedButTheAppsOwnCallIs`) |

The 11 survivors with `main`'s filter, with the bytecode at the place (`javap -c -p` of `LyricsScreenKt`, the offsets are bytecode, PIT's `index` counts instructions):

| Line, method (PIT index) | Mutant | Bytecode | Rule that covers it |
|---|---|---|---|
| 1458 `ChatGptMark` (99, 103) | negated conditional, removed `updateScope` | `150: invokeinterface Composer.endRestartGroup` / `155: dup` / `156: ifnull 174` / `161: invokedynamic` / `166: invokeinterface ScopeUpdateScope.updateScope` | `ifnull` on the duplicated `endRestartGroup()` result: `duplicatesRestartScope` (`aRestartScopeDuplicatedToBeCheckedForNullIsCompose`, `1a651901`). `updateScope`: `isJunk` |
| 1181 `LayerChip` (351, 357) | same two | `537: endRestartGroup` / `542: dup` / `543: ifnull 564` / `556: updateScope` | same two |
| 1442 `WordsAsPicker` (552, 560) | same two | `958: endRestartGroup` / `963: dup` / `964: ifnull 988` | same two |
| 1085 `SideBySideIfTheyFit` (212, no coverage) | removed `updateScope` | `333: endRestartGroup` / `338: dup` / `339: ifnull 361` | `isJunk` |
| 1502 `WordsAsPill` (187, no coverage) | removed `updateScope` | `303: endRestartGroup` / `308: dup` / `309: ifnull 331` | `isJunk` |
| 1188 `StackedWords` (75, 76) | bitwise AND to OR, negated conditional | `118: iload 6` (the last int, `$default`) / `120: bipush 8` / `122: iand` / `123: ifeq 137`; `$default` has no name in the local variable table | `maskParameter`, "the last int after the Composer is Compose's `$default`" (`theLastIntAfterTheComposerIsComposesDefaultsEvenWithoutAName`, `1a651901`) |
| 1466 `WordsAsButton` (354) | bitwise OR to AND | `515: iload 9` / `517: ldc 3670016` / `520: iand` / `521: ldc 1048576` / `524: if_icmpne` ... `534: bipush 112` / `536: iand` / `537: bipush 32` / `539: if_icmpne` / `547: ior` (two `$dirty` comparisons, as Kotlin's 0 or 1, ORed, stored for `remember`'s keys) | the ternary rule of row 12 (`15105408`) |

The five tests that fail on the app's own mutants are all plain `@Config` methods; PIT cannot run the cases of a `ParameterizedRobolectricTestRunner` class (the earlier finding stands). The two mutants on my own `if (usual < largest)` showed on the first run with `main`'s filter (91 generated, 78 killed, 13 not): a comparison of two sizes that give the same value when they are equal, which I replaced with `minOf` (`486e731f`), so the run above has 11, all Compose's.

Head of `fix/layer-chips-fit`: `486e731f`.

## Third review (`764b6dad7..486e731f`, answered on `fix/layer-chips-fit`, head `4798fe68`)

### Finding 1: the label checks could not fail. Measured, then fixed.

**1a. Measurement.** I removed `autoSize` from the label `Text` by hand and ran `NarrowWindowTest` (7 tests then) and the German 3.2 chip test of `LayerChipsLayoutTest`. All 8 passed. The reviewer is right. A line limit of one line breaks a word where the room runs out and drops the rest, so `lineCount` is 1, `isLineEllipsized(0)` is false and line 0 fits whatever happens.

**1b. Fix.** `assertWhole` (`LyricsLayersTestSupport.kt`) now also asks that the last line ends where the label does: `getLineEnd(lastLine, visibleEnd = true) == label.length`. `NarrowWindowTest` and the German 3.2 test use it. I did not use `didOverflowWidth`: I added it first, and it is true for "Original" at 296 dp, where the label is whole (the same false positive as before for Hindi). It is not in the tests. I did not use `assertWordsWhole`: it reads every text on the screen, and here only the labels of the two stacks matter.

The shrinking is now gone from the app (finding 3 replaced `autoSize`), so "autoSize removed" means every label judged to fit at the largest size (`labels.all { true }`). Result, measured:

| Test class | Tests that fail on it |
|---|---|
| `NarrowWindowTest` | 7 of 10: de 136 dp ("Original is cut short"), nl 136, en 136, pl 176, ru 176, de 176, and the too-narrow test (size 11 sp, not 5.5 sp). The other 3 (de at 296 dp at 2.0 and at 1.0, en at 0.85) pass, rightly: nothing there needs shrinking |
| `LayerChipsLayoutTest`, German 3.2 at 360 dp | none. The labels fit at the full size in 296 dp (the stack picks 11 sp), so this test cannot see the shrinking. It keeps its job: the letters' slot, one line, and each label whole. The shrinking is held by `NarrowWindowTest`, which has the narrow windows |

### Finding 2: no ellipsis. Fixed.

The stacked label `Text` has `overflow = TextOverflow.Ellipsis` again. Test: `NarrowWindowTest.inAWindowTooNarrowForTheUsualSizeALabelEndsInAnEllipsisAndTheStackIsAsSmallAsItGoes`: German, 2.0, 90 dp of options (30 dp for a label). A label has `isLineEllipsized(0)`, every label is on one line, and every label is at 5.5 sp, the size at the usual font. By hand, without `overflow`: that test fails ("no label is cut").

### Finding 3: one size for a stack. Fixed.

`rememberStackedSize(labels, width)` (`LyricsScreen.kt`) picks the size once per stack: from `labelSmall` down in 0.25 sp steps to its size at the usual font (`labelSmall / fontScale`, never above `labelSmall`), the first at which every label fits on one line in the room the stack leaves it. That room is the stack's width less its padding twice, the glyph's slot and the gap (as the pixels the layout rounds them to), and less the mark (14 dp and 4 dp) for the written choice. If none fits, the smallest. `SideBySideIfTheyFit` now also tells its content how wide the row is, which is all the stack needed, so there is no second layout pass: the measuring is one `TextMeasurer` call per label and step, inside a `remember` keyed on the labels, the width, the style and the density. Layer chips and picker pills both take the size, and `StackedWords` draws its label at that size with `maxLines = 1` and the ellipsis; `autoSize` is gone. `rememberTextWidth` now returns a remembered lambda, so it can be a `remember` key.

Sizes each stack chose (what the label's layout reports, `layoutInput.style.fontSize`; the sp are scaled by the font scale, 2.0 here):

| Window (options), language | Choices (pills) | Chips |
|---|---|---|
| 200 dp (136), German | 6.75 sp | 5.75 sp |
| 200 dp (136), Dutch | 6.25 sp | 8.25 sp |
| 200 dp (136), English | 6.75 sp | 6.75 sp |
| 240 dp (176), German | 11 sp | 9.25 sp |
| 240 dp (176), Polish | 11 sp | 9.25 sp |
| 240 dp (176), Russian | 10.25 sp | 11 sp |
| 360 dp (296), German, 2.0 and 1.0 | 11 sp | 11 sp |

(In Dutch the chips are bigger than the choices because "Origineel" with its mark is the stack's tightest label; the three choices are one size, and so are the three chips.) The pictures: `shots/1321/third-review-after-de-200dp-2.0-mark-menu.png` and `third-review-after-nl-200dp-2.0-mark-menu.png`.

Tests (`NarrowWindowTest`, plain runner): in every case each stack's labels have one size and are whole, the mark is 14 dp and beside the label, and for a size below the usual one a step bigger would not fit one of the stack's labels (so it is the largest that fits: it fails on `<=` to `<` and on a start from the smallest). At 360 dp (296 dp of options) the German labels are `labelSmall` at 2.0 (stacked) and at 1.0 (a row). English 1.0: the menu has no differing pixel against `picker-before-en-1.0-menu.png`.

### Finding 4: kept as it is. No change, nothing written about it in the code.

### Finding 5: reworded.

The KDoc of the 0.85 test says what it checks: below the usual font the label keeps its own size and does not grow. And it checks that now: both stacks' size is `labelSmall`, which fails without `minOf` (12.94 sp, the size at the usual font, which is bigger). Before, nothing checked it.

### Test counts

- The 10 related classes: 124 tests, 0 failed (`NarrowWindowTest` 10, `LayerChipsLayoutTest` 14, with the 2 parameterized fit classes, `WordsAsPickerLayoutTest`, `LayoutChoiceBoundaryTest`, `LayerChipLookTest`, `WordsAsPickerGlyphTest`, `FloatingWordsOptionsFitTest`, `WordsAsPickerTest`).
- `:app:detekt`: 0 code smells. `:app:lintDebug`: passes. No `!!` in the files changed.
- Kover (`reportDebug.xml` from those classes): all 133 instrumented changed lines of `LyricsScreen.kt` (against `main`) have `ci > 0`.

### Mutants on this round's lines

By hand, each in `rememberStackedSize` or `StackedWords`, with the plain-runner tests that failed (`NarrowWindowTest` and `LayerChipsLayoutTest` run):

| Change | Tests that fail |
|---|---|
| every label judged to fit (`labels.all { true }`) | 7 of `NarrowWindowTest`, listed above |
| `<= width - beside - after` to `<` | 2: en 136 dp ("a step bigger than 6.25 sp still fits"), pl 176 dp |
| the room without `- after` (the mark) | 3: nl, en, ru ("cut short") |
| the room without the glyph's slot, or with 2 gaps and not 3 | 6 each |
| `minOf(...)` removed | 1: the 0.85 test (12.94 sp) |
| the fallback `smallest` to `largest` | 1: the too-narrow test |
| `overflow = Ellipsis` removed | 1: the too-narrow test |
| `copy(fontSize = size)` removed (the label stays at 11 sp) | 7 |

PIT on the changed lines (`origin/main`'s filter, `mutateTests` the 8 plain-runner classes): 104 generated, 95 killed. First run: 105 and 93 killed, with 2 TIMED_OUT and 1 survivor on the `generateSequence(...).takeWhile` of the sizes: `- step` to `+ step` or `takeWhile { true }` made the sequence endless. `4798fe68` builds the sizes as a list (`(0..steps).map { largest - it * STEP }`), so a changed step gives other sizes and the tests catch it, and there is no `>=` left to compare. Of the mutants on the lines this round changed (34), 32 are killed, all by plain-runner classes: `NarrowWindowTest` (the size, the room, the ellipsis, the width passed on), `LayerChipLookTest` (the stacked height, `stackedSize != null`), `LayoutChoiceBoundaryTest` (the fit check), `WordsAsPickerTest` (the mark's room and the remembered width). The other 2 and 7 more from before are Compose's, as in the section above (9 not KILLED in all):

| Line, method | Mutant | Bytecode (`javap -c -p`) | Rule that covers it |
|---|---|---|---|
| 1480 `ChatGptMark`, 1206 `LayerChip`, 1464 `WordsAsPicker` | removed `updateScope`, 1464 also a negated conditional | `endRestartGroup` / `dup` / `ifnull` / `updateScope`: ChatGptMark `150`/`155`/`156`/`166`, LayerChip `537`/`542`/`543`, WordsAsPicker `960`/`965`/`966` | `isJunk` (`updateScope`) and `duplicatesRestartScope` (`ifnull`) |
| 1085 `SideBySideIfTheyFit`, 1525 `WordsAsPill` | removed `updateScope`, no coverage | `333`/`338`/`339` and `342`/`347`/`348` | `isJunk` |
| 1213 `StackedWords` | `iand` to `ior`, negated conditional | `iload 8` (the last int, `$default`) / `bipush 16` / `iand` / `ifeq 172` (`153`..`158`) | `maskParameter` |
| 1488 `WordsAsButton` | `ior` to `iand` | `iload 9` / `ldc 3670016` / `iand` / `ldc 1048576` / `if_icmpne`, two `$dirty` comparisons ORed | the ternary rule of row 12 above |

`tools/` is as `main` has it. The rules named are on the parent's PR #1315, not here.

Head of `fix/layer-chips-fit`: `4798fe68`.

## Issue #1346: the "Translate into" value broke inside a word

Same PR (#1338), same branch `fix/layer-chips-fit`.

### Cause

A menu row's value ("App-Sprache" in German) sits beside its name if it fits there, and under the name if not. Under it, the value gets the row's width less the row's padding, the chevron and the mark. At 200 dp and font scale 2.0 that is about 100 dp, and "Sprache" at 14 sp (28 sp drawn) does not fit in it. Android's line breaker does not break at a hyphen unless hyphenation is on, so it broke "App-Sprache" at the width: "App-Spra" / "che". The value has the same problem in the other languages: "Kingdo" / "m)" for "English (United Kingdom)", "приложени" / "я" for Russian, and "アプリの言" / "語" for Japanese. The chevron of the ChatGPT row was also clipped at the row's end (a small "˅" cut in the "before" picture).

### Change

1. A value breaks at its hyphen (`Hyphens.Auto`): "App-" / "Sprache".
2. A value is drawn in the largest size, in 0.25 sp steps, where its widest word fits the room it has under the name. It never goes above its own size and never below the size it has at the usual font (`style / fontScale`). Its lines keep the same closeness as that size has them (line height scaled with the size).
3. The room is worked out from the row: its width less the padding, the chevron with its gap, and the mark's width as drawn (the mark's width is measured, not assumed).
4. The size search is the one the PR already had for the stacked labels, moved to `FittingSize.kt` (`rememberLargestSize`) and used by both; `rememberValueSize` is the value's part. The private text-measurer helper in `LyricsScreen.kt` moved there too.

Why not move the value under the title or leave it as it is: I looked at the pictures of the three options. Under the title the value already is, at 200 dp, and it is the width that breaks it. The break at the hyphen at a size 0.5 sp under the usual one reads best ("App-" / "Sprache"), and a shrink alone makes "App-Sprache" tiny. So: hyphen first, then a shade smaller where that is not enough. "App-Sprache" ends at 13.5 sp, half a step under the usual 14 sp, and "English (United Kingdom)" goes down further because "Kingdom)" has no hyphen to break at.

The Settings page uses the same row (`MenuRow` in `SettingsScreen.kt`), so its values got the same fix; its margins are 20 dp, and it has no mark.

### Test that failed before and passes after

`MenuValuesFitTest` (16 languages at 200 dp and 240 dp), font scale 2.0, each menu value (the translate-into value with a picked language and with none, the translator with ChatGPT and with Google Translate, the lines' timing in seconds, and the untranslated list), on laid-out lines: no value breaks inside a word. A word ends at a space, after a hyphen or at a Unicode word boundary (so Japanese and Chinese, with no spaces, are one word each). A hyphen of Android's own drawn at a line's end counts as a break inside the word, and fails (`assertValuesWhole`); only a hyphen that is in the value's own text is a place to break. The untranslated row's ellipsis at the end of the row is by design, so only its first language is held whole there.

- Before (`4798fe68` sources): 19 of 32 cases fail. 200 dp: de, en, es, fr, hi, in, it, ja, ko, nl, pl, pt-rBR, ru, tr, zh-rCN, zh-rTW. 240 dp: ja, ru, zh-rTW. German at 240 dp passes before and after.
- After: 32 of 32 pass. Each case also asserts how many values it looked at, so an empty look cannot pass.

Failure examples before: `de 200 dp ... "App-Sprache" as [App-Spra, che] breaks inside a word`, `en 200 dp ... "English (United Kingdom)" as [English, (United, Kingdo, m)]`, `ru 240 dp ... "Язык приложения" as [Язык, приложени, я]`, `ja 240 dp ... "アプリの言語" as [アプリの言, 語]`.

### Pictures (`shots/1346/`, taken with the app's own menu, `before-*` and `after-*`)

| Picture pair | Result |
|---|---|
| `de-200dp-2.0-app` | before: "App-Spra" / "che", ChatGPT's chevron cut. After: "App-" / "Sprache", the chevron whole. **Changed.** |
| `de-200dp-2.0-longest` | the longest value ("English (United Kingdom)", picked): before cut inside "Kingdom"; after 3 lines "English" / "(United" / "Kingdom)" in a smaller size. **Changed.** |
| `de-240dp-2.0-app`, `de-240dp-2.0-longest` | byte-identical before and after (the words fit). |
| `ru-200dp-2.0-app`, `ru-240dp-2.0-app`, `ja-240dp-2.0-app` | before: broken inside a word. After: whole, a size smaller. **Changed.** |
| `de-360dp-1.0-app`, `de-360dp-1.0-longest`, `de-360dp-2.0-app`, `de-360dp-2.0-longest` | a phone's full width at the usual and the largest font: byte-identical before and after. |
| `de-tv-menu` (TV layout, 960 dp) | byte-identical before and after. |

The row's look where it fits today did not change by one pixel.

### Other rows and languages checked

- All 16 languages and both widths: `MenuValuesFitTest`, above. The **More** row has no value at its end (its chevron is its own); the rows under it show their percent whole in the pictures, before and after.
- A long name with no hyphen: "English (United Kingdom)" (above, the largest fit, 3 lines).
- Not changed, reported: the untranslated row shows a list of languages that ends in an ellipsis at the row's end by design ("Deutsch, 日…" can cut inside a word there). The labels of the rows ("Überset-" / "zen in") are hyphenated by the PR's earlier means and were not touched.

### Tests, every class

- Full `:app:testDebugUnitTest` at the head: 5606 tests, 4 skipped, 0 failed (includes `PatternsOnThePhoneTest`: the code has no regex).
- `LayerChipsLayoutTest`, `LayerChipsFitTest`, `NarrowWindowTest`, `FloatingMenuTest`, `MenuValuesFitTest`, `MenuValuesNarrowTest`, `SettingsValuesNarrowTest`: pass.
- `:app:detekt`: 0 smells. `:app:lintDebug`: passes. No `!!`, no `@Suppress`.
- Kover: every changed instrumented line (39) has `ci > 0`.

### Per changed line: the test that fails without it

I ran the "before" sources against the new plain tests (5 of the 10 plain tests of `MenuValuesNarrowTest` and `SettingsValuesNarrowTest` fail before the fix: the largest-fit, the hyphen, the Japanese one, the chevron's room and the Settings one; the other 5 hold what must not change or the new chevron and dismiss lines. 24 of the 42 tests in the three classes fail before, 19 of them the cases above).

| Change | Fails without it |
|---|---|
| `Hyphens.Auto` on the value | `aWordWithAHyphenBreaksAtItAndKeepsAlmostTheUsualSize`, 19 cases of `MenuValuesFitTest` |
| the size steps (`rememberLargestSize`, `SIZE_STEP`, the lower bound `style / fontScale`, the upper bound `minOf`) | `aLanguageWithNoHyphen...` (a step bigger does not fit), `...OneWordAndIsDrawnWhole...SmallerSize`, `belowTheUsualFontTheValueKeepsItsOwnSizeAndDoesNotGrow`, `whereTheWordsFitAtTheLargestFont...KeepsTheUsualSize` |
| the words of a value (`replace("-", "- ").split(' ')`) | the hyphen test and `SettingsValuesNarrowTest` |
| the room: row width less padding (`inset * 2`) | `SettingsValuesNarrowTest` (20 dp margins) |
| the room: less the chevron and its gap | `theChevronHasItsRoomAfterTheValue`, `SettingsValuesNarrowTest` |
| the room: less the mark's width (`markWidth`, `onSizeChanged`) | `aLanguageWithNoHyphen...` (the flag's width) |
| `lineHeight` scaled with the size | `aLanguageWithNoHyphen...`, the hyphen test, `SettingsValuesNarrowTest` |
| the chevron `AppIcon` | `theChevronIsDrawnRightAfterTheValue` (a pixel check: with the icon removed it fails "nothing is drawn after ChatGPT") |
| `onDismissRequest = { expanded = false }` | `backingOutOfTheChoicesClosesThem` (the back key to the popup's window; with the lambda empty it fails) |
| `clickable { expanded = true }` and `menu { expanded = false }` | `tappingTheRowOpensItsLanguagesAndPickingOneClosesThem` |
| `LyricsScreen.kt`'s stacked size now through `rememberLargestSize` | `NarrowWindowTest` (10 tests), `LayerChipsLayoutTest` |

### Mutants

PIT (`origin/main`'s filter; the plain classes `MenuValuesNarrowTest`, `SettingsValuesNarrowTest`, `NarrowWindowTest`, `LayerChipsLayoutTest`) on the changed lines of `FittingSize.kt`, `SettingsScreen.kt` and `LyricsScreen.kt`: 29 mutants generated, 28 killed (97%). The first run left three: the chevron's `AppIcon` call removed and the dismiss lambda with no coverage (both now killed by the two tests above), and the one below.

One mutant stays: `FittingSize.kt` line 44, `<=` to `<` in `widthOf(it, sized) <= room` of `rememberValueSize`. It differs only where a word's width in pixels is exactly the room, to the pixel. No real language, window or font gives that, and a test would have to be built round one chosen number, so it is expected to stay. (The same line for the stacked labels, in `rememberStackedSize`, is held by `NarrowWindowTest`, which asserts a step bigger does not fit.)

The compose-compiler mutants on the earlier rounds' lines are as in the "Mutants on 764b6dad7" section; the lines of this issue produced none.

### Heads

`fix/layer-chips-fit`: `f28ae96f`. This branch: its head commit.

## Fourth review (`486e731f..f28ae96f`, answered on `fix/layer-chips-fit`)

The review read `f28ae96f`. Its five findings were taken. The final code of the round is `f78d424a`; the fifth review (next section) goes on from there.

### Finding 1: a value on two or more lines had no chevron. Confirmed, fixed.

Confirmed in the pictures: the text took the whole width of the row, so the chevron after it was pushed out of it. At `f28ae96f` `aValueOnTwoLinesHasItsChevronToo` ("App-Sprache" at 200 dp, 2.0) and `theLongestValueOnThreeLinesWithItsFlagHasItsChevronToo` fail; the one-line test passes, as the reviewer said. The fix is a layout of its own, `MarkedValue` (`LabelAndValue.kt`): it measures the mark and the chevron first, and hands the words what they leave of the row. The words are always in the room that is left, so the chevron follows them on the last line. Each of the three is placed as a row centers its children (`Alignment.CenterVertically.align`): a plain `(height - child) / 2` put the text and the chevron one pixel higher at 360 dp, and that pixel showed in the pictures that must stay the same.

### Finding 2: the first frame had a width of 0. Confirmed, fixed.

The mark's width was written from `onSizeChanged`, so the first frame was drawn with no room taken off for it, and the next with. Now the room is the text's own constraints (`MarkedValue` gives the words a `BoxWithConstraints`), so no state is written during layout. `markWidth`, `inset * 2` and the chevron constants are gone from the room's arithmetic. A first version of this (a `SubcomposeLayout` that measured the mark in a slot of its own, then composed it again in the row) put two `destination-icon` nodes in the tree and failed `SettingsScreenTest`; the final one composes the mark once.

Test: `aValueIsDrawnInOneSizeFromTheFirstFrameWithAMarkOrWithout` (`SettingsValuesNarrowTest`, 280 dp, 2.0, the clock stopped, the first frame and six more). Before: the value is drawn in `[13.75, 11.25]` sp; after: in one size.

### Finding 3: only a hyphen in the value's own text, or Android's hyphenation as a last resort?

What Robolectric does: with `GraphicsMode.NATIVE` it uses Android's real line breaker and its hyphenation patterns, so a long German word in a narrow width with `Hyphens.Auto` does end a line in a drawn hyphen (measured: the line's width is more than its letters' width, `lettersWide`). The lyrics menu check (`assertValuesWhole`) rejects that drawn hyphen. `WordsWhole.kt`'s `assertWordsWhole` accepts one: it is for the labels, which are hyphenated by design.

Decision: hyphenation as a last resort is wanted, as a letter cut off is worse. It is held by a test that names it, `whereNotEvenTheSmallestSizeFitsAWordItIsHyphenatedAndNotCutOff` (Settings, 200 dp, 2.0: the value is in the smallest size, on more than one line, with a hyphen drawn, no letter lost). The fifth review made the code say the same: see finding 1 there.

### Finding 4: the surviving mutant, `<=` to `<` in `valueSize`. Killed.

`FittingSizeTest.aRoomAsWideAsTheWidestWordKeepsTheSizeAndAPixelLessTakesAStepOff`: a room as wide as the widest word, measured at the full size, gives the full size; a pixel less takes a step off.

### Finding 5: the room could be a pixel too large at fractional densities. Fixed.

The room is now the text's own constraints, so nothing is summed from rounded parts. `atADensityThatIsNotWholeTheValueIsSizedForTheRoomItsTextHas` (208 dpi, density 1.3) holds it: the widest word is no wider than the text, and the text and its chevron end where the row ends. At `f28ae96f` it fails at the last assertion (`expected:<218.0> but was:<242.0>`, the chevron out of the row), the widest-word assertions before it pass there.

### Pictures (`shots/1346/`, retaken at `f78d424a`)

Against the `after-*` of the third review, changed: `de-200dp-2.0-app`, `de-200dp-2.0-longest`, `de-240dp-2.0-longest`, `de-360dp-2.0-longest`, `ru-200dp-2.0-app`, `ru-240dp-2.0-app`: each now ends in a chevron, and nothing else moved. `de-240dp-2.0-app` changed more: "App-Sprache" is no longer on one line with its chevron cut off, but on two ("App-" / "Sprache") at the full size, with its chevron, as the mark and the chevron now take their room before the words. Unchanged: `ja-240dp-2.0-app`, `de-360dp-1.0-app`, `de-360dp-1.0-longest`, `de-360dp-2.0-app`, `de-tv-menu`.

Against the `before-*`: byte-identical, `de-360dp-1.0-app`, `de-360dp-1.0-longest`, `de-360dp-2.0-app`, `de-tv-menu`. `de-360dp-2.0-longest` differs only by the chevron (box 900,1557 to 924,1571), `de-240dp-2.0-longest` only by the chevron (540,1613 to 564,1627).

### Checks at `f78d424a`

- Full `:app:testDebugUnitTest`: 5616 tests, 4 skipped, 0 failed. `:app:detekt` and `:app:lintDebug` pass. Every changed instrumented line (56) has `ci > 0`.
- PIT on the changed lines (the plain classes, `MarkedValueTest` included): 53 mutants, 53 killed. The one survivor of the earlier round, a generated key chain of the `SubcomposeLayout`'s lambda, went with the `SubcomposeLayout`.

## Fifth review (`f28ae96f..f78d424a`, then the parent's second part; answered on `fix/layer-chips-fit`)

### Finding 1: hyphens in Settings. Taken, with one change to the decision.

**Measured first.** I made the value `Hyphens.None` above the smallest size, as decided. Five tests failed at once: `MenuValuesFitTest` for de at 200 and 240 dp and nl at 200 dp, and two of `MenuValuesNarrowTest` ("App-Sprache" no longer breaks at its hyphen). Android breaks at a hyphen that is in the text only with hyphenation on (the `LabelText` comment says the same of "Song-Probleme"). So a value with a hyphen of its own keeps `Hyphens.Auto`.

**First part (`5faebf80`).** Auto only at the smallest size or with a hyphen of its own. `MenuValuesNarrowTest` now reads `layoutInput.style.hyphens`: "English (United Kingdom)" is `None`, "App-Sprache" is `Auto`. The first fails on `f78d424a` (it was `Auto`).

**Second part (the parent's, `9df586ab`).** At the usual font the smallest size is the only size, so the first part still gave `Auto` to every value there. The rule is now the one the comment states, and the size no longer matters: `valueHyphens(value, style, room, widthOf)` is `Auto` if the value has a hyphen, or a word of it (the split of `valueSize`: spaces, and after each hyphen) is wider than the room; `None` otherwise. `rememberValueStyle` gives the size, the line height and the hyphenation in one remembered style. `smallestSize` is gone: nothing else used it.

**Tests, through Settings.**
- `SettingsValuesHyphensTest` (usual font, de, plain runner): at 200 dp every value with no hyphen whose words fit is `None`; at 100 dp a value with a word wider than its room is `Auto` and has no letter cut off.
- `SettingsValuesFitTest` (16 languages, 200 and 240 dp, font 2.0 and 1.0, 64 cases): each value's hyphenation is the rule's; where every word fits, no break is inside a word and no hyphen of Android's is drawn.
- `FittingSizeTest`: the rule at the pixel (a room as wide as the word is `None`, a pixel less is `Auto`; a word of a value counts, not the value).
- `MenuValuesFitTest` now also runs at the usual font (64 cases).
- Settings' value has a tag, `MENU_VALUE_TAG` (the first version of the guard picked texts by color, and found texts that are not values).

**Do they fail before?** On `5faebf80`: `SettingsValuesHyphensTest`'s first test fails, and 32 of the 32 font-1.0 cases of `SettingsValuesFitTest` fail (33 failed of 66 run); the font-2.0 cases and the second half of the narrow test pass there, as the first part already held them. On `f78d424a`: `MenuValuesNarrowTest.aLanguageWithNoHyphenAndLongWordsIsDrawnInTheLargestSizeThatFitsItsWords` fails (the style was `Auto`). `SettingsValuesFitTest` at font 2.0 has no failing case on `f78d424a`: Robolectric drew no hyphen of its own there, so the drawn-hyphen check alone could not have shown it. It stays as the guard.

**Does a Settings value have both a hyphen and a word Android could hyphenate at a line's end at 200 dp?** No. A scan of every value Settings draws with its default state, in the 16 languages, at 200 and 240 dp, at both fonts, found no value with a hyphen in its text. The hyphenated values are in the lyrics menu ("App-Sprache" in German, with the same code): `MenuValuesFitTest` holds them at both fonts, 21 languages to translate into each: no hyphen of Android's drawn, none broken inside a word. The scan did not choose a different language in Settings' rows (a row picked in the test), so a hyphen in such a value is not shown to be absent.

**Found, not fixed: Chinese, Japanese and Korean values break between letters.** At the largest font, 4 of the 32 cases have a Settings value broken between two letters of such a script, by Android: ko at 200 dp ("시스템 기" / "본값") and 240 dp ("6개 중 0개 켜" / "짐"), zh-rCN and zh-rTW at 240 dp ("在 YouTube Music 中播" / "放"). It is not hyphenation (no hyphen is drawn) and the guard lets it pass; the value's words all fit whole, and Android still breaks the line where the room runs out. A fix is a line-break rule per script, and no GitHub issue is made by this round (the brief says none): it is left for the parent to file.

**`REPORT.md`**: the line of the Issue #1346 section that said "A drawn hyphen at a line's end counts as a hyphen break" is corrected. **PR body**: the fourth review's finding 3 was already handled at `f28ae96f2`: the strict test was there, and the last-resort hyphenation has a named test.

### Finding 2: an unbounded width. Taken.

With no limit to the width (a horizontal scroll), `MarkedValuePolicy` built `Constraints(maxWidth = Int.MAX_VALUE - taken)`, which Compose cannot encode. It now gives the words `Constraints.Infinity` when `!constraints.hasBoundedWidth`. `MarkedValueTest.aRowWithNoLimitToItsWidthLaysItsWordsOutOnOneLine` (a `MarkedValue` in a `horizontalScroll`, the words a sentence wider than the 100 dp window): one line, the room is `Constraints.Infinity`. It fails on `f78d424a`.

### Finding 3: `minIntrinsicWidth = maxIntrinsicWidth`. Kept, with a comment.

The comment says why the narrowest is one line: how the words wrap is known only once they are measured in a room.

### Finding 4: `@NonRestartableComposable` on `MarkedValue`, `ValueMark`, `ValueChevron`. Kept, reasons given.

None reads state in its own body. Each has the app's sentence in its KDoc: "It reads only what it's handed, so it's never redrawn alone." (as `NowPlayingBar` has).

### Finding 5: `rememberLargestSize` lost its `widthOf` key. Fixed.

The key is back at the caller, `Triple(widthOf, labels, width)` in `rememberStackedSize`, and the KDoc says the key is what the text measurer it asks is. No test: swapping the measurer without a change of density, style or labels cannot be done from a test of the screen, and the line is not a branch.

### Finding 6: no action.

A room narrower than the mark and the chevron gives the words 0 px. In Settings this needs a row narrower than about 84 dp (the reviewer's figure; the 100 dp row of `SettingsValuesHyphensTest` still gives the words room), which no real window gives, and the old `Row` did the same.

### Finding 7: the density test's last assertion. Measured: it can fail, kept.

On `f28ae96f` (the old `Row`) `atADensityThatIsNotWholeTheValueIsSizedForTheRoomItsTextHas` fails at its last assertion, `expected:<218.0> but was:<242.0>`: the text and its chevron end 24 px past the row's end, and the assertions before it pass there. So the assertion is the one that can fail, and the widest-word one cannot. Kept as it is.

### Pictures

Nothing moved. At `9df586ab` the 12 value pictures of the lyrics menu and four Settings pictures (German, 200 dp and 360 dp at 2.0, 200 dp and 100 dp at 1.0) are byte-identical to the same pictures with the previous hyphen rule (`5faebf80`), and to the pictures of the previous round. 360 dp (1.0 and 2.0) and the TV picture are still byte-identical to `before-*`. The four Settings pictures are added as `settings-de-*` (one set: before and after are the same bytes).

### Checks at `9df586ab`

- Full `:app:testDebugUnitTest`: 5716 tests, 4 skipped, 0 failed (includes `PatternsOnThePhoneTest`). `:app:detekt` and `:app:lintDebug` pass. Every changed instrumented line (57) has `ci > 0`. No `!!`, no `@Suppress`, no function of `config/detekt/baseline.xml` touched.
- PIT on the changed lines (plain classes `MenuValuesNarrowTest`, `SettingsValuesNarrowTest`, `SettingsValuesHyphensTest`, `FittingSizeTest`, `NarrowWindowTest`, `LayerChipsLayoutTest`, `MarkedValueTest`, `LabelAndValueTest`): 59 mutants, 59 killed.
- The PR's CI at `9df586ab`: every job succeeded (build, test, lint, fuzz, CodeQL, the rest), `mutants` included; `extension` and `matcher` were skipped.

### Heads

`fix/layer-chips-fit`: `9df586ab`. `scratch/1321-shots`: its head commit.

## Sixth review (`9df586ab..00549b3b`, answered on `fix/layer-chips-fit`)

### Nit 1: the KDocs of `FittingSize.kt`. Taken.

`rememberLargestSize` and `rememberValueStyle` now say what their keys hold. The density does not cover the text measurer: the measurer also depends on the layout direction and the font family resolver, so those are keys too, next to the density, the style and the labels.

### Nit 2: "redrawn" to "recomposed". Taken.

`LabelAndValue.kt:74` and `SettingsScreen.kt` (the KDocs of `ValueMark` and `ValueChevron`). The same word was in two places of `CrosstuneScreen.kt` (lines 930 and 946); changed there too, so the word is the same in every place.

### Nit 3: the imports of `MarkedValueTest.kt`. Taken. The five imports are sorted.

## Found on the TV (`crosstune-tv`, Android 16, 960x540 dp, German, D-pad)

These three bugs are on `main` too. They are in the lyrics menus this PR reworks, so they are here, in `5199da4e`. Tests are in the new `LyricsMenusOnTvTest` (18 tests, Robolectric, keyboard input like `TvTest`). I ran it on `9df586ab`'s `LyricsScreen.kt` and `SettingsScreen.kt` (with the new helper kept so it compiles): 16 of 18 fail, 2 pass (named below).

### TV bug 1: focus falls to **Schließen** when a menu closes with focus inside it. Fixed.

- Cause: the menu's rows leave the tree when the menu closes, and Compose gives focus to whatever is first. The first thing was the **Schließen** button.
- Fix: `LyricsActions` keeps one `FocusRequester` per bar button (`learn`, `study`, `visuals`) and tracks with `onFocusChanged` whether focus is inside the open menu. `close()` (Back, and every `MenuAction`'s `onClose()`) asks the opener's button for focus first, then closes. If focus was not in the menu (touch), nothing is requested.
- Tests: Back from a row of each of the three menus; next visual, dropping a visual, hiding the visuals, fixing the microphone; Back with the remote already on the bar button. All of them assert that **Lesungen und Übersetzung**, **Lernen** or **Visuals-Optionen** is the only focused node. Fail on `9df586ab`: yes, all except `backWithTheRemoteOnTheBarButtonClosesItsMenuAndKeepsItThere`, a guard that passes there (the remote is already on the button).
- Actions that leave the screen or hide the bar:
  - **Nur Visuals**: the bar goes away, only the full-screen "show the words" tap area is left, and focus lands on it. That is right, it is the only thing there. Select or Back shows the words again and the remote goes to the bar's Visuals button. On `main` it went nowhere after that; this is a fourth bug I found while answering where focus goes (`fromVisuals` in `LyricsScreen`). Tests: `onlyVisualsLeaves...`, `backFromOnlyVisuals...`, `afterTheWordsAreBack...`. All fail on `9df586ab`.
  - **Diesen Song üben**: the menu closes with the remote on the Study button, then the practice screen replaces the lyrics screen. Back from practice lands on Study through the existing `practised` mechanism (Issue #1137). Test: `practisingTheSong...`. Fails on `9df586ab`.
  - **Choose lines**: opens a sheet (its own window). The remote is put on Study first, so when the sheet is dismissed it is on Study. Test: `chooseLinesAndBack...`. Fails on `9df586ab`.

### TV bug 2: the focus ring covers the first and last pixels of an edge-to-edge row. Fixed.

- Cause: Material3 1.5's ripple draws the ring inside the clickable: `InsetRing(outerStrokeInset 0, outerStrokeWidth 2, innerStrokeInset 1, innerStrokeWidth 3)` dp, so it covers 4 dp inside the bounds. `MenuCard`'s rows reached the card's content edge, so the ring was over the content. (The pills and chips already have the app's own `focusRing`, drawn outside.)
- Fix: `Modifier.reachingBy(FOCUS_RING_ROOM)` in `Components.kt` makes the row's touch area and ring 4 dp wider on each side (it measures wider, reports the smaller size, places at -4 dp) and the row pads its content back by 4 dp, so the content does not move. Applied to `MenuAction`, `MenuSwitch`, the **Mehr** row of `WordsSizes`, `MenuRow` (the room is `4 dp - inset`, so rows with the 20 dp inset are unchanged) and `UntranslatedRow`. The floating options share `WordsOptions`, so they are covered by the same rows. The other `inset = 0.dp` rows (`StepsRow` at line 681 and the settings row at 527) were checked: sliders keep their own 2 dp border ring and the track starts inside it, so they are left alone.
- Tests: for each of the three cards, every focusable row has content that starts and ends at least 4 dp inside its bounds, the content's left edge stays at the card's 16 dp padding, and no pixel of the words is under the ring (skipping the card's rounded corners). `theFocusRingTakesNoMoreOfARowThanTheRoomItIsGiven` reads the library's ring and checks that it is 4 dp. Fail on `9df586ab`: the three card tests, yes; the calibration test passes there (it reads the library, not the app).
- A side effect: `MenuValuesNarrowTest.atADensityThatIsNotWhole...` measured the row's end, which is now 4 dp further (5 px at 1.3), by design. The test adds `FOCUS_RING_ROOM`; the text and chevron positions it checks did not change (`00549b3b`).

### TV bug 3: Up from **Visuals-Optionen** did not land on the last row. Fixed.

- Cause: focus search went to the nearest focusable above the button, and the card's last row (**Visuals ausblenden**) is below the fold at 540 dp, so it was not a candidate.
- Fix: the bar's row has `focusProperties { if (menu == VISUALS && state.visuals) up = visualsLast }` after `focusGroup()`; `VisualsMenu` gives its last action that requester. The card scrolls it into view.
- Test: `upFromTheVisualsButtonLandsOnTheLastRowOfTheMenuEvenWhenItIsBelowTheFold`. Fails on `9df586ab`: yes.

### Pictures

The 12 menu pictures and the four Settings pictures (unfocused) retaken at `00549b3b` are byte-identical to the ones of the fifth review. Only a row's touch area and its focus ring changed. No picture of the ring itself: the pixel test checks it.

### Checks at `00549b3b`

- My first full run was not valid: two Gradle runs at once ran out of memory and the test executors were killed (exit 137). All numbers below are from one Gradle at a time.
- Full `:app:testDebugUnitTest`: 5734 tests, 4 skipped, 0 failed. Kover: 0 missed lines in the whole app. `:app:detekt` and `:app:lintDebug` pass. No `!!`, no `@Suppress`, no function of `config/detekt/baseline.xml` touched.

### Heads

`fix/layer-chips-fit`: `00549b3b`. `scratch/1321-shots`: its head commit.

## Issue #1357: Korean, Japanese and Chinese values broken inside a word (`00549b3b..c2df25d6`, `fix/layer-chips-fit`)

### What I measured first (`00549b3b`, Robolectric native layout, `SettingsValuesFitTest`'s way)

I drew every Settings value (5 per window) for the 16 languages, 200 and 240 dp, at font 2.0 and 1.0 (320 rows), and every value of the lyrics menu with each of the 21 translation languages and both translators (4185 rows), and kept each row's size and lines. A line "ends inside a word" where Unicode (ICU word break) has no boundary there.

| Case | At `00549b3b` | Why the test let it pass |
|---|---|---|
| ko 200 dp, 240 dp, font 2.0, "시스템 기본값" | "시스템 기" / "본값", "시스템 기본" / "값" | allowance for any Hangul, Han or kana |
| zh-rCN, zh-rTW 240 dp, font 2.0, "在 YouTube Music 中播放" | "…中播" / "放" | same |
| ko 200 dp, 240 dp, font 1.0, "YouTube Music에서 재생" | "Music에" / "서 재생", "에서 재" / "생" | same (not in the issue) |
| zh-rCN, zh-rTW 240 dp, font 1.0, same value | "中播" / "放" | same (not in the issue) |
| ja 200 dp, 240 dp, both fonts, "システムのデフォルト" | "システムのデ" / "フォルト" and others | the word is wider than its room at the smallest size, so the test skipped it |

So the issue's four cases are right, and there are ten more rows of the same cause. The lyrics menu's values are not broken anywhere (`MenuValuesFitTest` has no allowance and passes; 0 rows broken inside a word).

### Cause

Android breaks Chinese, Japanese and Korean where the room runs out, as the scripts allow. The app picks a size where each word between spaces fits, and that does not decide where a line ends in those scripts.

### Fix (`FittingSize.kt`, used by every `MenuRow`, so Settings and the lyrics menu)

1. Korean and Japanese: a value with Hangul or kana gets `LineBreak.Simple.copy(wordBreak = Phrase)` (`valueLineBreak`). Chinese and Latin values keep the style's own rule, so Latin breaks as before.
2. Chinese (a value in Han, Hangul or kana, `isBrokenBetweenLetters`): `valueSize` also asks where the lines end (`rememberLineEnds` draws the text in the room) and takes the largest size, a step of 0.25 sp at a time, down to the usual size at the usual font, where none ends inside a word (ICU word boundary). A Latin value is never asked: it is sized by its words as before.

### What it costs and keeps (measured after, same 320 + 4185 rows)

- Lyrics menu: 0 rows changed.
- Settings: 14 rows changed. 12 changed only their line break (ko, ja by phrase). 2 changed size: zh-rCN and zh-rTW at 240 dp at font 2.0, 14.0 sp to 12.75 sp (5 steps; 25.5 sp on screen, still 1.8 times the usual 14 sp): "在 YouTube" / "Music 中播放". Every other value, in the 16 languages and both fonts, has the same size and the same lines, and every Latin value has the same bytes of layout.
- Result: no value of ko or ja breaks inside a word, in any of the 16 x 5 x 4 Settings rows. Chinese is whole at font 2.0.

### Still allowed, and why (`SettingsValuesFitTest`)

2 of 64 cases: zh-rCN and zh-rTW at 240 dp at font 1.0 ("中播" / "放"). The value is already in the usual size, the smallest it is given, and Android has no phrase rule for Chinese. `SettingsValuesFitTest` now allows a break between letters only for Chinese (Han with no Hangul or kana) in the smallest size; before, any of the four scripts at any size. ko and ja are held to no break inside a word.

Not changed, seen in the pictures: names of rows (labels, not values) in Chinese, Japanese and Korean also wrap between letters ("找不到歌曲" / "时"). That is how the script is set, and it is not what the issue is about.

### Tests

- `ValuesInLettersTest` (11 cases, Robolectric): the lines of each fixed value, phrase only for ko and ja, a smaller size only for the Chinese ones. **All 11 fail on `00549b3b`.**
- `SettingsValuesFitTest`, tightened: 6 cases fail on `00549b3b` (ko 200 and 240 dp, both fonts; zh-rCN and zh-rTW 240 dp, font 2.0). The ja cases are skipped by its own "every word fits" guard, so `ValuesInLettersTest` holds them.
- `FittingSizeTest`: the size rule with a fake line-end function (a line ends inside a word above 12.5 sp, so the size is 12.5 sp; none ends there, so the size is kept; the smallest where none fits), a Latin value never asks, the phrase rule by script, the real line ends.

### What Robolectric can show, and what it cannot

It runs Android's real native text layout (minikin and ICU), and it does apply the phrase rule: with it, "시스템 기본값" is "시스템" / "기본값" and "システムのデフォルト" is "システムの" / "デフォルト" (measured with and without the rule on the same input). It does not show: the phrase dictionary and fonts of a real phone (the test font is not Noto CJK, so 12.75 sp is Robolectric's width, and the phone may give another size or break); that Android before 13 ignores the rule (then Korean and Japanese break as they did, and nothing else changes); whether the phone's Korean phrase rule is the same as the one Robolectric has, which the issue also calls open. **The phone check is the parent's:** ko, ja, zh-rCN, zh-rTW, Settings, at the largest font in a narrow window (about 200 and 240 dp), on Android 13 or later, and once on Android 12 or earlier.

### Pictures (`shots9`)

16 pictures of Settings (ko, ja, zh-rCN, zh-rTW; 200 and 240 dp; font 2.0 and 1.0) before and after: 10 differ (ko 4, ja 4, zh-rCN and zh-rTW at 240 dp, font 2.0), 6 are byte-identical (the two Chinese languages at 200 dp, both fonts, and at 240 dp, font 1.0). In ko at 200 dp the difference is the one value row: "시스템 기" / "본값" is "시스템" / "기본값". In Chinese at 240 dp the value is on two lines, "在 YouTube" / "Music 中播放", and the rows under it move up.

### Checks

- At `ed94fa6a`, full chain with one Gradle at a time: `:app:testDebugUnitTest` 5748 tests, 4 skipped, 0 failed. Kover: 0 missed lines in the whole app. `:app:detekt` and `:app:lintDebug` pass. No `!!`, no `@Suppress`, no function of `config/detekt/baseline.xml` touched.
- PIT on the changed lines of `FittingSize.kt` (`FittingSizeTest`, `ValuesInLettersTest`, `SettingsValuesFitTest`, `SettingsValuesNarrowTest`, `SettingsValuesHyphensTest`, `MenuValuesNarrowTest`, `LabelAndValueTest`, `MarkedValueTest`): the first run killed 19 of 20; the survivor was "`rememberLineEnds` returns an empty list". `FittingSizeTest.theLineEndsAreWhereTheTextIsDrawnToEndItsLines` kills it: 20 of 20.
- `c2df25d6` adds that one test only; I ran `FittingSizeTest` and PIT on it, not the whole chain again. The PR's own CI runs the whole chain on it.

### Closes or Part of

Part of #1357. The issue's four cases are fixed in the layout I can run, but the Korean and Japanese phrase rule and the Chinese size are not seen on a phone yet, and two cases of the same cause (Chinese at 240 dp, font 1.0) are left, with the reason above. "Closes #1357" is fair once the phone check shows ko, ja and zh whole at the largest font and the two Chinese cases at the usual font are accepted.

