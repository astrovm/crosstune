package com.astrovm.crosstune

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.LineBreak
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #1357: a Settings value in Korean, Japanese or Chinese is not broken between two letters of a word. Each case is a value, in a window at a
 * font, with the lines and the size (in sp, of each row that draws it on more than a line) Robolectric's native text layout draws it in: Korean and Japanese by phrase, as Android 13 and later have it, and Chinese a size down.
 * (What a phone with Android's own fonts draws is checked on a phone.)
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ValuesInLettersTest(private val language: String, private val window: Int, private val fontScale: Float, private val value: String, private val lines: List<String>, private val sizes: List<Float>) {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theValueIsDrawnInTheseLinesAndInTheseSizes() {
        RuntimeEnvironment.setQualifiers("$language-w${window}dp-h2400dp-xxhdpi")
        RuntimeEnvironment.setFontScale(fontScale)
        composeRule.setContent {
            CrosstuneTheme {
                SettingsScreen(UiState(), ScreenActions(), onBack = {})
            }
        }
        composeRule.waitForIdle()
        val drawn = composeRule.onAllNodes(hasTestTag(MENU_VALUE_TAG), useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { node ->
            mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.singleOrNull()
        }.filter { it.layoutInput.text.text == value && it.lineCount > 1 }
        // The same value is in more than one row, the one of a wider room fits on a line, and is no case of a break.
        assertTrue("$language at $window dp, font $fontScale, draws \"$value\" ${drawn.size} times on more than a line", drawn.isNotEmpty())
        for (shown in drawn) {
            val where = "$language at $window dp, font $fontScale: \"$value\" in ${shown.layoutInput.style.fontSize}"
            assertEquals(where, lines, (0 until shown.lineCount).map { value.substring(shown.getLineStart(it), shown.getLineEnd(it, visibleEnd = true)) })
            // Phrases only for a value with Hangul or kana in it: Chinese has none to give, and a Latin value breaks as it did.
            val phrased = shown.layoutInput.style.lineBreak == LineBreak.Simple.copy(wordBreak = LineBreak.WordBreak.Phrase)
            assertEquals("$where is by phrase", language == "ko" || language == "ja", phrased)
        }
        assertEquals("$language at $window dp, font $fontScale: \"$value\" sizes, sp", sizes, drawn.map { it.layoutInput.style.fontSize.value })
    }

    companion object {
        private val CHINESE = listOf("在 YouTube", "Music 中播放")

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "case {index}: {0} {1} dp x{2}")
        fun cases(): List<Array<Any>> = listOf(
            // The value's name is the same in every language of its window, so each case is one value of one language's Settings.
            arrayOf("ko", 200, 2f, "시스템 기본값", listOf("시스템", "기본값"), listOf(14f, 14f)),
            arrayOf("ko", 240, 2f, "시스템 기본값", listOf("시스템", "기본값"), listOf(14f, 14f)),
            arrayOf("ko", 200, 1f, "YouTube Music에서 재생", listOf("YouTube", "Music에서 재생"), listOf(14f)),
            arrayOf("ko", 240, 1f, "YouTube Music에서 재생", listOf("YouTube Music에서", "재생"), listOf(14f)),
            arrayOf("ja", 200, 2f, "システムのデフォルト", listOf("システムの", "デフォルト"), listOf(10.75f, 8.5f)),
            arrayOf("ja", 240, 2f, "システムのデフォルト", listOf("システムの", "デフォルト"), listOf(14f, 13.25f)),
            arrayOf("ja", 200, 1f, "システムのデフォルト", listOf("システムの", "デフォルト"), listOf(14f, 14f)),
            arrayOf("ja", 240, 1f, "システムのデフォルト", listOf("システムの", "デフォルト"), listOf(14f)),
            arrayOf("ja", 200, 1f, "YouTube Musicで再生", listOf("YouTube", "Musicで再生"), listOf(14f)),
            // The counts of the links' services and of the visuals, which end in "켜짐" and "オン": no line ends inside either.
            arrayOf("ko", 240, 2f, "6개 중 0개 켜짐", listOf("6개 중 0개", "켜짐"), listOf(14f)),
            arrayOf("ko", 200, 2f, "6개 중 0개 켜짐", listOf("6개 중 0개", "켜짐"), listOf(14f)),
            arrayOf("ko", 240, 2f, "150개 중 150개 켜짐", listOf("150개 중", "150개 켜짐"), listOf(14f)),
            // No space between the number and its counter, as Japanese writes it: the line ends before the number, never between it and its "個" (at 240 dp it fits on one line).
            arrayOf("ja", 200, 2f, "6個中0個オン", listOf("6個中", "0個オン"), listOf(14f)),
            arrayOf("zh-rCN", 240, 2f, "在 YouTube Music 中播放", CHINESE, listOf(12.75f)),
            arrayOf("zh-rTW", 240, 2f, "在 YouTube Music 中播放", CHINESE, listOf(12.75f))
        )
    }
}
