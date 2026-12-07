package com.astrovm.crosstune

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

/** How a line is sized so its rows end between words, away from the screen. */
@RunWith(RobolectricTestRunner::class)
class LineFitTest {

    private val style = TextStyle(fontSize = 26.sp, lineHeight = 31.2.sp)
    private val room = 456
    private val noHope: (TextStyle) -> TextStyle = { error("no size fits ${it.fontSize}") }

    /** Each size drawn as big as it is. */
    private val asIs: (Float) -> Float = { it }

    /** A widest run that only fits at [most] sp and under, as wide as if it grew in step with its size. */
    private fun fitsAtMost(most: Float): (TextStyle) -> Float = { room * it.fontSize.value / (most + 0.1f) }

    @Test
    fun aLineThatFitsKeepsItsStyleAndIsMeasuredOnce() {
        var measures = 0
        assertSame(style, fittingStyle(style, 13.sp, room, asIs, { error("measured its widest") }, { measures++; true }, noHope))
        assertEquals(1, measures)
    }

    @Test
    fun aLineTooWideIsTheLargestSizeAStepSmallerThatFitsWithItsRowsAsFarApart() {
        // Every step from the smallest to one under the largest, as the largest that fits.
        for (step in 1..52) {
            val most = 26f - step * 0.25f
            val fitted = fittingStyle(style, 13.sp, room, asIs, fitsAtMost(most), { it.fontSize.value <= most }, noHope)
            assertEquals(most.sp, fitted.fontSize)
            assertEquals(31.2f * most / 26f, fitted.lineHeight.value, 0.001f)
            assertEquals(Hyphens.Unspecified, fitted.hyphens)
        }
    }

    @Test
    fun aWordThatShrinksInStepWithItsSizeIsMeasuredAFewTimes() {
        var widest = 0
        var fits = 0
        // 600 px at 26 sp fits 456 px at 19.76 sp: 19.75 is a step under it.
        val fitted = fittingStyle(style, 13.sp, room, asIs, { widest++; 600f * it.fontSize.value / 26f }, { fits++; it.fontSize.value <= 19.75f }, noHope)
        assertEquals(19.75.sp, fitted.fontSize)
        assertEquals(3, widest)
        assertEquals(2, fits)
    }

    @Test
    fun aWordExactlyAsWideAsTheRoomFitsAndIsGuessedAtFirst() {
        var widest = 0
        // 624 px at 26 sp shrinks to 480 px, the room, at 20 sp exactly: guessed there, and only 20.25 sp tried besides.
        val fitted = fittingStyle(style, 13.sp, 480, asIs, { widest++; 24f * it.fontSize.value }, { it.fontSize.value <= 20f }, noHope)
        assertEquals(20.sp, fitted.fontSize)
        assertEquals(3, widest)
    }

    @Test
    fun aWordAtABigFontIsGuessedAtByHowBigItsLettersAreDrawn() {
        // As Android draws sizes over 20 sp at a big font, growing them less.
        val drawn = { size: Float -> if (size > 20f) 20f + (size - 20f) / 4f else size }
        var widest = 0
        // 600 px at 26 sp, as drawn at 21.5: 456 px at 16.34 sp, so 16.25 sp.
        val fitted = fittingStyle(style, 13.sp, room, drawn, { widest++; 600f * drawn(it.fontSize.value) / 21.5f }, { it.fontSize.value <= 16.25f }, noHope)
        assertEquals(16.25.sp, fitted.fontSize)
        assertEquals(3, widest)
    }

    @Test
    fun whereAndroidLaysASizeOutWorseThanOneSmallerTheLargestThatFitsIsKept() {
        // As a word just too wide can be left running past the edge, while a size a little smaller lays it out well.
        val widest: (TextStyle) -> Float = { if (it.fontSize.value <= 20.5f) 400f else 500f }
        assertEquals(20.sp, fittingStyle(style, 13.sp, room, asIs, widest, { it.fontSize.value <= 20f && it.fontSize.value != 19.5f }, noHope).fontSize)
        assertEquals(19.75.sp, fittingStyle(style, 13.sp, room, asIs, widest, { it.fontSize.value < 20f || it.fontSize.value == 23f }, noHope).fontSize)
    }

