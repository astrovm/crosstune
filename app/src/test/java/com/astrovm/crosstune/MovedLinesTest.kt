package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Where lines went when the words shown changed, as when another copy's timing leaves out their blank ones (Issue #1578). */
class MovedLinesTest {
    private val was = listOf("都会の夜", "", "夜の海", "", "夜の海")

    @Test
    fun eachLineNowIsTheNextLineWrittenTheSameAfterTheOneBefore() {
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
        // Found after the line before it, never before.
        assertEquals(listOf(1, null), MovedLines(listOf("one", "two"), listOf("two", "one")).from)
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
        // Still there, or nothing known of how it was written.
        assertEquals(2, lineNowAt(2, "chorus", now))
        assertEquals(0, lineNowAt(0, "chorus", now))
        assertEquals(1, lineNowAt(1, null, now))
        // Lines before it went: the nearest one before it written the same.
        assertEquals(2, lineNowAt(4, "chorus", now))
        assertEquals(1, lineNowAt(3, "verse", now))
        // Lines before it came: the first after it.
        assertEquals(1, lineNowAt(0, "verse", now))
        // Written otherwise now, as in its own script, it's where it was.
        assertEquals(0, lineNowAt(0, "bridge", now))
    }
}
