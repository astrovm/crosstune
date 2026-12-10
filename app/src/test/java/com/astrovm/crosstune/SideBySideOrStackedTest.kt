package com.astrovm.crosstune

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Two buttons side by side at the row's end while both fit, else the second over the first, each the row's width. */
@RunWith(RobolectricTestRunner::class)
class SideBySideOrStackedTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun show(row: Modifier, firstTall: Dp = 20.dp, secondTall: Dp = 30.dp) {
        composeRule.setContent {
            Column(row) {
                SideBySideOrStacked(first = { Box(Modifier.size(40.dp, firstTall).testTag("first")) }, modifier = Modifier.testTag("pair"), gap = 4.dp) {
                    Box(Modifier.size(50.dp, secondTall).testTag("second"))
                }
                // What comes after the two starts where they end.
                Box(Modifier.size(10.dp).testTag("after"))
            }
        }
    }

    private fun bounds(tag: String) = composeRule.onNodeWithTag(tag).getBoundsInRoot()

    private fun rect(left: Dp, top: Dp, right: Dp, bottom: Dp) = DpRect(left, top, right, bottom)

    @Test
    fun exactlyWideEnoughTheyreSideBySideAtTheEnd() {
        show(Modifier.width(94.dp))
        assertEquals(rect(44.dp, 0.dp, 94.dp, 30.dp), bounds("second"))
        assertEquals(rect(0.dp, 5.dp, 40.dp, 25.dp), bounds("first"))
    }

    @Test
    fun sideBySideTheShorterOneIsCentredWhicheverItIs() {
        show(Modifier.width(200.dp), firstTall = 30.dp, secondTall = 20.dp)
        assertEquals(rect(150.dp, 5.dp, 200.dp, 25.dp), bounds("second"))
        assertEquals(rect(106.dp, 0.dp, 146.dp, 30.dp), bounds("first"))
        assertEquals(rect(0.dp, 0.dp, 200.dp, 30.dp), bounds("pair"))
        assertEquals(30.dp, bounds("after").top)
    }

    @Test
    fun withRoomToSpareTheyKeepToTheEnd() {
        show(Modifier.width(200.dp))
        assertEquals(rect(150.dp, 0.dp, 200.dp, 30.dp), bounds("second"))
        assertEquals(rect(106.dp, 5.dp, 146.dp, 25.dp), bounds("first"))
    }

    @Test
    fun oneShortTheSecondGoesOverTheFirstEachTheRowsWidth() {
        show(Modifier.width(93.dp))
        assertEquals(rect(0.dp, 0.dp, 93.dp, 30.dp), bounds("second"))
        assertEquals(rect(0.dp, 34.dp, 93.dp, 54.dp), bounds("first"))
        // The second's height, the gap and the first's, no more and no less.
        assertEquals(rect(0.dp, 0.dp, 93.dp, 54.dp), bounds("pair"))
        assertEquals(54.dp, bounds("after").top)
    }

    @Test
    fun askedForNoWidthInParticularTheyreSideBySide() {
        composeRule.setContent {
            Box(Modifier.width(60.dp).horizontalScroll(rememberScrollState())) {
                SideBySideOrStacked(first = { Box(Modifier.size(40.dp, 20.dp).testTag("first")) }, gap = 4.dp) {
                    Box(Modifier.size(50.dp, 30.dp).testTag("second"))
                }
            }
        }
        assertEquals(rect(0.dp, 5.dp, 40.dp, 25.dp), bounds("first"))
        assertEquals(44.dp, bounds("second").left)
    }

    private val one: @Composable () -> Unit = { Box(Modifier.size(40.dp, 20.dp).testTag("one")) }
    private val two: @Composable () -> Unit = { Box(Modifier.size(50.dp, 30.dp).testTag("two")) }
    private val three: @Composable () -> Unit = { Box(Modifier.size(40.dp, 20.dp).testTag("three")) }
    private val four: @Composable () -> Unit = { Box(Modifier.size(50.dp, 30.dp).testTag("four")) }

    @Test
    fun whatItsGivenChangedWhileShownIsWhatShows() {
        var step by mutableIntStateOf(0)
        composeRule.setContent {
            Box(Modifier.width(200.dp)) {
                SideBySideOrStacked(
                    first = if (step < 1) one else three,
                    modifier = Modifier.testTag(if (step < 2) "pair" else "pair again"),
                    gap = if (step < 3) 4.dp else 10.dp,
                    second = if (step < 4) two else four
                )
            }
        }
        composeRule.onNodeWithTag("one").assertExists()
        step = 1
        composeRule.onNodeWithTag("one").assertDoesNotExist()
        composeRule.onNodeWithTag("three").assertExists()
        step = 2
        composeRule.onNodeWithTag("pair again").assertExists()
        step = 3
        assertEquals(rect(100.dp, 5.dp, 140.dp, 25.dp), bounds("three"))
        step = 4
        composeRule.onNodeWithTag("two").assertDoesNotExist()
        assertEquals(rect(150.dp, 0.dp, 200.dp, 30.dp), bounds("four"))
    }
}
