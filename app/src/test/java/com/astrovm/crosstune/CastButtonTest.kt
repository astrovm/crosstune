package com.astrovm.crosstune

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-mdpi")
class CastButtonTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun theButtonKeepsItsTvAndItsTapWhileTheRestOfTheBarChanges() {
        val state = UiState(castingTo = "Living room")
        var taps = 0
        val click: () -> Unit = { taps++ }
        var label by mutableStateOf("Before")
        compose.setContent {
            CrosstuneTheme {
                Row {
                    CastButton(state, click)
                    androidx.compose.material3.Text(label, Modifier.testTag(label))
                }
            }
        }
        compose.onNodeWithTag("Before").assertExists()
        compose.runOnIdle { label = "After" }
        compose.onNodeWithTag("After").assertExists()
        compose.onNodeWithContentDescription("Casting to Living room").performClick()
        assertEquals(1, taps)
    }

    @Test
    fun castingLightsTheConnectedIconAndNamesTheTvWhileKeepingTheButtonClickable() {
        var to by mutableStateOf<String?>(null)
        var taps = 0
        compose.setContent {
            CrosstuneTheme {
                Row {
                    CastButton(UiState(castingTo = to), { taps++ }, Modifier.size(64.dp).testTag("actual"))
                    IconButton({}, Modifier.size(64.dp).testTag("expected")) {
                        if (to == null) AppIcon(R.drawable.ic_cast, null, tint = LocalContentColor.current)
                        else AppIcon(R.drawable.ic_cast_connected, null, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        fun pixels(tag: String): IntArray {
            val bitmap = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
            return IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
        }
        compose.onNodeWithTag("actual").assertWidthIsEqualTo(64.dp).assertHeightIsEqualTo(64.dp)
        assertArrayEquals(pixels("expected"), pixels("actual"))
        // Compare the icons before tapping: a tap starts a ripple on just the real button.
        compose.runOnIdle { to = "Living room" }
        compose.onNodeWithContentDescription("Casting to Living room").assertExists()
        assertArrayEquals(pixels("expected"), pixels("actual"))
        compose.onNodeWithTag("actual").performClick()
        compose.runOnIdle { to = null }
        compose.onNodeWithTag("actual").performClick()
        assertEquals(2, taps)
    }
    @Test
    fun theSongCardUsesTheConnectedIconOnlyWhileCasting() {
        var to by mutableStateOf<String?>(null)
        var referenceAt by mutableStateOf<IntOffset?>(null)
        var primary = 0
        compose.setContent {
            CrosstuneTheme {
                primary = MaterialTheme.colorScheme.primary.toArgb()
                Box {
                    CrosstuneScreen(UiState(result = MusicMetadata("Song", "Artist"), castAround = true, castingTo = to), ScreenActions())
                    referenceAt?.let { position ->
                        AppIcon(if (to == null) R.drawable.ic_cast else R.drawable.ic_cast_connected, null,
                            Modifier.offset { position }.size(22.dp).background(MaterialTheme.colorScheme.surface).testTag("reference"),
                            tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        for (name in listOf(null, "Living room")) {
            compose.runOnIdle {
                referenceAt = null
                to = name
            }
            val button = compose.onNodeWithContentDescription(if (name == null) "Cast to a TV" else "Casting to Living room")
            val actual = button.captureToImage().asAndroidBitmap()
            val size = with(compose.density) { 22.dp.roundToPx() }
            val left = (actual.width - size) / 2
            val top = with(compose.density) { 8.dp.roundToPx() }
            // Dithering depends on the screen position. Draw the reference there after capturing the button.
            val origin = button.fetchSemanticsNode().boundsInRoot.topLeft.round() + IntOffset(left, top)
            compose.runOnIdle { referenceAt = origin }
            val expected = compose.onNodeWithTag("reference").captureToImage().asAndroidBitmap()
            val reference = IntArray(size * size).also { expected.getPixels(it, 0, size, 0, 0, size, size) }
            val shown = IntArray(size * size).also { actual.getPixels(it, 0, size, left, top, size, size) }
            org.junit.Assert.assertTrue("Reference has visible ink", reference.any { it == primary })
            assertArrayEquals("The card shows the expected Cast icon", reference, shown)
        }
    }

}
