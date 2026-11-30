package com.astrovm.crosstune

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A value's mark, words and chevron in a row, as wide as they are, so a parent that asks how wide it would like to be gets that. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w360dp-h800dp")
class MarkedValueTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aRowAskedHowNarrowItCanBeIsAsWideAsItsMarkItsChevronAndTheWordsOnALine() {
        var room = -1
        var px = 0f
        composeRule.setContent {
            px = LocalDensity.current.density
            Row(Modifier.width(IntrinsicSize.Min).testTag("row")) {
                MarkedValue(oneLine = 50, mark = { Box(Modifier.size(10.dp)) }, chevron = { Box(Modifier.size(6.dp)) }) { given ->
                    room = given
                    Box(Modifier.size(20.dp))
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals((16 * px).toInt() + 50, composeRule.onNodeWithTag("row").fetchSemanticsNode().size.width)
        // What the words get is what the mark and the chevron leave of that.
        assertEquals(50, room)
    }
}
