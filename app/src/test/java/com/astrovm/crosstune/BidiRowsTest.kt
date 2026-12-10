package com.astrovm.crosstune

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.compose.material3.Text
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** A line's pieces put in rows, and each row in the order the bidi algorithm reads it, as one Text of the line would show them. */
@RunWith(RobolectricTestRunner::class)
class BidiRowsTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aWordInArabicOrHebrewCutLetterByLetterIsPutBackTogether() {
        assertEquals(listOf("تحت ", "夜"), wordsWhole(listOf("ت", "ح", "ت ", "夜")))
        assertEquals(listOf("שלום ", "עולם"), wordsWhole(listOf("ש", "ל", "ו", "ם ", "ע", "ו", "ל", "ם")))
        // Not across a space, nor onto or from a letter that reads left to right.
        assertEquals(listOf("夜", "ت", "a"), wordsWhole(listOf("夜", "ت", "a")))
        // A vowel sign stays with its letter, and the next letter with it.
        assertEquals(listOf("بَت"), wordsWhole(listOf("ب", "َ", "ت")))
        // An accent too, with any letter, but not on its own after a space.
        assertEquals(listOf("é", " ", "́"), wordsWhole(listOf("e", "́", " ", "́")))
        assertEquals(emptyList<String>(), wordsWhole(emptyList()))
    }

    @Test
    fun aZeroWidthJoinerOrNonJoinerKeepsAWordWhole() {
        // Persian writes a non-joiner inside a word: one piece, so no row ends inside it and the remote stops on it once.
        assertEquals(listOf("می\u200Cخواهم"), wordsWhole(listOf("م", "ی", "\u200C", "خ", "و", "ا", "ه", "م")))
        assertEquals(listOf("a\u200Db"), wordsWhole(listOf("a", "\u200D", "b")))
        // Not onto a space, either side of it.
        assertEquals(listOf("ت\u200C", " "), wordsWhole(listOf("ت", "\u200C", " ")))
        assertEquals(listOf(" ", "\u200Cت"), wordsWhole(listOf(" ", "\u200C", "ت")))
    }

    @Test
    fun aQuoteBetweenTwoHebrewLettersIsPartOfTheWord() {
        // Gershayim and geresh, typed as a quote and an apostrophe.
        assertEquals(listOf("צה\"ל"), wordsWhole(listOf("צ", "ה", "\"", "ל")))
        assertEquals(listOf("ג'ירפה"), wordsWhole(listOf("ג", "'", "י", "ר", "פ", "ה")))
        // Not one that only follows or only comes before a Hebrew letter, nor in Arabic.
        assertEquals(listOf("ש", "\"", "a"), wordsWhole(listOf("ש", "\"", "a")))
        assertEquals(listOf("ש", "\""), wordsWhole(listOf("ש", "\"")))
        assertEquals(listOf("夜", "\"", "ש"), wordsWhole(listOf("夜", "\"", "ש")))
        assertEquals(listOf("ت", "\"", "ت"), wordsWhole(listOf("ت", "\"", "ت")))
        assertEquals(listOf("ש\"", "a"), wordsWhole(listOf("ש\"", "a")))
        assertEquals(listOf("a\"", "ש"), wordsWhole(listOf("a\"", "ש")))
        // A quote with a space after it ends the word.
        assertEquals(listOf("ש", "\" ", "ל"), wordsWhole(listOf("ש", "\" ", "ל")))
    }

    @Test
    fun whatClosesAPhraseStaysWithTheWordBeforeIt() {
        assertEquals(listOf("مرحبا، ", "عالم"), wordsWhole(listOf("م", "ر", "ح", "ب", "ا", "، ", "ع", "ا", "ل", "م")))
        assertEquals(listOf("تحت؟", "夜!"), wordsWhole(listOf("ت", "ح", "ت", "؟", "夜", "!")))
        for (mark in listOf("؛", ".", ",", "?", ":", ";")) assertEquals(listOf("ت$mark "), wordsWhole(listOf("ت", "$mark ")))
        // Not after a space.
        assertEquals(listOf(" ", "،"), wordsWhole(listOf(" ", "،")))
    }

    @Test
    fun bracketsAndQuotesStayWithTheirWord() {
        // Around a word in Arabic, brackets, and quotes as Arabic writes them.
        assertEquals(listOf("(تحت)", " ", "«تحت»"), wordsWhole(listOf("(", "ت", "ح", "ت", ")", " ", "«", "ت", "ح", "ت", "»")))
        assertEquals(
            listOf("[ت]", " ", "{ت}", " ", "“ت”", " ", "‘ت’"),
            wordsWhole(listOf("[", "ت", "]", " ", "{", "ت", "}", " ", "“", "ت", "”", " ", "‘", "ت", "’"))
        )
        // As German writes them, the other way round.
        assertEquals(listOf("»Wort« "), wordsWhole(listOf("»", "Wort", "« ")))
        // What opens a question or an exclamation in Spanish.
        assertEquals(listOf("¿Qué? ", "¡Sí!"), wordsWhole(listOf("¿", "Qué? ", "¡", "Sí!")))
        // Not across a space.
        assertEquals(listOf("( ", "ت"), wordsWhole(listOf("( ", "ت")))
        assertEquals(listOf("ت ", ")"), wordsWhole(listOf("ت ", ")")))
        // A closing mark is held on to the word before, not to the word after it.
        assertEquals(listOf("ت)", "a"), wordsWhole(listOf("ت", ")", "a")))
    }

    @Test
    fun aLineIsCutWhereItsLettersChangeLevel() {
        val line = bidiLine(units(Ruby("夜", "よる"), Ruby("の "), Ruby("المسافرون "), Ruby("12 "), Ruby("تحت "), Ruby("空", "そら"), Ruby("  ")), rightToLeftApp = false)
        assertEquals(0, line.base)
        assertEquals(
            listOf(
                BidiPiece("夜", "よる", 0, 0, 0, 0, 0),
                // The spaces ending a unit stay with it, at their own level.
                BidiPiece("の ", null, 1, 0, 1, 0, 1),
                BidiPiece("المسافرون ", null, 3, 1, 2, 1, 2),
                // A number in the run reads left to right, and the space after it is in the run.
                BidiPiece("12 ", null, 13, 2, 3, 1, 3),
                // The space between the run and Japanese is the line's own.
                BidiPiece("تحت ", null, 16, 1, 4, 0, 4),
                BidiPiece("空", "そら", 20, 0, 5, 0, 5),
                // A unit of spaces alone is one piece.
                BidiPiece("  ", null, 21, 0, 6, 0, 6)
            ),
            line.pieces
        )
    }

    @Test
    fun aPartIsCutWhereItsLettersChangeLevelWithNoSpaceBetween() {
        // A word in Arabic and a number written onto it: two pieces, the number with the space after it, at the line's level.
        assertEquals(listOf(BidiPiece("تحت", null, 0, 1, 0, 1, 0), BidiPiece("12 ", null, 3, 2, 0, 1, 0)), bidiLine(units(Ruby("تحت12 ")), rightToLeftApp = false).pieces)
    }

    /** Each of [parts] a unit of its own. */
    private fun units(vararg parts: Ruby) = parts.map { listOf(it) }

    @Test
    fun aUnitOfPartsIsCutPartByPart() {
        // A word with a reading and the space after it, then two words in Arabic kept together.
        val line = bidiLine(listOf(listOf(Ruby("夜", "よる"), Ruby(" ")), listOf(Ruby("تحت "), Ruby("الى"))), rightToLeftApp = false)
        assertEquals(
            listOf(BidiPiece("夜", "よる", 0, 0, 0, 0, 0), BidiPiece(" ", null, 1, 0, 0, 0, 1), BidiPiece("تحت ", null, 2, 1, 1, 1, 2), BidiPiece("الى", null, 6, 1, 1, 1, 3)),
            line.pieces
        )
    }

    @Test
    fun aPieceWithAReadingIsNeverCut() {
        val line = bidiLine(units(Ruby("夜 تحت ", "よる")), rightToLeftApp = false)
        assertEquals(listOf(BidiPiece("夜 تحت ", "よる", 0, 0, 0, 0, 0)), line.pieces)
    }

    @Test
    fun aLineReadsTheWayItsFirstLetterWithAWayDoesOrTheAppsWay() {
        assertEquals(1, bidiLine(units(Ruby("12 تحت 夜")), rightToLeftApp = false).base)
        assertEquals(0, bidiLine(units(Ruby("12 夜 تحت")), rightToLeftApp = true).base)
        assertEquals(0, bidiLine(units(Ruby("12 ♪")), rightToLeftApp = false).base)
        assertEquals(1, bidiLine(units(Ruby("12 ♪")), rightToLeftApp = true).base)
    }

    @Test
    fun aPieceIsDrawnTheWayItsLevelReads() {
        assertEquals(TextDirection.Ltr, BidiPiece("夜", null, 0, 0, 0, 0, 0).direction)
        assertEquals(TextDirection.Rtl, BidiPiece("تحت", null, 0, 1, 0, 1, 0).direction)
        assertEquals(TextDirection.Ltr, BidiPiece("12", null, 0, 2, 0, 2, 0).direction)
    }

    @Test
    fun eachUnitGoesOntoTheNextRowWholeWhenItDoesNotFit() {
        fun rows(units: List<Int>, widths: List<Int>, room: Int) = bidiRows(units, units, widths, units.map { 0 }, room)
        // The first unit is two pieces.
        val units = listOf(0, 0, 1, 2)
        val widths = listOf(30, 30, 40, 20)
        assertEquals(listOf(listOf(0, 1, 2), listOf(3)), rows(units, widths, 100))
        assertEquals(listOf(listOf(0, 1), listOf(2, 3)), rows(units, widths, 99))
        // Wider than a row: a piece at a time, each alone when it's wider too.
        assertEquals(listOf(listOf(0), listOf(1), listOf(2), listOf(3)), rows(units, widths, 10))
        assertEquals(listOf(listOf(0, 1), listOf(2)), rows(listOf(0, 0, 0), listOf(10, 90, 10), 100))
        // As wide as a row, a unit is still whole, on a row of its own.
        assertEquals(listOf(listOf(0), listOf(1, 2)), rows(listOf(0, 1, 1), listOf(10, 50, 50), 100))
        assertEquals(emptyList<List<Int>>(), rows(emptyList(), emptyList(), 100))
    }

    @Test
    fun aUnitOfSeveralPartsWiderThanItsRowStaysWhole() {
        // As a word in brackets is, which the study sheet's fit makes fit, or cuts where a line breaker may.
        assertEquals(listOf(listOf(0, 1, 2)), bidiRows(listOf(0, 0, 0), listOf(0, 1, 2), listOf(10, 90, 10), listOf(0, 0, 0), 100))
        // One part cut where its letters change level still flows a piece at a time.
        assertEquals(listOf(listOf(0, 1), listOf(2)), bidiRows(listOf(0, 0, 0), listOf(0, 0, 0), listOf(10, 90, 10), listOf(0, 0, 0), 100))
    }

    @Test
    fun spacesAtARowsEndTakeNoRoom() {
        // A word and its space, then another: the space between them takes room, the one after the last doesn't.
        assertEquals(listOf(listOf(0, 1)), bidiRows(listOf(0, 1), listOf(0, 1), listOf(50, 40), listOf(10, 10), 100))
        assertEquals(listOf(listOf(0), listOf(1)), bidiRows(listOf(0, 1), listOf(0, 1), listOf(50, 41), listOf(10, 10), 100))
        // A word as wide as the row keeps its space on its row; a unit of spaces alone never starts one.
        assertEquals(listOf(listOf(0), listOf(1)), bidiRows(listOf(0, 1), listOf(0, 1), listOf(100, 10), listOf(10, 0), 100))
        assertEquals(listOf(listOf(0, 1)), bidiRows(listOf(0, 1), listOf(0, 1), listOf(100, 0), listOf(10, 10), 100))
        // Only a unit's last spaces hang: spaces inside it are as wide as its letters.
        assertEquals(listOf(listOf(0, 1)), bidiRows(listOf(0, 0), listOf(0, 0), listOf(60, 40), listOf(0, 10), 100))
        assertEquals(listOf(listOf(0), listOf(1)), bidiRows(listOf(0, 0), listOf(0, 0), listOf(60, 41), listOf(0, 10), 100))
        assertEquals(listOf(listOf(0), listOf(1)), bidiRows(listOf(0, 0), listOf(0, 0), listOf(60, 30), listOf(20, 0), 100))
    }

    @Test
    fun aRowIsOrderedAsTheBidiAlgorithmReadsIt() {
        fun line(vararg levels: Int) = BidiLine(levels.mapIndexed { at, level -> BidiPiece("w", null, at, level, at, level, at) }, 0)
        fun letters(row: List<Int>, line: BidiLine) = visualOrder(row, line).filterNot { it.spaces }.map { it.piece }
        // A run of right-to-left words turned around, and a number in it turned back.
        assertEquals(listOf(0, 4, 3, 2, 1, 5), letters(listOf(0, 1, 2, 3, 4, 5), line(0, 1, 1, 2, 1, 0)))
        assertEquals(listOf(0, 3, 4, 2, 1, 5), letters(listOf(0, 1, 2, 3, 4, 5), line(0, 1, 1, 2, 2, 0)))
        // Only the row's own pieces.
        assertEquals(listOf(4, 3), letters(listOf(3, 4), line(0, 0, 0, 1, 1)))
    }

    @Test
    fun aPiecesSpacesAreWhereTheirLevelPutsThemOrTheLinesAtARowsEnd() {
        fun letters(piece: Int) = Slot(piece, spaces = false)
        fun spaces(piece: Int) = Slot(piece, spaces = true)
        // Latin, a word in Arabic and a number after it, its space in the run, then Latin.
        val line = BidiLine(
            listOf(BidiPiece("a ", null, 0, 0, 0, 0, 0), BidiPiece("ت ", null, 2, 1, 1, 1, 1), BidiPiece("1 ", null, 4, 2, 2, 1, 2), BidiPiece("b ", null, 6, 0, 3, 0, 3)),
            0
        )
        assertEquals(
            listOf(letters(0), spaces(0), spaces(2), letters(2), spaces(1), letters(1), letters(3), spaces(3)),
            visualOrder(listOf(0, 1, 2, 3), line)
        )
        // At the row's end, the number's space is the line's, after the run.
        assertEquals(listOf(letters(0), spaces(0), letters(2), spaces(1), letters(1), spaces(2)), visualOrder(listOf(0, 1, 2), line))
    }

    /** Each piece drawn as a box 10 wide a letter, and as tall as its reading says, with its text as its tag, to focus by the keyboard. */
    private fun rows(line: BidiLine, width: Int = 100, space: Int = 10) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.width(width.dp)) {
                    BidiRows(line, space, Modifier.testTag("rows")) { piece ->
                        Box(Modifier.size((piece.text.length * 10).dp, (piece.reading?.toInt() ?: 10).dp).testTag(piece.text).focusable())
                    }
                }
            }
        }
    }

    /** Each piece drawn as a real Text at 40 sp, in a row [width] wide, with its text as its tag. */
    private fun texts(line: BidiLine, width: Int) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                val style = TextStyle(fontSize = 40.sp)
                val measurer = rememberTextMeasurer()
                val space = measurer.measure(" ", style).multiParagraph.maxIntrinsicWidth.roundToInt()
                Box(Modifier.width(width.dp)) {
                    BidiRows(line, space, Modifier.testTag("rows")) { piece -> Text(piece.text, style = style.copy(textDirection = piece.direction), modifier = Modifier.testTag(piece.text)) }
                }
            }
        }
    }

    /** That [word], with a space after it and too long for a row 200 wide, wraps inside its own Text, its letters in the row. */
    private fun wrapsInside(word: String) {
        texts(bidiLine(units(Ruby("$word ")), rightToLeftApp = false), width = 200)
        val box = at("$word ")
        assertTrue("$box", box.left >= 0f && box.right <= 200f)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aWordTooLongForItsRowWrapsInsideIt() = wrapsInside("w".repeat(20))

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun anArabicWordTooLongForItsRowWrapsInsideIt() = wrapsInside("ت".repeat(30))

    private fun at(tag: String): Rect = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    @Test
    fun rowsOfALineReadLeftToRightStartOnTheLeftWithEachPieceOnTheBottom() {
        rows(BidiLine(listOf(BidiPiece("aaaa", "20", 0, 0, 0, 0, 0), BidiPiece("bbbb", null, 4, 1, 1, 1, 1), BidiPiece("cc", null, 8, 1, 2, 1, 2), BidiPiece("ddddd", "30", 10, 0, 3, 0, 3)), 0))
        // The right-to-left run turned around on the first row, the last piece alone on the next.
        assertEquals(Rect(0f, 0f, 40f, 20f), at("aaaa"))
        assertEquals(Rect(40f, 10f, 60f, 20f), at("cc"))
        assertEquals(Rect(60f, 10f, 100f, 20f), at("bbbb"))
        assertEquals(Rect(0f, 20f, 50f, 50f), at("ddddd"))
        assertEquals(Rect(0f, 0f, 100f, 50f), at("rows"))
    }

    @Test
    fun rowsOfALineReadRightToLeftEndOnTheRight() {
        rows(BidiLine(listOf(BidiPiece("aaaa", null, 0, 1, 0, 1, 0), BidiPiece("bbbbbbbb", null, 4, 1, 1, 1, 1)), 1))
        // Wrapped, as wide as it may be, as a Text is, each row on its right.
        assertEquals(Rect(0f, 0f, 100f, 20f), at("rows"))
        assertEquals(Rect(60f, 0f, 100f, 10f), at("aaaa"))
        assertEquals(Rect(20f, 10f, 100f, 20f), at("bbbbbbbb"))
    }

    @Test
    fun aUnitGoesOntoTheNextRowWhole() {
        rows(BidiLine(listOf(BidiPiece("aaaa", null, 0, 0, 0, 0, 0), BidiPiece("bbbb", null, 4, 0, 1, 0, 1), BidiPiece("cccc", null, 8, 0, 1, 0, 1)), 0))
        // bbbb would fit beside aaaa, but not with cccc, which it's one with.
        assertEquals(Rect(0f, 10f, 40f, 20f), at("bbbb"))
        assertEquals(Rect(40f, 10f, 80f, 20f), at("cccc"))
    }

    @Test
    fun aRowOfALineReadRightToLeftIsAsWideAsItsRowWhenItsAlone() {
        rows(BidiLine(listOf(BidiPiece("aaaa", null, 0, 1, 0, 1, 0)), 1))
        assertEquals(Rect(0f, 0f, 40f, 10f), at("rows"))
        assertEquals(Rect(0f, 0f, 40f, 10f), at("aaaa"))
    }

    @Test
    fun aUnitWiderThanItsRowStaysInsideIt() {
        // A word in brackets, wider than the row, in a line that reads right to left.
        rows(BidiLine(listOf(BidiPiece("(", null, 0, 1, 0, 1, 0), BidiPiece("wwwwwwwww", null, 1, 2, 0, 2, 0), BidiPiece(")", null, 10, 2, 0, 2, 0)), 1))
        // Its opening bracket first, on the right; the closing one on the next row, on its right too, rather than off the left edge.
        assertEquals(Rect(90f, 0f, 100f, 10f), at("("))
        assertEquals(Rect(0f, 0f, 90f, 10f), at("wwwwwwwww"))
        assertEquals(Rect(90f, 10f, 100f, 20f), at(")"))
    }

    @Test
    fun aUnitOfSeveralPartsWiderThanItsRowIsDrawnWhole() {
        // A word in brackets, each bracket a part of its own, wider than the row: on one row, as the fit measured it.
        rows(bidiLine(listOf(listOf(Ruby("("), Ruby("wwwwwwwwww"), Ruby(")"))), rightToLeftApp = false))
        assertEquals(Rect(0f, 0f, 10f, 10f), at("("))
        assertEquals(Rect(110f, 0f, 120f, 10f), at(")"))
    }

    @Test
    fun aSpaceEndingARowIsAtTheLinesLevel() {
        // Latin, then a run of Arabic that wraps after its second word: the space after it is the line's, at the row's end, past it.
        val line = bidiLine(units(Ruby("ab "), Ruby("تحت "), Ruby("الى "), Ruby("بحر")), rightToLeftApp = false)
        rows(line)
        // A piece read right to left is drawn with its space on the left: الى's letters at 30, تحت's at 70.
        assertEquals(Rect(0f, 0f, 30f, 10f), at("ab "))
        assertEquals(Rect(20f, 0f, 60f, 10f), at("الى "))
        assertEquals(Rect(60f, 0f, 100f, 10f), at("تحت "))
        assertEquals(Rect(0f, 10f, 30f, 20f), at("بحر"))
    }

    @Test
    fun aPieceWithAReadingHasNoSpacesApartFromItsLetters() {
        // Its reading is centered over all of it, so its letters are all of it, beside the run it's in.
        rows(BidiLine(listOf(BidiPiece("aaa ", "10", 0, 2, 0, 1, 0), BidiPiece("b", null, 4, 1, 1, 1, 1)), 0))
        assertEquals(Rect(0f, 0f, 10f, 10f), at("b"))
        assertEquals(Rect(10f, 0f, 50f, 10f), at("aaa "))
    }

    @Test
    fun aWordAsWideAsItsRowKeepsItsSpaceOnItsRow() {
        rows(bidiLine(units(Ruby("wwwwwwwwww "), Ruby("x")), rightToLeftApp = false))
        // The word fills the first row, its space hangs past its end, and the next word starts the second row.
        assertEquals(Rect(0f, 0f, 110f, 10f), at("wwwwwwwwww "))
        assertEquals(Rect(0f, 10f, 10f, 20f), at("x"))
        assertEquals(Rect(0f, 0f, 100f, 20f), at("rows"))
    }

    @Test
    fun aPieceOfOnlySpacesTakesNoRoomAtARowsEndHoweverWideASpaceIsSaidToBe() {
        // Its spaces are all of it, as wide as it's drawn: here 20, where the line says a space is 0 wide.
        rows(bidiLine(units(Ruby("wwwwwwwwww"), Ruby("  ")), rightToLeftApp = false), space = 0)
        assertEquals(10f, at("rows").height)
    }

    @Test
    fun aLineEndingInASpaceAfterAWordAsWideAsItsRowIsOneRow() {
        rows(bidiLine(units(Ruby("wwwwwwwwww ")), rightToLeftApp = false))
        assertEquals(10f, at("rows").height)
    }

    @Test
    fun theKeyboardsNextGoesThroughThePiecesInTheLinesOrder() {
        rows(BidiLine(listOf(BidiPiece("a", null, 0, 0, 0, 0, 0), BidiPiece("b", null, 1, 1, 1, 1, 1), BidiPiece("c", null, 2, 1, 2, 1, 2), BidiPiece("d", null, 3, 0, 3, 0, 3)), 0))
        // Drawn a, c, b, d; read a, b, c, d.
        assertEquals(listOf(0f, 20f, 10f, 30f), listOf("a", "b", "c", "d").map { at(it).left })
        compose.onNodeWithTag("a").requestFocus()
        for (next in listOf("b", "c", "d")) {
            compose.onRoot().performKeyInput { pressKey(Key.Tab) }
            compose.onNodeWithTag(next).assertIsFocused()
        }
    }

    @Test
    fun aSpaceHasNothingForScreenReaders() {
        rows(BidiLine(listOf(BidiPiece("a ", null, 0, 0, 0, 0, 0), BidiPiece(" ", null, 2, 0, 1, 0, 1)), 0))
        fun hidden(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().parent?.config?.contains(SemanticsProperties.HideFromAccessibility)
        assertEquals(true, hidden(" "))
        assertEquals(false, hidden("a "))
    }

    @Test
    fun screenReadersReadThePiecesInTheLinesOrder() {
        rows(BidiLine(listOf(BidiPiece("a", null, 0, 1, 0, 1, 0), BidiPiece("b", null, 1, 1, 1, 1, 1)), 0))
        // b is drawn first, on the left, and read second.
        assertEquals(0f, at("b").left)
        assertEquals(0f, compose.onNodeWithTag("a").fetchSemanticsNode().parent?.config?.getOrNull(SemanticsProperties.TraversalIndex))
        assertEquals(1f, compose.onNodeWithTag("b").fetchSemanticsNode().parent?.config?.getOrNull(SemanticsProperties.TraversalIndex))
        assertEquals(true, compose.onNodeWithTag("rows").fetchSemanticsNode().config.getOrNull(SemanticsProperties.IsTraversalGroup))
    }
}