    @Test
    fun theSizeIsAlwaysTheLargestThatFitsOfThoseItsWidestRunFits() {
        val random = Random(1495)
        repeat(2_000) { trial ->
            // The widest run fits from a step on, or at none; Android lays some of those out well, any of them.
            val from = random.nextInt(0, 54)
            val good = (0..52).filter { it >= from && random.nextFloat() < 0.4f }.toSet()
            fun step(style: TextStyle) = ((26f - style.fontSize.value) / 0.25f).toInt()
            val fitted = fittingStyle(style, 13.sp, room, asIs, fitsAtMost(26f - from * 0.25f), { step(it) in good }, { it.copy(hyphens = Hyphens.Auto) })
            val expected = good.minOrNull()
            if (expected == null) {
                assertEquals("$trial", 13.sp, fitted.fontSize)
                assertEquals("$trial", Hyphens.Auto, fitted.hyphens)
            } else {
                assertEquals("$trial: from $from, good $good", (26f - expected * 0.25f).sp, fitted.fontSize)
            }
        }
    }

    @Test
    fun aWordTooWideForEvenTheSmallestSizeIsDrawnThereAsHopelessSays() {
        val fitted = fittingStyle(style, 13.sp, room, asIs, { 1_000f }, { false }) { it.copy(hyphens = Hyphens.Auto) }
        assertEquals(13.sp, fitted.fontSize)
        assertEquals(15.6f, fitted.lineHeight.value, 0.001f)
        assertEquals(Hyphens.Auto, fitted.hyphens)
        // The smallest between two steps is the step over it.
        assertEquals(13.25.sp, fittingStyle(style, 13.1.sp, room, asIs, { 1_000f }, { false }) { it }.fontSize)
    }

    @Test
    fun aLineAndroidLaysOutBadlyAtEverySizeItsWordsFitIsHopelessToo() {
        val fitted = fittingStyle(style, 13.sp, room, asIs, fitsAtMost(20f), { false }) { it.copy(hyphens = Hyphens.None) }
        assertEquals(13.sp, fitted.fontSize)
        assertEquals(Hyphens.None, fitted.hyphens)
    }

    @Test
    fun aWordTooWideForAnySizeIsHyphenatedUnlessHyphensWouldBreakAWordThatFits() {
        val least = style.copy(fontSize = 13.sp)
        val wide = listOf(100f, 900f, 456f, 457f)
        // Only the runs wider than the room broken: the one too wide, and one a pixel too wide.
        for (broken in listOf(emptyList(), listOf(1), listOf(1, 3))) {
            assertEquals("$broken", Hyphens.Auto, hopelessStyle(least, wide, room) { assertEquals(Hyphens.Auto, it.hyphens); broken }.hyphens)
        }
        // A run that fits, even one as wide as the room, broken as well.
        for (broken in listOf(listOf(0), listOf(1, 2))) {
            val drawn = hopelessStyle(least, wide, room) { broken }
            assertEquals("$broken", Hyphens.None, drawn.hyphens)
            assertEquals(13.sp, drawn.fontSize)
        }
    }

    @Test
    fun theSmallestIsWhereAWordFitsOnlyThere() {
        val fitted = fittingStyle(style, 13.sp, room, asIs, fitsAtMost(13f), { it.fontSize.value <= 13f }, noHope)
        assertEquals(13.sp, fitted.fontSize)
        assertEquals(Hyphens.Unspecified, fitted.hyphens)
    }

    @Test
    fun anEmptyLineHasNoWidestRunToGuessBy() {
        assertEquals(25.75.sp, fittingStyle(style, 13.sp, room, asIs, { 0f }, { it.fontSize.value < 26f }, noHope).fontSize)
    }

