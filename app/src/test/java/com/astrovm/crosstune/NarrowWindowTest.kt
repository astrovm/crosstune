package com.astrovm.crosstune

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The words menu's options in a window as narrow as a split screen or a floating window gives, at the largest font a phone
 * has: ChatGPT's mark keeps its size beside the written choice, and every label stays whole on one line. The menu has 64 dp
 * less than its window, so a 200 dp window is 136 dp of options and a 240 dp one 176 dp.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w360dp-h800dp", fontScale = 2f)
class NarrowWindowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun assertFitsIn(options: Dp): OptionsHost {
        val host = OptionsHost(composeRule)
        host.learning = Learning(script = Script.JAPANESE, fromRomaji = true)
        host.show(options)
        val mark = composeRule.named(testApp.getString(R.string.lyrics_from_romaji)).getUnclippedBoundsInRoot()
        assertEquals("the mark's width in $options", 14f, (mark.right - mark.left).value, 0.01f)
        assertEquals("the mark's height in $options", 14f, (mark.bottom - mark.top).value, 0.01f)
        val written = choicesOf(Script.JAPANESE).first()
        val label = composeRule.textIn(written.description, written.label).getUnclippedBoundsInRoot()
        assertTrue("the mark $mark is over the label $label in $options", mark.left >= label.right)
        val labels = choicesOf(Script.JAPANESE).map { it.description to it.label } + chipsOf(Script.JAPANESE).map { it.description to it.label }
        for ((description, text) in labels) {
            val words = composeRule.textIn(description, text)
            val drawn = words.textLayout()
            val said = "$text in $options"
            assertEquals("$said is on more than a line", 1, drawn.lineCount)
            assertFalse("$said is cut short", drawn.isLineEllipsized(0))
            val room = with(host.density) { words.getUnclippedBoundsInRoot().let { (it.right - it.left).toPx() } }
            assertTrue("$said is ${drawn.getLineRight(0) - drawn.getLineLeft(0)} px of the $room it has", drawn.getLineRight(0) - drawn.getLineLeft(0) <= room + 0.5f)
        }
        return host
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun inGermanInA200DpWindowTheMarkIsWholeAndTheLabelsAreOnOneLine() {
        assertFitsIn(136.dp)
    }

    @Test
    @Config(qualifiers = "nl-w360dp-h800dp", fontScale = 2f)
    fun inDutchInA200DpWindowTheMarkIsWholeBesideOrigineel() {
        assertFitsIn(136.dp)
    }

    @Test
    @Config(qualifiers = "ru-w360dp-h800dp", fontScale = 2f)
    fun inRussianInA240DpWindowTheMarkIsWholeToo() {
        assertFitsIn(176.dp)
    }

    @Test
    @Config(qualifiers = "pl-w360dp-h800dp", fontScale = 2f)
    fun inPolishInA240DpWindowTlumaczenieIsWholeOnOneLine() {
        assertFitsIn(176.dp)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun inGermanInA240DpWindowUbersetzungIsWholeOnOneLine() {
        assertFitsIn(176.dp)
    }

    @Test
    @Config(qualifiers = "en-w360dp-h800dp", fontScale = 2f)
    fun inEnglishInA200DpWindowTheMarkIsWhole() {
        assertFitsIn(136.dp)
    }

    /** Below the usual font a label is already smaller than the size it shrinks down to, which must not be asked for as a range backwards. */
    @Test
    @Config(qualifiers = "en-w360dp-h800dp", fontScale = 0.85f)
    fun belowTheUsualFontTheStackedLabelsAreWholeAndTheMarkToo() {
        assertFitsIn(136.dp)
    }
}
