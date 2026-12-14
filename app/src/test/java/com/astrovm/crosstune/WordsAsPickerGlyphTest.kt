package com.astrovm.crosstune

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What each choice of the Show as picker shows besides its label, whether the choices share a row or lie one under another. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w1000dp-h800dp-mdpi")
class WordsAsPickerGlyphTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun assertGlyphsOf(script: Script, width: Int, glyphs: List<String>) {
        val host = OptionsHost(composeRule)
        host.learning = Learning(script = script)
        host.show(1000.dp)
        host.widePx(width)
        // Each glyph is drawn, in its own choice, in the order the choices come, and in no other.
        val choices = choicesOf(script)
        assertEquals(glyphs.size, choices.size)
        choices.forEachIndexed { index, choice ->
            composeRule.textIn(choice.description, glyphs[index]).assertExists()
            for (other in glyphs.filterIndexed { at, _ -> at != index }.filter { it != glyphs[index] }) {
                composeRule.onAllNodes(hasText(other) and hasAnyAncestor(hasContentDescription(choice.description)), useUnmergedTree = true).assertCountEquals(0)
            }
        }
    }

    @Test
    fun japaneseShowsItsWrittenGlyphKanaAndLatinInARow() = assertGlyphsOf(Script.JAPANESE, 1000, listOf("日", "あ", "Aa"))

    @Test
    fun japaneseShowsThemOneUnderAnotherToo() = assertGlyphsOf(Script.JAPANESE, 120, listOf("日", "あ", "Aa"))

    @Test
    fun koreanShowsItsOwnLetter() = assertGlyphsOf(Script.KOREAN, 1000, listOf("한", "Aa"))

    @Test
    fun chineseShowsItsOwnLetterStacked() = assertGlyphsOf(Script.CHINESE, 120, listOf("中", "Aa"))
}
