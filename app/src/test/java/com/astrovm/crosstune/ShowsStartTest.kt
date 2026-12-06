package com.astrovm.crosstune

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Constraints
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * Whether a title laid out on one line shows its start, at the very edge: the narrowest room that shows its first letter before
 * the "…", and a pixel less, where only "…" is left; for a plain letter and for one made of more than one character.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShowsStartTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var measurer: TextMeasurer
    private lateinit var style: TextStyle

    @Before
    fun measure() {
        composeRule.setContent {
            CrosstuneTheme {
                measurer = rememberTextMeasurer()
                style = MaterialTheme.typography.titleMedium
            }
        }
        composeRule.waitForIdle()
    }

    private fun laidOut(text: String, room: Int): TextLayoutResult =
        measurer.measure(text, style, TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = room))

    private fun shown(layout: TextLayoutResult) = layout.getLineEnd(0, visibleEnd = true)

    /** At the narrowest room that shows [first] whole before the "…", and a pixel less, where nothing of [title] shows. */
    private fun assertTheEdge(title: String, first: String) {
        val edge = (1..measurer.measure(title, style).size.width).first { shown(laidOut(title, it)) > 0 }
        val at = laidOut(title, edge)
        assertTrue(at.isLineEllipsized(0))
        assertEquals("what shows of $title in $edge px", first.length, shown(at))
        assertTrue(at.showsStart())
        val less = laidOut(title, edge - 1)
        assertTrue(less.isLineEllipsized(0))
        assertEquals("what shows of $title in ${edge - 1} px", 0, shown(less))
        assertFalse(less.showsStart())
    }

    @Test
    fun atTheEdgeAPlainFirstLetterShowsAndAPixelLessOnlyTheEllipsis() = assertTheEdge("WWWWWWWW", "W")

    /** A thumbs-up with a skin tone is two characters of four code units, and one letter to a reader. */
    @Test
    fun atTheEdgeAFirstLetterOfMoreThanOneCharacterShowsWholeAndAPixelLessNothing() =
        assertTheEdge("👍🏽WWWWWW", "👍🏽")

    /** A combining mark with no letter of its own is nothing to read: alone before the "…" it isn't a start, and with "W" it is. */
    @Test
    fun aLoneCombiningMarkBeforeTheEllipsisIsNoStart() {
        val title = "\u0301WWWWWWWW"
        val widths = 1..measurer.measure(title, style).size.width
        val mark = laidOut(title, widths.first { shown(laidOut(title, it)) == 1 })
        assertTrue(mark.isLineEllipsized(0))
        assertFalse(mark.showsStart())
        val letter = laidOut(title, widths.first { shown(laidOut(title, it)) == 2 })
        assertTrue(letter.isLineEllipsized(0))
        assertTrue(letter.showsStart())
    }

    /** "e" and a combining accent are one letter to a reader: at the edge both show, and a pixel less, nothing. */
    @Test
    fun atTheEdgeALetterWithItsCombiningMarkShowsWhole() = assertTheEdge("e\u0301WWWWWW", "e\u0301")

    @Test
    fun aTitleThatFitsWholeShowsItsStart() {
        val title = "WWWWWWWW"
        val layout = laidOut(title, measurer.measure(title, style).size.width)
        assertFalse(layout.isLineEllipsized(0))
        assertTrue(layout.showsStart())
    }
}
