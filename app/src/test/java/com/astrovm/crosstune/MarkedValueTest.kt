package com.astrovm.crosstune

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun theMarkTheWordsAndTheChevronSitInARowEachCenteredOnTheLine() {
        composeRule.setContent {
            Box(Modifier.testTag("row")) {
                MarkedValue(
                    oneLine = 0,
                    mark = { Box(Modifier.size(width = 10.dp, height = 12.dp).testTag("mark")) },
                    chevron = { Box(Modifier.size(width = 6.dp, height = 8.dp).testTag("chevron")) }
                ) { Box(Modifier.size(width = 20.dp, height = 30.dp).testTag("words")) }
            }
        }
        composeRule.waitForIdle()
        fun box(tag: String) = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val dp = with(composeRule.density) { 1.dp.toPx() }
        val row = box("row")
        assertEquals(36f * dp, row.width, 0.5f)
        assertEquals(30f * dp, row.height, 0.5f)
        // The words are the tallest, so the line is as tall as they are; the others are centered on it.
        assertEquals(0f, box("words").top - row.top, 0.5f)
        assertEquals(9f * dp, box("mark").top - row.top, 0.5f)
        assertEquals(11f * dp, box("chevron").top - row.top, 0.5f)
        assertEquals(0f, box("mark").left - row.left, 0.5f)
        assertEquals(10f * dp, box("words").left - row.left, 0.5f)
        assertEquals(30f * dp, box("chevron").left - row.left, 0.5f)
    }

    @Test
    fun wordsShorterThanTheMarkAreCenteredOnItsLine() {
        composeRule.setContent {
            Box(Modifier.testTag("row")) {
                MarkedValue(oneLine = 0, mark = { Box(Modifier.size(10.dp, 30.dp)) }, chevron = { Box(Modifier.size(6.dp, 8.dp)) }) {
                    Box(Modifier.size(20.dp, 10.dp).testTag("words"))
                }
            }
        }
        composeRule.waitForIdle()
        val dp = with(composeRule.density) { 1.dp.toPx() }
        val top = composeRule.onNodeWithTag("words").fetchSemanticsNode().boundsInRoot.top - composeRule.onNodeWithTag("row").fetchSemanticsNode().boundsInRoot.top
        assertEquals(10f * dp, top, 0.5f)
    }

    @Test
    fun aRowNarrowerThanTheMarkAndArrowStillHasRoomForItsWords() {
        var room = -1
        composeRule.setContent {
            Box(Modifier.width(64.dp).testTag("row")) {
                MarkedValue(80, { Box(Modifier.size(42.dp).testTag("mark")) }, { Box(Modifier.size(24.dp).testTag("arrow")) }) { given ->
                    room = given
                    Text("Live", modifier = Modifier.testTag("words"))
                }
            }
        }
        fun box(name: String) = composeRule.onNodeWithTag(name).fetchSemanticsNode().boundsInRoot
        assertEquals(box("row").width.toInt(), room)
        assertTrue(box("words").width > 0)
        assertTrue(box("mark").bottom <= box("words").top)
        assertTrue(box("words").bottom <= box("arrow").top)
        assertEquals(box("row").right, box("arrow").right, 0f)
    }

    @Test
    fun withoutAMarkTheArrowMovesBelowTheWordsOnlyWhenTheyRunOutOfRoom() {
        composeRule.setContent {
            Row {
                for (width in listOf(47, 48)) {
                    Box(Modifier.width(width.dp).testTag("row$width")) {
                        MarkedValue(1000, null, { Box(Modifier.size(24.dp).testTag("arrow$width")) }) {
                            Box(Modifier.size(40.dp, 24.dp).testTag("words$width"))
                        }
                    }
                }
            }
        }
        fun box(tag: String) = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        assertEquals(box("row47").top, box("words47").top, 0f)
        assertEquals(box("words47").bottom, box("arrow47").top, 0f)
        assertEquals(box("row47").right, box("arrow47").right, 0f)
        assertEquals(box("words48").top, box("arrow48").top, 0f)
        assertEquals(box("words48").right, box("arrow48").left, 0f)
    }

    /** A row that is as wide as it likes, as one in a horizontal scroll is, gives the words as much room as they ask: on one line, and no room is worked out of what has no end. */
    @Test
    fun aRowWithNoLimitToItsWidthLaysItsWordsOutOnOneLine() {
        var room = -1
        composeRule.setContent {
            Box(Modifier.width(100.dp).horizontalScroll(rememberScrollState())) {
                MarkedValue(oneLine = 0, mark = null, chevron = { Box(Modifier.size(6.dp)) }) { given ->
                    room = given
                    Text("one two three four five six seven eight nine ten", modifier = Modifier.testTag("words"))
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(Constraints.Infinity, room)
        val drawn = composeRule.onNodeWithTag("words").textLayout()
        assertEquals(1, drawn.lineCount)
        assertTrue("the words are ${drawn.size.width} px wide, in a row of 100 dp", drawn.size.width > with(composeRule.density) { 100.dp.toPx() })
    }
}
