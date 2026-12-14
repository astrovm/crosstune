package com.astrovm.crosstune

import android.icu.text.BreakIterator
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** The size a name is made to keep its words whole, worked out alone, on a time limit: a loop that never ends fails here at once. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WholeWordsSizeTest {

    private val measurer = testTextMeasurer()

    private val style = TextStyle(fontSize = 22.sp)

    private fun size(text: String, width: Int) =
        soon { wholeWordsSize(text, style.fontSize, emptySet(), fits = { true }) { measurer.measure(text, style.copy(fontSize = it), constraints = Constraints(maxWidth = width)) } }

    private fun breaksInsideAWord(text: String, size: Float, width: Int): Boolean {
        val laidOut = measurer.measure(text, style.copy(fontSize = size.sp), constraints = Constraints(maxWidth = width))
        val breaks = BreakIterator.getLineInstance().apply { setText(text) }
        return (0 until laidOut.lineCount - 1).map(laidOut::getLineEnd).any { !breaks.isBoundary(it) }
    }

    @Test
    fun aWordTooWideEvenAtTheSmallestIsMadeSmallerInStepsDownToItAndStops() {
        assertEquals(8.sp, size("Supercalifragilisticexpialidocious", 100))
    }

    @Test
    fun aNameIsMadeOnlyAsSmallAsKeepsItsWordsWhole() {
        val name = "Riverbend Lullaby"
        val size = size(name, 70).value
        assertTrue("$size, between 8 and 22", size > 8f && size < 22f)
        assertFalse(breaksInsideAWord(name, size, 70))
        assertTrue(breaksInsideAWord(name, size + FITTING_STEP, 70))
    }
}
