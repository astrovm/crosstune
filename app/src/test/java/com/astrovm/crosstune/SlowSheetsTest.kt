package com.astrovm.crosstune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * The cover's sheets with animations 5 times slower, as a phone's animator duration scale makes them, so a sheet is still
 * sliding out when a press held as long as a long press acts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SlowSheetsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(ComposeUiTestConfig(effectContext = object : MotionDurationScale {
        override val scaleFactor = 5f
    }))

    private var dismissed = 0
    private val opened = mutableListOf<Int>()
    private var tab by mutableStateOf<Int?>(1)

    /** Tabs that open on a long press, as a lyric line opens its sheet, and one sheet whose state alone changes, as the line's does. */
    private fun lines() = compose.setContent {
        CrosstuneTheme {
            WithOverlays(true, rememberOverlays { false }, true) {
                Box {
                    Row {
                        listOf(1, 2).forEach { n ->
                            Text("Tab $n", Modifier.padding(16.dp).combinedClickable(onClick = {}, onLongClick = { opened += n; tab = n }))
                        }
                    }
                    tab?.let { shown ->
                        ScreenSheet({ dismissed++; tab = null }) {
                            Column(Modifier.verticalScroll(rememberScrollState())) { repeat(LINES) { Text("Words $shown, line $it") } }
                        }
                    }
                }
            }
        }
    }

    private fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    /** Flicked down 150 px in 60 ms, from the handle, and two frames on. */
    private fun flicked() {
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription(DRAG_HANDLE).performTouchInput { swipeDown(startY = centerY, endY = centerY + 150f, durationMillis = 60) }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
    }

    @Test
    fun aLongPressUnderASheetGoingOutOpensASheetThatStays() {
        lines()
        val open = top("Words 1, line 0")
        flicked()
        compose.onNodeWithText("Tab 2").performTouchInput { down(center) }
        // Held past the long press, the sheet still on its slow way out.
        repeat(HELD_FRAMES) { compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithText("Tab 2").performTouchInput { up() }
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(listOf(2), opened)
        assertEquals(1, dismissed)
        assertEquals(open, top("Words 2, line 0"))
        compose.onAllNodesWithText("Words 1, line 0").fetchSemanticsNodes().let { assertEquals(0, it.size) }
    }

    @Test
    fun aFingerHeldOnASheetGoingOutThenPullingItUpCatchesIt() {
        lines()
        val handle = compose.onNodeWithContentDescription(DRAG_HANDLE)
        val open = handle.fetchSemanticsNode().boundsInRoot.top
        flicked()
        val on = compose.onNodeWithText("Words 1, line 0").fetchSemanticsNode().boundsInRoot.center
        // Held on it as long as a long press, it isn't put away: the finger may be about to catch it, as it does.
        compose.onRoot().performTouchInput { down(on) }
        repeat(HELD_FRAMES) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(0, dismissed)
        compose.onRoot().performTouchInput {
            repeat(STEPS) { moveBy(Offset(0f, -100f), delayMillis = 20) }
            up()
        }
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(0, dismissed)
        assertEquals(open, handle.fetchSemanticsNode().boundsInRoot.top)
    }

    private companion object {
        const val LINES = 60
        const val FRAMES = 300
        const val STEPS = 20

        /** 45 frames of 16 ms: past a long press. */
        const val HELD_FRAMES = 45

        /** Material's own words for its handle. */
        const val DRAG_HANDLE = "Drag handle"
    }
}
