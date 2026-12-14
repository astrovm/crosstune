package com.astrovm.crosstune

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** A test of a screen that breaks fails in seconds, not after Espresso's minute ([ComposeIdleLimit]). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposeIdleLimitTest {
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun aScreenThatThrowsWhenItsComposedAgainFailsTheWaitInSeconds() {
        val broken = mutableStateOf(false)
        val start = System.nanoTime()
        val thrown = assertThrows(IllegalStateException::class.java) {
            runComposeUiTest {
                // Read outside and handed to what's composed as it's laid out, as the state is to a Scaffold's floating
                // button: that's where it spun. Read inside, it's composed again on its own, and fails at once.
                setContent {
                    val isBroken = broken.value
                    BoxWithConstraints { Text(if (isBroken) error("broken") else "fine in $maxWidth") }
                }
                waitForIdle()
                broken.value = true
                waitForIdle()
            }
        }
        val seconds = (System.nanoTime() - start) / 1e9
        // It's the screen's own exception the test fails with, so the failure says what broke.
        assertEquals("broken", thrown.message)
        // Well under Espresso's minute, with room for a machine that's busy with other builds.
        assertTrue("the wait took $seconds s", seconds < ComposeIdleLimit.IDLE_LIMIT_S + 30)
    }
}
