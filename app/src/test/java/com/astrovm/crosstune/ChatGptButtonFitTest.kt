package com.astrovm.crosstune

import android.app.Application
import android.icu.text.BreakIterator
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/**
 * The lyrics screen's **About the song** sheet, signed out of ChatGPT, in a window as narrow as a split screen gives, at the
 * largest font: **Continue with ChatGPT** shows its whole label, broken between words and never inside one (Issue #1510), in
 * every language the app ships. At a normal width and font it's one line beside OpenAI's logo, as it was.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatGptButtonFitTest(private val language: String, private val widthDp: Int, private val fontScale: Float) {

    companion object {
        private val languages = listOf("en", "de", "es", "fr", "hi", "in", "it", "ja", "ko", "nl", "pl", "pt", "ru", "tr", "zh-rCN", "zh-rTW")

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1} dp at {2}x")
        fun windows(): List<Array<Any>> =
            languages.flatMap { language -> listOf(200, 240).map { arrayOf<Any>(language, it, 2f) } } + listOf(arrayOf<Any>("en", 360, 1f))
    }

    @get:Rule
    val composeRule = createComposeRule()

    private fun string(id: Int, vararg args: Any): String = ApplicationProvider.getApplicationContext<Application>().getString(id, *args)

    private fun openTheSheet() {
        RuntimeEnvironment.setQualifiers("$language-w${widthDp}dp-h800dp")
        RuntimeEnvironment.setFontScale(fontScale)
        composeRule.setContent {
            CrosstuneTheme { LyricsScreen(UiState(lyricsFor = MusicMetadata("River Road", "The Walkers"), lyrics = "Walking down"), ScreenActions()) }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_about_song)).performClick()
        composeRule.waitForIdle()
    }

    private fun label(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        val node = composeRule.onNode(hasText(string(R.string.chatgpt_continue)), useUnmergedTree = true).performScrollTo()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    @Test
    fun theLabelIsBrokenBetweenWordsAndNeverCut() {
        openTheSheet()
        val words = label()
        val text = words.layoutInput.text.text
        assertFalse("\"$text\" is cut short", (0 until words.lineCount).any(words::isLineEllipsized))
        assertFalse("\"$text\" is cut off", words.didOverflowHeight || words.multiParagraph.height > words.size.height + 0.5f)
        // Each line ends where a word does, as the language finds its words: no letters of one are left for the next line.
        val boundaries = BreakIterator.getWordInstance(Locale.getDefault())
        boundaries.setText(text)
        for (line in 0 until words.lineCount - 1) {
            val end = words.getLineEnd(line, visibleEnd = true)
            assertTrue("\"$text\" breaks inside a word at $end of ${text.length}, in a line of ${words.size.width} px", boundaries.isBoundary(end))
        }
        // Nothing of it is drawn past its own box, where the button would clip it.
        for (line in 0 until words.lineCount) {
            assertTrue("\"$text\" line $line is ${words.getLineRight(line)} px of ${words.size.width}", words.getLineRight(line) <= words.size.width + 0.5f)
        }
    }

    @Test
    fun theButtonStaysInTheWindow() {
        openTheSheet()
        val button = composeRule.onNodeWithText(string(R.string.chatgpt_continue)).performScrollTo().getUnclippedBoundsInRoot()
        val window = DpRect(0.dp, 0.dp, widthDp.dp, 800.dp)
        assertTrue("button at ${button.left}..${button.right} of ${window.left}..${window.right}", button.left >= window.left && button.right <= window.right)
    }

    /** Where the label fits beside the logo, as at a normal width and font, it's one line, beside it. */
    @Test
    fun atANormalWidthItIsOneLineBesideTheLogo() {
        assumeTrue(fontScale <= 1f)
        openTheSheet()
        val words = label()
        assertEquals(1, words.lineCount)
        val text = composeRule.onNode(hasText(string(R.string.chatgpt_continue)), useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("label at ${text.left}, ${text.top}", text.left.value > 40f)
    }
}
