package com.astrovm.crosstune

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WidgetRedrawsTest {
    @Test
    fun coversChangingCloseTogetherDrawTheWidgetsOnce() = runTest {
        var drawn = 0
        val redraws = WidgetRedraws(backgroundScope, { true }, waitMs = 1000) { drawn++ }
        // Thirty covers of a playlist found changed in a row, each a little after the one before.
        repeat(30) {
            redraws.changed("https://img.example/$it.jpg")
            advanceTimeBy(100)
        }
        // Not before the wait after the last one is over, and then once, not thirty times.
        advanceTimeBy(899)
        runCurrent()
        assertEquals(0, drawn)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, drawn)
        advanceTimeBy(5000)
        runCurrent()
        assertEquals(1, drawn)

        // A change after that is a drawing of its own.
        redraws.changed("https://img.example/later.jpg")
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(2, drawn)
    }

    @Test
    fun aCoverNoWidgetShowsDrawsNothing() = runTest {
        var drawn = 0
        val shown = setOf("https://img.example/recent.jpg")
        val redraws = WidgetRedraws(backgroundScope, { it in shown }, waitMs = 1000) { drawn++ }
        redraws.changed("https://img.example/playlist.jpg")
        advanceTimeBy(5000)
        runCurrent()
        assertEquals(0, drawn)
        redraws.changed("https://img.example/recent.jpg")
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(1, drawn)
    }

    @Test
    fun aDrawingThatFailsDoesNotStopTheNextOne() = runTest {
        var tried = 0
        var drawn = 0
        val redraws = WidgetRedraws(backgroundScope, { true }, waitMs = 1000) {
            if (++tried == 1) throw java.io.IOException("the launcher is gone")
            drawn++
        }
        redraws.changed("https://img.example/a.jpg")
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(1, tried)
        assertEquals(0, drawn)

        redraws.changed("https://img.example/b.jpg")
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(1, drawn)
    }

    @Test
    fun aDrawingUnderWayIsLeftForTheLaterChangeThatCoversIt() = runTest {
        var left = 0
        var drawn = 0
        val redraws = WidgetRedraws(backgroundScope, { true }, waitMs = 1000) {
            if (drawn++ == 0) {
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    left++
                }
            }
        }
        redraws.changed("https://img.example/a.jpg")
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(1, drawn)
        assertEquals(0, left)

        // The next change takes its place, and the drawing it ends doesn't count as failed.
        redraws.changed("https://img.example/b.jpg")
        runCurrent()
        assertEquals(1, left)
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(2, drawn)
    }
}
