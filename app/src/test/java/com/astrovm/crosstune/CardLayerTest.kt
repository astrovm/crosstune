package com.astrovm.crosstune

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import kotlin.math.abs
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h2000dp")
class CardLayerTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aHiddenLayerIsOutlinedWithDashes() {
        compose.setContent {
            CrosstuneTheme {
                Box(Modifier.size(360.dp)) {
                    CardSideEditor(SavedLine("夜の空", title = "Demo", artist = "Band"), CardSide(translation = false), Learning(), onPlay = {}, canPlay = false, playing = false, onChange = {})
                }
            }
        }
        val layer = compose.onNodeWithTag("card-layer-${R.string.lyrics_translation}").captureToImage().asAndroidBitmap()
        // Down the straight part of the left edge, a dashed outline comes and goes.
        val edge = (12 until layer.height - 12).map { layer.getPixel(0, it) }.toSet()
        assertTrue("A hidden layer's outline has gaps in it", edge.size > 1)
    }

    @Test
    fun aShownLayerIsOutlinedWholeAndItsWordsAreClearerThanAHiddenOnes() {
        compose.setContent {
            CrosstuneTheme {
                Column(Modifier.size(360.dp, 1200.dp)) {
                    for (shown in listOf(true, false)) {
                        CardSideEditor(line, CardSide(translation = shown), Learning(), onPlay = {}, canPlay = false, playing = false, onChange = {})
                    }
                }
            }
        }
        val layers = compose.onAllNodesWithTag("card-layer-${R.string.lyrics_translation}")
        val shown = layers[0].captureToImage().asAndroidBitmap()
        val hidden = layers[1].captureToImage().asAndroidBitmap()
        assertTrue("A shown layer's outline has no gaps", (12 until shown.height - 12).map { shown.getPixel(0, it) }.toSet().size == 1)
        assertTrue("A hidden layer's words are fainter", contrast(shown) > contrast(hidden))
    }

    @Test
    fun theSoundsEyeIsOpenWhileItsShownAndShutWhileItsHidden() {
        var sound by mutableStateOf(false)
        compose.setContent {
            CrosstuneTheme {
                Column(Modifier.size(360.dp, 600.dp)) {
                    CardSideEditor(line, CardSide(sound = sound), Learning(), onPlay = {}, canPlay = false, playing = false, onChange = { sound = it.sound })
                    for ((tag, eye) in listOf("open" to R.drawable.ic_visibility, "shut" to R.drawable.ic_visibility_off)) {
                        Box(Modifier.size(48.dp).testTag(tag), contentAlignment = Alignment.Center) { AppIcon(eye, contentDescription = null) }
                    }
                }
            }
        }
        val toggle = compose.onNodeWithContentDescription(context.getString(R.string.practice_play))
        // The same icon drawn in another place can be a shade off at its edges, never more.
        fun looksLike(tag: String): Boolean {
            val drawn = toggle.captureToImage().asAndroidBitmap()
            val icon = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
            return (0 until drawn.width).all { x -> (0 until drawn.height).all { y -> shade(drawn.getPixel(x, y), icon.getPixel(x, y)) <= 2 } }
        }
        assertTrue(looksLike("shut"))
        assertFalse(looksLike("open"))
        toggle.performClick()
        compose.waitForIdle()
        assertTrue(looksLike("open"))
    }

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private val line = SavedLine("夜の空", title = "Demo", artist = "Band")

    /** How far apart two colors are, in the channel they differ most in. */
    private fun shade(one: Int, other: Int) = listOf(16, 8, 0).maxOf { shift -> abs((one shr shift and 0xFF) - (other shr shift and 0xFF)) }

    /** How far the inside of a layer, past its outline, gets from the color at its start. */
    private fun contrast(layer: Bitmap): Int {
        val inset = 6
        val ground = Color.luminance(layer.getPixel(inset, inset))
        return (inset until layer.width - inset).maxOf { x ->
            (inset until layer.height - inset).maxOf { y -> (abs(Color.luminance(layer.getPixel(x, y)) - ground) * 1000).toInt() }
        }
    }
}
