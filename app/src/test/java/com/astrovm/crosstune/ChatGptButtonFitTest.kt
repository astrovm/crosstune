package com.astrovm.crosstune

import android.app.Application
import android.icu.text.BreakIterator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/**
 * **Continue with ChatGPT**, in both the lyrics screen's **About the song** sheet and **Settings → ChatGPT**,
 * signed out of ChatGPT, in a window as narrow as a split screen gives, at the largest font: the button shows
 * its whole label, broken between words and never inside one (Issue #1510), in every language the app ships.
 * At a normal width and font it's one line beside OpenAI's logo, as it was.
 *
 * Each test goes through the languages itself, not as a parameterized class: PIT runs no test of
 * a `ParameterizedRobolectricTestRunner` class, so a mutant in the label's code would live.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatGptButtonFitTest {

    private val languages = listOf("en", "de", "es", "fr", "hi", "in", "it", "ja", "ko", "nl", "pl", "pt", "ru", "tr", "zh-rCN", "zh-rTW")

    /** What the sheet shows of the button, in one language, window and font. */
    private class Shown(val words: TextLayoutResult, val asked: Int, val label: DpRect, val button: DpRect)

    private fun string(id: Int): String = ApplicationProvider.getApplicationContext<Application>().getString(id)

    @OptIn(ExperimentalTestApi::class)
    private fun inTheSheet(language: String, widthDp: Int, fontScale: Float, check: (Shown) -> Unit) =
        shown(language, widthDp, fontScale, {
            LyricsScreen(UiState(lyricsFor = MusicMetadata("River Road", "The Walkers"), lyrics = "Walking down"), ScreenActions())
        }, beforeRead = {
            onNodeWithContentDescription(string(R.string.lyrics_about_song)).performClick()
            waitForIdle()
        }, check = check)

    @OptIn(ExperimentalTestApi::class)
    private fun inSettings(language: String, widthDp: Int, fontScale: Float, check: (Shown) -> Unit) =
        shown(language, widthDp, fontScale, {
            SettingsScreen(UiState(), ScreenActions(), onBack = {}, openSource = "chatgpt")
        }, check = check)

    @OptIn(ExperimentalTestApi::class)
    private fun shown(
        language: String,
        widthDp: Int,
        fontScale: Float,
        content: @Composable () -> Unit,
        beforeRead: ComposeUiTest.() -> Unit = {},
        check: (Shown) -> Unit
    ) {
        RuntimeEnvironment.setQualifiers("$language-w${widthDp}dp-h800dp")
        RuntimeEnvironment.setFontScale(fontScale)
        runComposeUiTest {
            // How wide the label is at the size the button asks for.
            var asked = 0
            setContent {
                CrosstuneTheme {
                    asked = rememberTextMeasurer().measure(string(R.string.chatgpt_continue), MaterialTheme.typography.labelLarge).size.width
                    content()
                }
            }
            waitForIdle()
            beforeRead()
            val layouts = mutableListOf<TextLayoutResult>()
            val node = onNode(hasText(string(R.string.chatgpt_continue)), useUnmergedTree = true).performScrollTo()
            check(node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) == true)
            val button = onNodeWithText(string(R.string.chatgpt_continue)).performScrollTo().getUnclippedBoundsInRoot()
            check(Shown(layouts.single(), asked, node.getUnclippedBoundsInRoot(), button))
        }
    }

    /** What a reader sees, line by line, said outright: no word of it is split. */
    private val lines = mapOf(
        ("en" to 200) to "Continue/with/ChatGPT", ("en" to 240) to "Continue/with/ChatGPT",
        ("de" to 200) to "Weiter/mit/ChatGPT", ("de" to 240) to "Weiter/mit/ChatGPT",
        ("ja" to 200) to "ChatGPT/で続行", ("ja" to 240) to "ChatGPT で/続行",
        // "ChatGPT로" is one word in Korean, and so is "Продолжить" with its letters.
        ("ko" to 200) to "ChatGPT로/계속하기", ("ko" to 240) to "ChatGPT로/계속하기",
        ("ru" to 200) to "Продолжить/с ChatGPT", ("ru" to 240) to "Продолжить/с ChatGPT",
        ("zh-rCN" to 200) to "继续使用/ChatGPT", ("zh-rTW" to 200) to "繼續使用/ChatGPT",
    )

    private fun checkNarrow(place: String, language: String, widthDp: Int, shown: Shown, expectedLines: String? = null) {
        val words = shown.words
        val text = words.layoutInput.text.text
        val where = "$place, $language at $widthDp dp: \"$text\""
        assertFalse("$where is cut short", (0 until words.lineCount).any(words::isLineEllipsized))
        assertFalse("$where is cut off", words.didOverflowHeight || words.multiParagraph.height > words.size.height + 0.5f)
        // Each line ends at a space; or, where Chinese and Japanese have none, where the dictionary ends a word.
        val boundaries = BreakIterator.getWordInstance(Locale.forLanguageTag(language))
        boundaries.setText(text)
        val unspaced = language == "ja" || language.startsWith("zh")
        for (line in 0 until words.lineCount - 1) {
            val end = words.getLineEnd(line, visibleEnd = true)
            val atSpace = text[end].isWhitespace() || text[end - 1].isWhitespace()
            assertTrue("$where breaks inside a word at $end of ${text.length}, in a line of ${words.size.width} px", atSpace || (unspaced && boundaries.isBoundary(end)))
        }
        // Nothing of it is drawn past its own box, where the button would clip it.
        for (line in 0 until words.lineCount) {
            assertTrue("$where line $line is ${words.getLineRight(line)} px of ${words.size.width}", words.getLineRight(line) <= words.size.width + 0.5f)
        }
        // The label stays inside its button.
        assertTrue(
            "$where: label ${shown.label} outside button ${shown.button}",
            shown.label.left >= shown.button.left && shown.label.right <= shown.button.right &&
                shown.label.top >= shown.button.top && shown.label.bottom <= shown.button.bottom
        )
        expectedLines?.let { wanted ->
            assertEquals(where, wanted, (0 until words.lineCount).joinToString("/") { text.substring(words.getLineStart(it), words.getLineEnd(it, visibleEnd = true)) })
        }
        // The button stays in the window.
        val window = DpRect(0.dp, 0.dp, widthDp.dp, 800.dp)
        assertTrue("$where: button at ${shown.button.left}..${shown.button.right} of ${window.left}..${window.right}", shown.button.left >= window.left && shown.button.right <= window.right)
    }

    @Test
    fun atTheLargestFontInANarrowWindowTheLabelIsBrokenBetweenWordsAndNeverCut() {
        for (language in languages) for (widthDp in listOf(200, 240)) inTheSheet(language, widthDp, 2f) { shown ->
            checkNarrow("sheet", language, widthDp, shown, lines[language to widthDp])
        }
    }

    @Test
    fun inSettingsAtTheLargestFontInANarrowWindowTheLabelIsBrokenBetweenWordsAndNeverCut() {
        for (language in languages) for (widthDp in listOf(200, 240)) inSettings(language, widthDp, 2f) { shown ->
            checkNarrow("settings", language, widthDp, shown)
        }
    }

    /** Where the label fits beside the logo, as at a normal width and font, it's one line, beside it, at the size the button asks for. */
    @Test
    fun atANormalWidthAndFontTheLabelIsOneLineBesideTheLogoAtTheSizeAsked() {
        for (language in languages) {
            inTheSheet(language, 360, 1f) { shown -> checkNormal("sheet", language, shown) }
            inSettings(language, 360, 1f) { shown -> checkNormal("settings", language, shown) }
        }
    }

    private fun checkNormal(place: String, language: String, shown: Shown) {
        val text = shown.words.layoutInput.text.text
        assertEquals("$place, $language: \"$text\" lines", 1, shown.words.lineCount)
        // Its size is the one the button asks for, not a smaller one.
        assertEquals("$place, $language: \"$text\" width", shown.asked.toFloat(), shown.words.size.width.toFloat(), 0.5f)
        assertTrue("$place, $language: label at ${shown.label.left}, ${shown.label.top}", shown.label.left.value > 40f)
    }
}
