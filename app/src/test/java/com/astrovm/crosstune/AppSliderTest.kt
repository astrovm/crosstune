package com.astrovm.crosstune

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class AppSliderTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aSliderInStepsHasNoDotsAlongItOrAtItsEnd() {
        compose.setContent {
            CrosstuneTheme { AppSlider(value = 0f, onValueChange = {}, valueRange = 0f..4f, steps = 3, modifier = Modifier.width(300.dp).testTag("slider")) }
        }
        val image = compose.onNodeWithTag("slider").captureToImage().asAndroidBitmap()
        val dp = compose.density.density
        // Along the middle of the track, from past the knob at its start to its very end, where Android
        // puts a dot for each step and one to end it.
        val along = (24 * dp).toInt() until (290 * dp).toInt()
        val y = image.height / 2
        val track = image.getPixel(along.first, y)
        assertEquals(emptyList<Int>(), along.filter { image.getPixel(it, y) != track })
    }

    /** The slider as drawn, and its pixel colors down the column through its middle, top to bottom. */
    private fun column(): List<Int> {
        val image = compose.onNodeWithTag("slider").captureToImage().asAndroidBitmap()
        return (0 until image.height).map { image.getPixel(image.width / 2, it) }
    }

    /** How tall the knob in the middle is drawn, in dp: the run of its color through its own middle. */
    private fun knob(): Float {
        val down = column()
        val middle = down[down.size / 2]
        return down.count { it == middle } / compose.density.density
    }

    @Test
    fun theKnobGrowsWhileItsHeldAndGoesBackOnceLetGo() {
        compose.setContent {
            CrosstuneTheme { Surface { AppSlider(value = 0.5f, onValueChange = {}, modifier = Modifier.width(300.dp).testTag("slider")) } }
        }
        assertEquals(14f, knob(), 1f)
        compose.onNodeWithTag("slider").performTouchInput { down(center) }
        compose.waitForIdle()
        assertEquals(20f, knob(), 1f)
        // Dragged on, still held.
        compose.onNodeWithTag("slider").performTouchInput { moveBy(Offset(viewConfiguration.touchSlop * 2, 0f)) }
        compose.waitForIdle()
        assertEquals(20f, knob(), 1f)
        compose.onNodeWithTag("slider").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(14f, knob(), 1f)
    }

    @Test
    fun theKnobIsTheFilledTracksColorAndDimmedWhenTheSliderIs() {
        var enabled by mutableStateOf(true)
        compose.setContent {
            CrosstuneTheme { Surface { AppSlider(value = 0.5f, onValueChange = {}, enabled = enabled, modifier = Modifier.width(300.dp).testTag("slider")) } }
        }
        fun knobColor() = column().let { it[it.size / 2] }
        fun filledColor(): Int {
            val image = compose.onNodeWithTag("slider").captureToImage().asAndroidBitmap()
            return image.getPixel(image.width / 4, image.height / 2)
        }
        val lit = knobColor()
        assertEquals(filledColor(), lit)
        enabled = false
        compose.waitForIdle()
        assertNotEquals(lit, knobColor())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun onARemoteARingShowsWhileItsOnAndUpOrDownMovesOnAsTheyrePressed() {
        lateinit var inputModes: InputModeManager
        compose.setContent {
            inputModes = LocalInputModeManager.current
            CrosstuneTheme {
                Surface {
                    Column {
                        TextButton(onClick = {}, modifier = Modifier.testTag("above")) { Text("Above") }
                        AppSlider(value = 0f, onValueChange = {}, modifier = Modifier.width(300.dp).slidesSideways().testTag("slider"))
                        TextButton(onClick = {}, modifier = Modifier.testTag("below")) { Text("Below") }
                    }
                }
            }
        }
        compose.runOnIdle { inputModes.requestInputMode(InputMode.Keyboard) }
        // The ring goes round the whole of what takes a finger, past the track above and below: the
        // knob's color, there, through the middle.
        fun ringed(): Boolean {
            val slider = compose.onNodeWithTag("slider").fetchSemanticsNode().boundsInRoot
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            val reach = 24 * compose.density.density
            val knob = image.getPixel((slider.left + 7 * compose.density.density).toInt(), slider.center.y.toInt())
            return ((slider.top - reach).toInt()..(slider.bottom + reach).toInt()).any { image.getPixel(slider.center.x.toInt(), it) == knob }
        }
        assertFalse(ringed())
        val slider = compose.onNodeWithTag("slider")
        slider.requestFocus()
        compose.waitForIdle()
        assertTrue(ringed())
        // On the press itself, as anywhere else, rather than once the key is let go.
        slider.performKeyInput { keyDown(Key.DirectionDown) }
        compose.waitForIdle()
        compose.onNodeWithTag("below").assertIsFocused()
        slider.performKeyInput { keyUp(Key.DirectionDown) }
        compose.waitForIdle()
        assertFalse(ringed())
        slider.requestFocus()
        slider.performKeyInput { keyDown(Key.DirectionUp) }
        compose.waitForIdle()
        compose.onNodeWithTag("above").assertIsFocused()
    }
}
