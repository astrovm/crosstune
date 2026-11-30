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

## Another bug, not fixed

The **Show as** picker above the chips (`WordsAsPicker`, a segmented row) has the same fault at the same size: in German at 2.0 its buttons read "Origi…", "Kana", "Latei…" (see the top of `before-de-2.0-menu.png` and `after-de-2.0-menu.png`; the two are the same there). Its labels are cut off by an ellipsis in a one-row segmented button, so it probably needs the same treatment (stack when a label does not fit). I did not file an issue, as asked. `WordsAsPickerTest` does not cover the largest font in German.
