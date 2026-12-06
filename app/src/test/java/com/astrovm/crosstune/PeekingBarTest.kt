package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Test

/** How the bar spreads its tools to let the next one peek out, and how far it scrolls to bring one clear of its fades. */
class PeekingBarTest {

    @Test
    fun toolsThatFitTakeNoGap() {
        assertEquals(0, peekGap(listOf(48, 48, 48), 144))
        assertEquals(0, peekGap(listOf(48, 48, 48), 300))
    }

    /** 196 px of room for seven 48 px tools: three whole, 9 px apart, and the fourth's middle at 195 px. */
    @Test
    fun toolsThatDontFitSpreadSoTheNextOnesMiddleIsAtTheEnd() {
        assertEquals(9, peekGap(List(7) { 48 }, 196))
        // With exactly room for three whole and half the next, there's no gap to spread.
        assertEquals(0, peekGap(List(7) { 48 }, 168))
        // A pixel less, and the third goes under the fade too: two whole, 23 px apart, the third's middle at 166.
        assertEquals(23, peekGap(List(7) { 48 }, 167))
    }

    @Test
    fun withNotEvenOneToolWholeBesideHalfTheNextThereIsNoGap() {
        assertEquals(0, peekGap(listOf(48, 48), 71))
        assertEquals(0, peekGap(listOf(48, 48), 72))
    }
}