    @Test
    fun theFirstStepSomethingHoldsAtIsWalkedToFromAGuess() {
        val from = { first: Int -> { step: Int -> step >= first } }
        for (guess in 0..10) {
            assertEquals("guess $guess", 4, firstHolding(10, guess, from(4)))
            assertEquals("guess $guess", 0, firstHolding(10, guess, from(0)))
            assertEquals("guess $guess", 10, firstHolding(10, guess, from(10)))
            assertNull("guess $guess", firstHolding(10, guess, from(11)))
        }
        // Each step tried once, walking out from the guess.
        val tried = mutableListOf<Int>()
        assertEquals(6, firstHolding(10, 3) { tried += it; it >= 6 })
        assertEquals(listOf(3, 4, 5, 6), tried)
        tried.clear()
        assertEquals(6, firstHolding(10, 8) { tried += it; it >= 6 })
        assertEquals(listOf(8, 7, 6, 5), tried)
        // Never past the first step, the line's own size, to a bigger one.
        tried.clear()
        assertEquals(0, firstHolding(10, 0) { tried += it; it >= -1 })
        assertEquals(listOf(0), tried)
    }

    @Test
    fun rowsMayEndBetweenWordsAsICUFindsThem() {
        assertEquals(listOf(0, 3, 8, 10), lineBreaks("We sail on"))
        assertEquals(listOf(0, 4, 9), lineBreaks("two-three"))
        assertEquals(listOf(0), lineBreaks(""))
        // Never at a no-break space, always after a zero-width one.
        assertEquals(listOf(0, 7), lineBreaks("We sail"))
        assertEquals(listOf(0, 5, 8), lineBreaks("Moon​lit"))
        // Between the letters of Chinese and Japanese, the words of Thai, and emoji.
        assertEquals(listOf(0, 1, 2), lineBreaks("夜空"))
        assertEquals(listOf(0, 3, 6, 9), lineBreaks("ฉันรักเธอ"))
        assertEquals(listOf(0, 2, 4), lineBreaks("🌙🌙"))
        // Right to left as well.
        assertEquals(listOf(0, 6, 10), lineBreaks("אנחנו שטים"))
        assertEquals(listOf(0, 4, 8), lineBreaks("نحن نبحر"))
    }

    @Test
    fun aRowEndingAnywhereButAtABreakEndsInsideTheRunAroundIt() {
        val breaks = listOf(0, 3, 8, 10)
        assertEquals(emptyList<Int>(), brokenRuns(emptyList(), breaks))
        assertEquals(emptyList<Int>(), brokenRuns(listOf(3, 8), breaks))
        assertEquals(emptyList<Int>(), brokenRuns(listOf(0), breaks))
        assertEquals(listOf(1), brokenRuns(listOf(5), breaks))
        assertEquals(listOf(0, 2), brokenRuns(listOf(1, 3, 9), breaks))
    }

    @Test
    fun rowsFitTheirRoomFromItsLeftEdgeToItsRight() {
        assertTrue(rowsInRoom(emptyList(), 456))
        assertTrue(rowsInRoom(listOf(0f..456f, 10f..300f), 456))
        assertFalse(rowsInRoom(listOf(0f..300f, -0.5f..300f), 456))
        assertFalse(rowsInRoom(listOf(0f..300f, 0f..456.5f), 456))
    }

    @Test
    fun aRowSurelyEndsWellAfterASpaceOrBetweenTwoChineseOrJapaneseLetters() {
        assertTrue(surelyBreaks("We sail", 3))
        assertFalse(surelyBreaks("We sail", 4))
        assertTrue(surelyBreaks("夜空の星", 2))
        assertTrue(surelyBreaks("夜カナ", 2))
        // Only one side Chinese or Japanese, or neither a space: left to the line breaker.
        assertFalse(surelyBreaks("夜a", 1))
        assertFalse(surelyBreaks("a夜", 1))
        assertFalse(surelyBreaks("Moon\u200Blit", 5))
        // Not a row's end at all.
        assertFalse(surelyBreaks(" We", 0))
        assertFalse(surelyBreaks("We ", 3))
    }

    @Test
    fun aSpaceBeforeWhatGluesToTheNextWordIsLeftToTheLineBreaker() {
        assertFalse(surelyBreaks("foo \u2060bar", 4))
        assertFalse(surelyBreaks("foo \uFEFFbar", 4))
        assertTrue(surelyBreaks("foo bar", 4))
        assertFalse(surelyBreaks("foo\u00A0bar", 4))
    }

