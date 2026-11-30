package com.astrovm.crosstune

import android.icu.text.BreakIterator
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/**
 * The values at the end of Settings' rows in every language the app speaks, in a 200 dp and a 240 dp window at the largest font: where
 * one is drawn above the smallest size, none is broken inside a word, nor given a hyphen of Android's own.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsValuesFitTest(private val language: String, private val window: Int) {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun noValueAboveTheSmallestSizeIsBrokenInsideAWord() {
        RuntimeEnvironment.setQualifiers("$language-w${window}dp-h2400dp-xxhdpi")
        RuntimeEnvironment.setFontScale(2f)
        lateinit var body: TextStyle
        var fontScale = 0f
        composeRule.setContent {
            CrosstuneTheme {
                body = MaterialTheme.typography.bodyMedium
                fontScale = LocalDensity.current.fontScale
                SettingsScreen(UiState(), ScreenActions(), onBack = {})
            }
        }
        composeRule.waitForIdle()
        val smallest = smallestSize(body, fontScale)
        val values = composeRule.onAllNodes(hasTestTag(MENU_VALUE_TAG), useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { node ->
            mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.singleOrNull()
        }.filter { it.layoutInput.style.fontSize != smallest }
        assertTrue("$language at $window dp draws no value above the smallest size", values.isNotEmpty())
        for (drawn in values) {
            val text = drawn.layoutInput.text.text
            val said = "$language at $window dp: \"$text\" as ${(0 until drawn.lineCount).map { text.substring(drawn.getLineStart(it), drawn.getLineEnd(it, visibleEnd = true)) }}"
            val words = BreakIterator.getWordInstance(Locale.ROOT).apply { setText(text) }
            for (line in 0 until drawn.lineCount - 1) {
                val end = drawn.getLineEnd(line, visibleEnd = true)
                // Chinese, Japanese and Korean have Android break between their letters (4 cases at these widths: ko at 200 and 240 dp, zh-rCN and zh-rTW at 240 dp: "켜" / "짐", "播" / "放"):
                // it is how those scripts are broken and no hyphen is drawn, so it is held to the second assertion only, and listed in REPORT.md.
                val betweenTheirLetters = end < text.length && isWrittenInLetters(text[end - 1]) && isWrittenInLetters(text[end])
                assertTrue("$said breaks inside a word, at $end", words.isBoundary(end) || text.getOrNull(end - 1) == '-' || betweenTheirLetters)
                assertTrue("$said is hyphenated at $end", drawn.getLineRight(line) - drawn.getLineLeft(line) <= drawn.lettersWide(line) + 0.5f)
            }
            assertEquals("$said is cut short", 0, (0 until drawn.lineCount).count { drawn.isLineEllipsized(it) })
        }
    }

    private fun isWrittenInLetters(letter: Char) = Character.UnicodeScript.of(letter.code) in setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HANGUL, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1} dp")
        fun cases(): List<Array<Any>> = APP_LANGUAGES.flatMap { language -> listOf(200, 240).map { arrayOf<Any>(language, it) } }
    }
}
