package com.astrovm.crosstune

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** How a layer chip and a stacked choice of the picker look: their height by what they hold, and lit with their own colors while on. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LayerChipLookTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val translation get() = testApp.getString(R.string.lyrics_translation)

    private fun height(description: String): Float = composeRule.named(description).getUnclippedBoundsInRoot().let { (it.bottom - it.top).value }

    private fun Bitmap.has(color: Int): Boolean {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        return color in pixels
    }

    @Test
    @Config(qualifiers = "en-w1000dp-h800dp-mdpi")
    fun aChipInAStackIsAsTallAsATouchTargetNeedsAndNoTaller() {
        val host = OptionsHost(composeRule)
        host.learning = Learning(script = Script.JAPANESE)
        // Too narrow for three labels side by side, wide enough for one beside its icon.
        host.show(150.dp)
        assertTrue(!composeRule.labelIsUnder(translation, composeRule.named(translation), translation))
        assertEquals(48f, height(translation), 0.01f)
    }

    @Test
    @Config(qualifiers = "en-w1000dp-h800dp-mdpi", fontScale = 0.85f)
    fun aChipInARowAtASmallFontIsStillAsTallAsItWouldBeAtTheUsualOne() {
        val host = OptionsHost(composeRule)
        host.show(OPTIONS_WIDTH)
        assertTrue("${height(translation)} tall", height(translation) >= 56f)
    }

    private fun chipLook(on: Boolean): Pair<OptionsHost, Bitmap> {
        val host = OptionsHost(composeRule)
        host.learning = Learning(script = null, translation = on)
        host.show(300.dp)
        return host to composeRule.named(translation).captureToImage().asAndroidBitmap()
    }

    @Test
    @Config(qualifiers = "en-w1000dp-h800dp-xxhdpi")
    fun aChipForALayerThatIsOnIsFilledAndItsWordsAndIconAreInTheColorOnThatFill() {
        val (host, chip) = chipLook(on = true)
        // Inside the chip at its top, clear of its icon and its words.
        assertEquals(host.colors.secondaryContainer.toArgb(), chip.getPixel(chip.width / 2, 6))
        assertTrue(chip.has(host.colors.onSecondaryContainer.toArgb()))
        assertTrue(!chip.has(host.colors.onSurfaceVariant.toArgb()))
    }

    @Test
    @Config(qualifiers = "en-w1000dp-h800dp-xxhdpi")
    fun aChipForALayerThatIsOffHasAnOutlineAndAQuietIconAndWords() {
        val (host, chip) = chipLook(on = false)
        assertEquals(host.colors.outlineVariant.toArgb(), chip.getPixel(chip.width / 2, 0))
        assertNotEquals(host.colors.secondaryContainer.toArgb(), chip.getPixel(chip.width / 2, 6))
        assertTrue(chip.has(host.colors.onSurfaceVariant.toArgb()))
        assertTrue(!chip.has(host.colors.onSecondaryContainer.toArgb()))
    }

    private fun pillLook(selected: Boolean): Pair<OptionsHost, Bitmap> {
        val host = OptionsHost(composeRule)
        host.learning = Learning(script = Script.JAPANESE, wordsAs = if (selected) WordsAs.WRITTEN else WordsAs.KANA)
        // One under another: too narrow for the three side by side.
        host.show(150.dp)
        return host to composeRule.named(choicesOf(Script.JAPANESE).first().description).captureToImage().asAndroidBitmap()
    }

    @Test
    @Config(qualifiers = "en-w1000dp-h800dp-xxhdpi")
    fun theChoiceInUseOfAStackIsFilledAndOutlinedWithItsWordsInTheColorOnThatFill() {
        val (host, pill) = pillLook(selected = true)
        assertEquals(host.colors.outline.toArgb(), pill.getPixel(pill.width / 2, 0))
        assertEquals(host.colors.secondaryContainer.toArgb(), pill.getPixel(pill.width / 2, 8))
        assertTrue(pill.has(host.colors.onSecondaryContainer.toArgb()))
    }

    @Test
    @Config(qualifiers = "en-w1000dp-h800dp-xxhdpi")
    fun aChoiceNotInUseOfAStackIsOnlyOutlined() {
        val (host, pill) = pillLook(selected = false)
        assertEquals(host.colors.outline.toArgb(), pill.getPixel(pill.width / 2, 0))
        assertNotEquals(host.colors.secondaryContainer.toArgb(), pill.getPixel(pill.width / 2, 8))
        assertTrue(pill.has(host.colors.onSurface.toArgb()))
        assertTrue(!pill.has(host.colors.onSecondaryContainer.toArgb()))
    }

    /** Whether [bitmap] has [color] in the part of the chip [fromX] to [toX] across and [fromY] to [toY] down, in dp at [scale] pixels each. */
    private fun Bitmap.hasIn(color: Int, scale: Int, fromX: Int, toX: Int, fromY: Int, toY: Int): Boolean =
        (fromY * scale until minOf(toY * scale, height)).any { y -> (fromX * scale until minOf(toX * scale, width)).any { x -> getPixel(x, y) == color } }

    @Test
    @Config(qualifiers = "en-w1000dp-h800dp-xxhdpi")
    fun theTranslationIconIsDrawnOverItsLabelInARow() {
        val (host, chip) = chipLook(on = false)
        val color = host.colors.onSurfaceVariant.toArgb()
        // In a row an icon is 8 dp under the chip's top and 24 dp tall; its label is under that.
        val middle = chip.width / 6
        assertTrue(chip.hasIn(color, 3, middle - 15, middle + 15, 8, 30))
    }

    @Test
    @Config(qualifiers = "en-w1000dp-h800dp-xxhdpi")
    fun theTranslationIconIsDrawnBesideItsLabelInAStack() {
        val host = OptionsHost(composeRule)
        host.learning = Learning(script = Script.JAPANESE)
        host.show(150.dp)
        val chip = composeRule.named(translation).captureToImage().asAndroidBitmap()
        // In a stack the icon is 12 dp from the chip's start, in a box of 24 dp, and the label starts 12 dp after that.
        assertTrue(chip.hasIn(host.colors.onSurfaceVariant.toArgb(), 3, 12, 36, 8, 40))
    }

    @Test
    @Config(qualifiers = "en-w1000dp-h800dp-mdpi")
    fun theSubOptionSwitchUsesTheSmallerBodyStyle() {
        val host = OptionsHost(composeRule)
        host.learning = Learning(script = Script.JAPANESE, romanized = true)
        host.show(OPTIONS_WIDTH)
        val drawn = composeRule.onNodeWithText(testApp.getString(R.string.lyrics_romaji_typed), useUnmergedTree = true).textLayout()
        assertEquals(host.bodyMedium.fontSize, drawn.layoutInput.style.fontSize)
        assertNotEquals(host.bodyLarge.fontSize, drawn.layoutInput.style.fontSize)
    }
}