    @Test
    fun aRowEndTakenAsSureIsOneTheLineBreakerBreaksAtToo() {
        val before = listOf("foo ", "  ", "foo\u00A0", "夜", "か", "カ", "foo ( ", "¿ ", "¡ ", "foo « ", "「 ", "“ ", "[ ", "foo ) ", "foo » ", "foo ⸘ ", "\uD83A\uDD5E ", "\uD83A\uDD5F ")
        val after = listOf("bar", "\u2060bar", "\uFEFFbar", "\u00A0bar", "?", "!", ")", "\"bar\"", "»", "々", "ゝ", "ヽ", "ー", "ッ", "ぁ", "。", "、", "夜", "か", "カ", "1", "\u0301")
        val wrong = before.flatMap { head -> after.map { tail -> head + tail to head.length } }
            .filter { (text, at) -> surelyBreaks(text, at) && at !in lineBreaks(text) }
        assertEquals(emptyList<Pair<String, Int>>(), wrong)
        // It still spares the line breaker the usual ends.
        assertTrue(surelyBreaks("foo bar", 4))
        assertTrue(surelyBreaks("夜空", 1))
        assertTrue(surelyBreaks("かな", 1))
    }

    /** How a line open to study of [items] is laid out in a [room], each text as wide as its letters times its size, every one asked for kept in [asked]. */
    private fun studied(items: List<List<Ruby>>, room: Int, asked: MutableList<Pair<String, Float>> = mutableListOf()) =
        studyFit(items, style.copy(fontSize = 20.sp, lineHeight = 24.sp), 10.sp, room, asIs, 0.5f) { text, tried ->
            asked += text to tried.fontSize.value
            (text.length * tried.fontSize.value).toInt()
        }

    @Test
    fun aLineOpenToStudyMeasuresEachTextOnceASizeAndAgainOnlyWhatsTooWide() {
        val asked = mutableListOf<Pair<String, Float>>()
        val items = listOf(listOf(Ruby("abcdef")), listOf(Ruby("abcde")), listOf(Ruby("ab")), listOf(Ruby("ab")))
        val fit = studied(items, 100, asked)
        // The largest size the widest fits at: 6 letters at 16.75 sp is 100 px.
        assertEquals(16.75f, fit.style.fontSize.value)
        assertEquals(items, fit.items)
        assertEquals(asked.distinct(), asked)
        // What fits at its full size, even exactly, fits at every size smaller, so it isn't measured again.
        assertEquals(listOf(20f), asked.filter { it.first == "abcde" }.map { it.second })
        assertEquals(listOf(20f), asked.filter { it.first == "ab" }.map { it.second })
        // Its full size and the smallest, then the guess at how small it must be, and a step either way of it.
        assertEquals(listOf(20f, 10f, 16.5f, 16.75f, 17f), asked.filter { it.first == "abcdef" }.map { it.second })
    }

    @Test
    fun aLineOpenToStudyIsAsSmallAsItsWidestItemNeedsWhereverItIs() {
        for (items in listOf(listOf("abcdef", "abcdefgh", "ab"), listOf("abcdefgh", "abcdef", "ab"), listOf("ab", "abcdef", "abcdefgh"))) {
            assertEquals("$items", 12.5f, studied(items.map { listOf(Ruby(it)) }, 100).style.fontSize.value)
        }
    }

    @Test
    fun anItemTooWideForARowAtTheSmallestSizeIsLaidOutAPieceAtATime() {
        val fit = studied(listOf(listOf(Ruby("abcdefgh", "xy"), Ruby("abcdefgh")), listOf(Ruby("ab"))), 100)
        assertEquals(listOf(listOf(Ruby("abcdefgh", "xy")), listOf(Ruby("abcdefgh")), listOf(Ruby("ab"))), fit.items)
        // No smaller than its widest piece needs.
        assertEquals(12.5f, fit.style.fontSize.value)
    }

