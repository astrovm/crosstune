package com.astrovm.crosstune

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.sp
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The size a value is drawn in, to the pixel: a room as wide as its widest word keeps the size, a pixel less takes a step off. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w360dp-h800dp", fontScale = 2f)
class FittingSizeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var style: TextStyle
    private lateinit var widthOf: (String, TextStyle) -> Int
    private var fontScale = 0f

    private fun measure() {
        composeRule.setContent {
            CrosstuneTheme {
                style = MaterialTheme.typography.bodyMedium
                widthOf = rememberTextWidth()
                fontScale = LocalDensity.current.fontScale
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun aRoomAsWideAsTheWidestWordKeepsTheSizeAndAPixelLessTakesAStepOff() {
        measure()
        val value = "Kingdom United-States"
        val widest = value.replace("-", "- ").split(' ').maxOf { widthOf(it, style) }
        assertEquals(style.fontSize, valueSize(value, style, widest, fontScale, widthOf))
        val smaller = valueSize(value, style, widest - 1, fontScale, widthOf)
        assertTrue("$smaller is not smaller than ${style.fontSize}", smaller < style.fontSize)
        assertTrue("$smaller is a step smaller or more than ${style.fontSize}", smaller.value <= style.fontSize.value - 0.25f)
    }

    @Test
    fun aRoomNoSizeFitsGivesTheSmallestSizeWhichIsTheSizeAtTheUsualFont() {
        measure()
        assertEquals((style.fontSize.value / fontScale).sp, valueSize("Kingdom", style, 1, fontScale, widthOf))
    }

    /** Android breaks at a value's own hyphen only with hyphenation on, and hyphenates a word of its own only where it does not fit its room whole. */
    @Test
    fun aValueIsHyphenatedAtItsOwnHyphenAndWhereAWordDoesNotFitItsRoomAndNotOtherwise() {
        measure()
        val kingdom = widthOf("Kingdom", style)
        assertEquals(Hyphens.Auto, valueHyphens("App-Sprache", style, 100_000, widthOf))
        assertEquals(Hyphens.None, valueHyphens("Kingdom", style, kingdom, widthOf))
        assertEquals(Hyphens.Auto, valueHyphens("Kingdom", style, kingdom - 1, widthOf))
        // Every word counts, not the whole value: "English (United Kingdom)" has no word wider than "Kingdom)".
        assertEquals(Hyphens.None, valueHyphens("a Kingdom b", style, kingdom, widthOf))
        assertEquals(Hyphens.Auto, valueHyphens("a Kingdom b", style, kingdom - 1, widthOf))
    }
}
