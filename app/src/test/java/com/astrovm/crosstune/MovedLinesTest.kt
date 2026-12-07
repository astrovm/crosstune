package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Where lines went when the words shown changed, as when another copy's timing leaves out their blank ones (Issue #1578). */
class MovedLinesTest {
    private val was = listOf("都会の夜", "", "夜の海", "", "夜の海")

    @Test
    fun aLineIsItsWordsAndWhichTimeTheyreSung() {
        assertEquals(listOf("a" to 0, "" to 0, "a" to 1, "b" to 0, "" to 1), lineKeys(listOf("a", "", "a", "b", "")))
        // Spaces at its ends are part of it.
        assertEquals(listOf("a" to 0, "a " to 0), lineKeys(listOf("a", "a ")))
    }

    @Test
    fun eachLineNowIsTheOneItWasWithTheBlankLinesGone() {
        val moved = MovedLines(was, listOf("都会の夜", "夜の海", "夜の海"))
        assertEquals(listOf(0, 2, 4), moved.from)
        assertEquals(0, moved.of(0))
        assertEquals(1, moved.of(2))
        assertEquals(2, moved.of(4))
        // The blank lines are gone.
        assertNull(moved.of(1))
        assertNull(moved.of(3))
    }

    @Test
    fun aLineNotThereBeforeIsNew() {
        val moved = MovedLines(listOf("one", "two"), listOf("one", "new", "two"))
        assertEquals(listOf(0, null, 1), moved.from)
        // A line written otherwise, even by a space at its end, isn't the one it was.
        assertEquals(listOf(null), MovedLines(listOf("one "), listOf("one")).from)
    }

    @Test
    fun whatWasWorkedOutForEachLineIsCarriedOnlyWhenEveryLineNowHadIt() {
        val moved = MovedLines(was, listOf("都会の夜", "夜の海", "夜の海"))
        assertEquals(listOf("a", "c", "e"), moved.carried(listOf("a", "b", "c", "d", "e")))
        // A line with nothing, as a translation that needs none, carries nothing.
        assertEquals(listOf("a", null, "e"), moved.carried(listOf("a", "b", null, "d", "e")))
        // Worked out for other lines, or not yet.
        assertNull(moved.carried(listOf("a", "b")))
        assertNull(moved.carried(emptyList<String>()))
        // A line now that wasn't there had nothing worked out.
        assertNull(MovedLines(listOf("one"), listOf("one", "new")).carried(listOf("a")))
    }

    @Test
    fun aLineOpenStaysOnItsLineWhereverItGoes() {
        val now = listOf("chorus", "verse", "chorus")
        // The second chorus, wherever it was.
        assertEquals(2, lineNowAt(4, "chorus" to 1, now))
        // The first.
        assertEquals(0, lineNowAt(2, "chorus" to 0, now))
        assertEquals(1, lineNowAt(3, "verse" to 0, now))
        // Nothing known of which line it is, or written otherwise now, as in its own script: where it was.
        assertEquals(1, lineNowAt(1, null, now))
        assertEquals(2, lineNowAt(2, "bridge" to 0, now))
        assertEquals(2, lineNowAt(2, "chorus" to 2, now))
    }
}