    @Test
    fun anItemTooWideForARowAtAnySizeIsCutOnlyWhereALineBreakerMayBreakIt() {
        val korean = List(7) { Ruby("사랑해", "saranghae") }
        // Between the words, but the full stop stays with the last: that row is what makes the line smaller, a word and the stop, 82 and 18 px.
        val ended = studied(listOf(korean + Ruby(".")), 100)
        assertEquals(List(6) { listOf(korean[0]) } + listOf(listOf(korean[0], Ruby("."))), ended.items)
        assertEquals(18.25f, ended.style.fontSize.value)
        // ー stays with what it's sung after, though a line breaker may start a row with it.
        val night = List(8) { Ruby("夜", "よるよる") }
        assertEquals(List(7) { listOf(night[0]) } + listOf(listOf(night[0], Ruby("ー"))), studied(listOf(night + Ruby("ー")), 100).items)
    }

    @Test
    fun anItemExactlyAsWideAsARowAtTheSmallestSizeIsNotCutWhereItMayBreak() {
        // Two Korean words read wider than they're written, each half a row at the smallest size: together they fit it, so they stay one item.
        val word = Ruby("사랑해", "abcdefghij")
        val fit = studied(listOf(listOf(word, word)), 100)
        assertEquals(listOf(listOf(word, word)), fit.items)
        assertEquals(10f, fit.style.fontSize.value)
    }

    @Test
    fun aPartOfACutItemExactlyAsWideAsARowAtTheSmallestSizeStaysWhole() {
        // Cut where a row may start, after the space: what's before it fits a row exactly at the smallest size, so it isn't cut a piece at a time.
        val fit = studied(listOf(listOf(Ruby("abcd"), Ruby("abcde "), Ruby("xyz"))), 100)
        assertEquals(listOf(listOf(Ruby("abcd"), Ruby("abcde ")), listOf(Ruby("xyz"))), fit.items)
        assertEquals(10f, fit.style.fontSize.value)
    }

    @Test
    fun anItemCutAroundAPieceTooWideForAnyRowKeepsTheMarksAfterItTogether() {
        val word = Ruby("abcdefghijklm", "えいご")
        val fit = studied(listOf(listOf(Ruby("「"), word, Ruby("」"), Ruby("。"))), 100)
        assertEquals(listOf(listOf(Ruby("「")), listOf(word), listOf(Ruby("」"), Ruby("。"))), fit.items)
        assertEquals(Hyphens.Auto, fit.style.hyphens)
        // A mark first is a part of its own, as nothing comes before it; marks after a word first start the next part.
        assertEquals(listOf(listOf(Ruby("ー")), listOf(word)), studied(listOf(listOf(Ruby("ー"), word)), 100).items)
        assertEquals(listOf(listOf(word), listOf(Ruby("」"), Ruby("。"))), studied(listOf(listOf(word, Ruby("」"), Ruby("。"))), 100).items)
    }

    @Test
    fun anItemExactlyAsWideAsARowAtTheSmallestSizeStaysWhole() {
        val items = listOf(listOf(Ruby("abcde"), Ruby("abcde")))
        val fit = studied(items, 100)
        assertEquals(items, fit.items)
        assertEquals(10f, fit.style.fontSize.value)
        assertEquals(Hyphens.Unspecified, fit.style.hyphens)
    }

    @Test
    fun aReadingWiderThanItsWordTakesItsRoom() {
        // Eight letters read over one, at half its size: as wide as four.
        assertEquals(15f, studied(listOf(listOf(Ruby("a", "abcdefgh"))), 60).style.fontSize.value)
    }

    @Test
    fun aPieceTooWideForARowAtAnySizeIsHyphenatedAtTheSmallest() {
        val fit = studied(listOf(listOf(Ruby("abcdefghijklm"))), 100)
        assertEquals(10f, fit.style.fontSize.value)
        assertEquals(Hyphens.Auto, fit.style.hyphens)
    }

    @Test
    fun aLineWithNothingToLayOutKeepsItsSize() = assertEquals(20f, studied(emptyList(), 100).style.fontSize.value)
}
