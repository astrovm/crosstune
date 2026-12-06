package com.astrovm.crosstune

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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

    private fun show(row: Modifier) {
        composeRule.setContent {
            Box(row) {
                SideBySideOrStacked(first = { Box(Modifier.size(40.dp, 20.dp).testTag("first")) }, gap = 4.dp) {
                    Box(Modifier.size(50.dp, 30.dp).testTag("second"))
                }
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
}
