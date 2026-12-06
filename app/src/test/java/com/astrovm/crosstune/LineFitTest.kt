package com.astrovm.crosstune

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a line is sized so its rows end between words, away from the screen. */
class LineFitTest {

    private val style = TextStyle(fontSize = 26.sp, lineHeight = 31.2.sp)

    @Test
    fun rowsEndingAtASpaceAHyphenADashOrASlashEndBetweenWords() {
        val text = "one two-three four–five six—seven eight/nine ten‐eleven"
        assertTrue(endsBetweenWords(text, emptyList()))
        // Before a space, after one, and at the end.
        assertTrue(endsBetweenWords(text, listOf(3, 4, text.length)))
        for (after in listOf("-", "–", "—", "/", "‐")) assertTrue(after, endsBetweenWords(text, listOf(text.indexOf(after) + 1)))
        assertFalse(endsBetweenWords(text, listOf(2)))
        assertFalse("before a hyphen is inside the word", endsBetweenWords(text, listOf(text.indexOf('-'))))
        assertFalse("one row inside a word is enough", endsBetweenWords(text, listOf(3, 6)))
        assertFalse("a row ending before the first letter", endsBetweenWords(text, listOf(0)))
    }

    @Test
    fun aLineThatFitsKeepsItsStyleAndIsMeasuredOnce() {
        var measures = 0
        assertSame(style, fittingStyle("We sail on", style, 13.sp) { measures++; true })
        assertEquals(1, measures)
    }

    @Test
    fun chineseJapaneseAndKoreanKeepTheirSizeUnmeasured() {
        for (text in listOf("夜空", "ひかり", "カタカナ", "하늘 아래", "Run 走")) {
            assertSame(text, style, fittingStyle(text, style, 13.sp) { error("measured $text") })
        }
    }

    @Test
    fun aLineTooWideIsTheLargestSizeAStepSmallerThatFitsWithItsRowsAsFarApart() {
        // Every step from the smallest to one under the largest, as the largest that fits.
        for (step in 1..52) {
            val most = 26f - step * 0.25f
            val fitted = fittingStyle("Moonlitwanderers", style, 13.sp) { it.fontSize.value <= most }
            assertEquals(most.sp, fitted.fontSize)
            assertEquals(31.2f * most / 26f, fitted.lineHeight.value, 0.001f)
            assertEquals(Hyphens.Unspecified, fitted.hyphens)
        }
    }

    @Test
    fun aWordTooWideForEvenTheSmallestSizeIsHyphenatedThere() {
        val fitted = fittingStyle("Moonlitwanderers", style, 13.sp) { false }
        assertEquals(13.sp, fitted.fontSize)
        assertEquals(15.6f, fitted.lineHeight.value, 0.001f)
        assertEquals(Hyphens.Auto, fitted.hyphens)
        // The smallest between two steps is the step over it.
        assertEquals(13.25.sp, fittingStyle("Moonlitwanderers", style, 13.1.sp) { false }.fontSize)
    }

    @Test
    fun theSmallestIsWhereAWordFitsOnlyThere() {
        val fitted = fittingStyle("Moonlitwanderers", style, 13.sp) { it.fontSize.value <= 13f }
        assertEquals(13.sp, fitted.fontSize)
        assertEquals(Hyphens.Unspecified, fitted.hyphens)
    }

    @Test
    fun whereAndroidLaysASizeOutWorseThanOneBiggerTheSizeKeptIsStillOneThatFits() {
        // As a word just too wide can be left running past the edge, while a size a little bigger breaks it.
        for (odd in listOf(19.75f, 19.5f, 15f, 13.25f)) {
            val fitted = fittingStyle("Moonlitwanderers", style, 13.sp) { it.fontSize.value <= 20f && it.fontSize.value != odd }
            assertTrue("$odd gave ${fitted.fontSize}", fitted.fontSize.value <= 20f && fitted.fontSize.value != odd)
        }
    }

    @Test
    fun rowsFitTheirRoomFromItsLeftEdgeToItsRight() {
        assertTrue(rowsInRoom(emptyList(), 456))
        assertTrue(rowsInRoom(listOf(0f..456f, 10f..300f), 456))
        assertFalse(rowsInRoom(listOf(0f..300f, -0.5f..300f), 456))
        assertFalse(rowsInRoom(listOf(0f..300f, 0f..456.5f), 456))
    }
}
