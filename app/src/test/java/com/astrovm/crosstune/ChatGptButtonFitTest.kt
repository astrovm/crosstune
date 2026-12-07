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
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material3.MaterialTheme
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
            languages.flatMap { language -> listOf(200, 240).map { arrayOf<Any>(language, it, 2f) } } + languages.map { arrayOf<Any>(it, 360, 1f) }
    }

    @get:Rule
    val composeRule = createComposeRule()

    /** How wide the label is at the size the button asks for. */
    private var asked = 0

    private fun string(id: Int, vararg args: Any): String = ApplicationProvider.getApplicationContext<Application>().getString(id, *args)

    private fun openTheSheet() {
        RuntimeEnvironment.setQualifiers("$language-w${widthDp}dp-h800dp")
        RuntimeEnvironment.setFontScale(fontScale)
        composeRule.setContent {
            CrosstuneTheme {
                asked = rememberTextMeasurer().measure(string(R.string.chatgpt_continue), MaterialTheme.typography.labelLarge).size.width
                LyricsScreen(UiState(lyricsFor = MusicMetadata("River Road", "The Walkers"), lyrics = "Walking down"), ScreenActions())
            }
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
        // Each line ends at a space; or, where Chinese and Japanese have none, where the dictionary ends a word.
        val boundaries = BreakIterator.getWordInstance(Locale.forLanguageTag(language))
        boundaries.setText(text)
        val unspaced = language == "ja" || language.startsWith("zh")
        for (line in 0 until words.lineCount - 1) {
            val end = words.getLineEnd(line, visibleEnd = true)
            val atSpace = text[end].isWhitespace() || text[end - 1].isWhitespace()
            assertTrue("\"$text\" breaks inside a word at $end of ${text.length}, in a line of ${words.size.width} px", atSpace || (unspaced && boundaries.isBoundary(end)))
        }
        // Nothing of it is drawn past its own box, where the button would clip it.
        for (line in 0 until words.lineCount) {
            assertTrue("\"$text\" line $line is ${words.getLineRight(line)} px of ${words.size.width}", words.getLineRight(line) <= words.size.width + 0.5f)
        }
    }

    /** What a reader sees, line by line, said outright: no word of it is split. */
    @Test
    fun theLinesAreTheWordsAReaderSees() {
        val expected = mapOf(
            ("en" to 200) to "Continue/with/ChatGPT", ("en" to 240) to "Continue/with/ChatGPT",
            ("de" to 200) to "Weiter/mit/ChatGPT", ("de" to 240) to "Weiter/mit/ChatGPT",
            ("ja" to 200) to "ChatGPT/で続行", ("ja" to 240) to "ChatGPT で/続行",
            // "ChatGPT로" is one word in Korean, and so is "Продолжить" with its letters.
            ("ko" to 200) to "ChatGPT로/계속하기", ("ko" to 240) to "ChatGPT로/계속하기",
            ("ru" to 200) to "Продолжить/с ChatGPT", ("ru" to 240) to "Продолжить/с ChatGPT",
            ("zh-rCN" to 200) to "继续使用/ChatGPT", ("zh-rTW" to 200) to "繼續使用/ChatGPT",
        )
        val wanted = expected[language to widthDp]
        assumeTrue(wanted != null && fontScale > 1f)
        openTheSheet()
        val words = label()
        val text = words.layoutInput.text.text
        assertEquals(wanted, (0 until words.lineCount).joinToString("/") { text.substring(words.getLineStart(it), words.getLineEnd(it, visibleEnd = true)) })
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
        // At the size the button asks for, not a smaller one.
        assertEquals(asked.toFloat(), words.size.width.toFloat(), 0.5f)
        val text = composeRule.onNode(hasText(string(R.string.chatgpt_continue)), useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("label at ${text.left}, ${text.top}", text.left.value > 40f)
    }
}
