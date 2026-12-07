package com.astrovm.crosstune

import android.icu.text.BreakIterator
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/** [WholeWords] gives the biggest size, between its two, at which no line of a text ends inside a word. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WholeWordsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val russian = Locale.forLanguageTag("ru")
    private val label = "Продолжить с ChatGPT"
    private var room by mutableStateOf(400)
    private var fixed by mutableStateOf<TextUnit?>(null)
    private var drawn: TextLayoutResult? = null

    private fun show(largest: TextUnit = 14.sp, smallest: TextUnit = 8.sp) {
        composeRule.setContent {
            Box(Modifier.width(room.dp)) {
                val size = fixed
                Text(label, fontSize = size ?: largest, autoSize = if (size == null) WholeWords(largest, russian, smallest) else null, onTextLayout = { drawn = it })
            }
        }
        composeRule.waitForIdle()
    }

    /** How big the letters are drawn, by the first one's width. */
    private fun letters(): Float = checkNotNull(drawn).getBoundingBox(0).width

    private fun breaksInsideAWord(): Boolean {
        val layout = checkNotNull(drawn)
        val words = BreakIterator.getWordInstance(russian)
        words.setText(label)
        return (0 until layout.lineCount - 1).any { !words.isBoundary(layout.getLineEnd(it, visibleEnd = true)) }
    }

    private fun lettersAt(size: TextUnit): Float {
        fixed = size
        composeRule.waitForIdle()
        return letters()
    }

    @Test
    fun whereTheWordsFitItIsTheLargestSize() {
        show()
        val shown = letters()
        assertFalse(breaksInsideAWord())
        assertEquals(lettersAt(14.sp), shown, 0.01f)
    }

    @Test
    fun whereNoSizeFitsItIsTheSmallest() {
        room = 12
        show()
        val shown = letters()
        assertEquals(lettersAt(8.sp), shown, 0.01f)
    }

    @Test
    fun betweenTheTwoItIsTheBiggestSizeThatBreaksNoWord() {
        show()
        for (width in listOf(60, 75, 90, 105, 120, 135, 150, 165)) {
            fixed = null
            room = width
            composeRule.waitForIdle()
            val shown = letters()
            assertFalse("at $width dp", breaksInsideAWord())
            // The biggest, a half step at a time, that doesn't, as seen by drawing each at its own size.
            val sizes = generateSequence(14f) { it - 0.5f }.takeWhile { it >= 8f }
            val fits = sizes.firstOrNull { lettersAt(it.sp); !breaksInsideAWord() } ?: 8f
            assertEquals("at $width dp", lettersAt(fits.sp), shown, 0.01f)
        }
    }

    @Test
    fun aSizeBetweenTheStepsEndsAtTheSmallest() {
        // 13.7 never lands on 8 exactly, but the size is never below it.
        room = 12
        show(largest = 13.7.sp)
        val shown = letters()
        assertEquals(lettersAt(8.sp), shown, 0.01f)
    }

    @Test
    fun twoAreEqualWhenTheyGiveTheSameSizes() {
        val one = WholeWords(14.sp, russian, 8.sp)
        assertEquals(one, WholeWords(14.sp, russian, 8.sp))
        assertEquals(one.hashCode(), WholeWords(14.sp, russian, 8.sp).hashCode())
        assertNotEquals(one, WholeWords(15.sp, russian, 8.sp))
        assertNotEquals(one, WholeWords(14.sp, Locale.ENGLISH, 8.sp))
        assertNotEquals(one, WholeWords(14.sp, russian, 9.sp))
        assertNotEquals(one.hashCode(), WholeWords(15.sp, russian, 8.sp).hashCode())
        assertNotEquals(one.hashCode(), WholeWords(14.sp, Locale.ENGLISH, 8.sp).hashCode())
        assertNotEquals(one.hashCode(), WholeWords(14.sp, russian, 9.sp).hashCode())
        assertNotEquals(one, Any())
    }
}
