package com.astrovm.crosstune

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lyrics header's cover stays only where the title still has room for two of its letters beside it (Issue #1404). */
class CoverFitsTest {

    @Test
    fun theCoverFitsWithJustTwoLettersOfRoomLeft() {
        // 66 dp of cover and its gaps, and two letters of 16 dp.
        assertTrue(coverFits(98.dp, 16.dp))
        assertTrue(coverFits(130.dp, 32.dp))
    }

    @Test
    fun theCoverGoesWithLessThanTwoLettersOfRoomLeft() {
        assertFalse(coverFits(97.9.dp, 16.dp))
        assertFalse(coverFits(129.9.dp, 32.dp))
        assertFalse(coverFits(92.dp, 32.dp))
    }
}
