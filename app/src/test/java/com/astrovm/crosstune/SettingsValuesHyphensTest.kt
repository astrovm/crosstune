package com.astrovm.crosstune

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings' values at the usual font, where a value has one size only: Android hyphenates one only where a word of it does not fit its room
 * whole, and not where a word would fit whole on the next line, which at the usual font a narrow window or a split screen gives too.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w200dp-h2400dp-xxhdpi", fontScale = 1f)
class SettingsValuesHyphensTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var measurer: TextMeasurer

    /** What the values are drawn in, with the room each was given and the width of its widest word in it. */
    private fun values(): List<Triple<TextLayoutResult, Int, Int>> {
        composeRule.setContent {
            CrosstuneTheme {
                measurer = rememberTextMeasurer()
                SettingsScreen(UiState(), ScreenActions(), onBack = {})
            }
        }
        composeRule.waitForIdle()
        return composeRule.onAllNodes(hasTestTag(MENU_VALUE_TAG), useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { node ->
            mutableListOf<TextLayoutResult>().takeIf { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) == true }?.singleOrNull()
        }.map { drawn ->
            Triple(drawn, drawn.layoutInput.constraints.maxWidth, drawn.layoutInput.text.text.replace("-", "- ").split(' ').maxOf { measurer.measure(it, drawn.layoutInput.style).size.width })
        }
    }

    @Test
    fun aValueWhoseWordsAllFitItsRoomIsNotHyphenatedAtTheUsualFont() {
        val fitting = values().filter { (drawn, room, widest) -> widest <= room && '-' !in drawn.layoutInput.text.text }
        assertTrue("every value has a hyphen or a word that does not fit", fitting.isNotEmpty())
        for ((drawn, room, widest) in fitting) assertEquals("\"${drawn.layoutInput.text.text}\" has its widest word at $widest px of $room", Hyphens.None, drawn.layoutInput.style.hyphens)
    }

    @Test
    @Config(qualifiers = "de-w100dp-h2400dp-xxhdpi", fontScale = 1f)
    fun aValueWithAWordWiderThanItsRoomIsHyphenatedAtTheUsualFontAndNotCutOff() {
        val wide = values().filter { (_, room, widest) -> widest > room }
        assertTrue("no value has a word wider than its room", wide.isNotEmpty())
        for ((drawn, room, widest) in wide) {
            val text = drawn.layoutInput.text.text
            assertEquals("\"$text\" has its widest word at $widest px of $room", Hyphens.Auto, drawn.layoutInput.style.hyphens)
            assertEquals("a letter of \"$text\" is cut off", text.replace(" ", ""), (0 until drawn.lineCount).joinToString("") { text.substring(drawn.getLineStart(it), drawn.getLineEnd(it, visibleEnd = true)) }.replace(" ", ""))
        }
    }
}
