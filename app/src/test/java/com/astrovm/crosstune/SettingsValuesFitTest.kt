package com.astrovm.crosstune

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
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
 * The values at the end of Settings' rows in every language the app speaks, in a 200 dp and a 240 dp window at the largest font and at the
 * usual one: hyphenation is on for a value only where a word of it does not fit its room, or it has a hyphen of its own; where every word
 * fits, none is broken inside a word, nor given a hyphen of Android's own. Chinese is the one script allowed a break between two of its letters, and
 * only in a value already in the smallest size it is drawn in, which is the usual size at the usual font: 2 of the 64 cases (zh-rCN and zh-rTW at 240 dp at
 * font 1.0, "中播" / "放"), as there is no smaller size to give it and Android has no phrase rule for Chinese. Korean and Japanese have a phrase rule, and are not.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
open class SettingsValuesFitTest(private val language: String, private val window: Int, private val fontScale: Float) {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aValueIsHyphenatedOnlyWhereAWordDoesNotFitAndNoneIsBrokenInsideAWordWhereTheyAllDo() {
        RuntimeEnvironment.setQualifiers("$language-w${window}dp-h2400dp-xxhdpi")
        RuntimeEnvironment.setFontScale(fontScale)
        lateinit var measurer: TextMeasurer
        lateinit var usual: TextStyle
        composeRule.setContent {
            CrosstuneTheme {
                usual = MaterialTheme.typography.bodyMedium
                measurer = rememberTextMeasurer()
                SettingsScreen(UiState(), ScreenActions(), onBack = {})
            }
        }
        composeRule.waitForIdle()
        val values = composeRule.onAllNodes(hasTestTag(MENU_VALUE_TAG), useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { node ->
            mutableListOf<TextLayoutResult>().takeIf { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) == true }?.singleOrNull()
        }
        assertTrue("$language at $window dp draws no value", values.isNotEmpty())
        for (drawn in values) {
            val text = drawn.layoutInput.text.text
            val said = "$language at $window dp, font $fontScale: \"$text\" as ${(0 until drawn.lineCount).map { text.substring(drawn.getLineStart(it), drawn.getLineEnd(it, visibleEnd = true)) }}"
            val room = drawn.layoutInput.constraints.maxWidth
            val fits = text.replace("-", "- ").split(' ').all { measurer.measure(it, drawn.layoutInput.style).size.width <= room }
            assertEquals("$said, in a room of $room px, hyphenation", if ('-' in text || !fits) Hyphens.Auto else Hyphens.None, drawn.layoutInput.style.hyphens)
            // A Hangul, kana or Han value is sized by its line ends, not by its words (no space to cut it at): its line ends are checked wherever it is drawn.
            if (!isBrokenBetweenLetters(text) && !fits) continue
            for (line in 0 until drawn.lineCount - 1) {
                val end = drawn.getLineEnd(line, visibleEnd = true)
                // Chinese has Android break between its letters where the room runs out, and no phrase rule to hold a word together: the one break allowed, where the
                // value is in the smallest size it has already.
                val atTheSmallest = drawn.layoutInput.style.fontSize.value <= usual.fontSize.value / fontScale + 0.01f
                val betweenTheirLetters = atTheSmallest && isChinese(text) && end < text.length && Character.UnicodeScript.of(text[end - 1].code) == Character.UnicodeScript.HAN && Character.UnicodeScript.of(text[end].code) == Character.UnicodeScript.HAN
                assertTrue("$said breaks inside a word, at $end", endsAtWords(text, listOf(end)) || text.getOrNull(end - 1) == '-' || betweenTheirLetters)
                assertTrue("$said is hyphenated at $end", drawn.getLineRight(line) - drawn.getLineLeft(line) <= drawn.lettersWide(line) + 0.5f)
            }
            assertEquals("$said is cut short", 0, (0 until drawn.lineCount).count { drawn.isLineEllipsized(it) })
        }
    }

    /** Whether [text] has Han letters and no Hangul or kana: Chinese, as Japanese and Korean have kanji or hanja among theirs. */
    private fun isChinese(text: String) = text.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN } &&
        text.none { Character.UnicodeScript.of(it.code) in setOf(Character.UnicodeScript.HANGUL, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA) }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1} dp x{2}")
        fun cases(): List<Array<Any>> = APP_LANGUAGES.flatMap { language -> listOf(200, 240).flatMap { window -> listOf(2f, 1f).map { arrayOf<Any>(language, window, it) } } }
    }
}
