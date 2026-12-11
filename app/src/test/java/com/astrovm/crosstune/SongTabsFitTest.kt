package com.astrovm.crosstune

import android.app.Application
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/**
 * The tabs of the sheet about the song, in a narrow window at a big font, in a language with short words, one
 * with long ones and one with no spaces: each label whole on its line, never broken inside a word, and in
 * sight once its tab is.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SongTabsFitTest(private val language: String, private val widthDp: Int, private val fontScale: Float) {

    @get:Rule
    val composeRule = createComposeRule()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private val song = MusicMetadata("River Road", "The Walkers")
    private val state = UiState(lyricsFor = song, lyrics = "Walking down the river road", lyricLines = listOf(LyricLine(1_000, "Walking down the river road")))

    private fun string(id: Int) = app.getString(id)

    private fun tab(label: String) = composeRule.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

    private fun label(label: String) = composeRule.onNode(hasText(label) and hasAnyAncestor(isDialog()), useUnmergedTree = true)

    /** The sheet about the song, open from its info button at the top of the words. */
    private fun openSheet() {
        RuntimeEnvironment.setQualifiers("$language-w${widthDp}dp-h800dp")
        RuntimeEnvironment.setFontScale(fontScale)
        var font = 0f
        var width = 0
        composeRule.setContent {
            font = LocalDensity.current.fontScale
            width = LocalConfiguration.current.screenWidthDp
            CrosstuneTheme { LyricsScreen(state, ScreenActions()) }
        }
        assertEquals("font used by this case", fontScale, font, 0.01f)
        assertEquals("width used by this case", widthDp, width)
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_about_song))).performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun eachTabSaysItsWordsWholeAndInSight() {
        openSheet()
        val window = with(composeRule.density) { widthDp.dp.toPx() }
        for (tab in SongTab.entries) {
            val text = string(tab.label)
            tab(text).performScrollTo()
            composeRule.waitForIdle()
            val node = label(text)
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
            val layout = layouts.single()
            val lines = (0 until layout.lineCount).joinToString(" | ") { text.substring(layout.getLineStart(it), layout.getLineEnd(it)) }
            assertFalse("\"$text\" is cut short: $lines", (0 until layout.lineCount).any(layout::isLineEllipsized))
            for (line in 0 until layout.lineCount - 1) {
                val end = layout.getLineEnd(line)
                // A line ends at a space or right before one: anywhere else, it broke a word apart.
                val between = text[end - 1].isWhitespace() || text.getOrNull(end)?.isWhitespace() == true
                assertTrue("\"$text\" breaks inside a word, at ${widthDp}dp and font $fontScale: $lines", between)
            }
            // Its tab scrolled into view, the whole label is on the screen, none of it cut off by the row's edges.
            val shown = node.fetchSemanticsNode()
            val left = shown.positionInRoot.x
            val right = left + shown.size.width
            assertTrue("\"$text\" is at $left to $right px of a $window px window", left >= -0.5f && right <= window + 0.5f)
            val seen = shown.boundsInRoot
            assertTrue("\"$text\" shows $seen of $left to $right px", seen.left <= left + 0.5f && seen.right >= right - 0.5f)
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}dp x{2}")
        fun cases(): List<Array<Any>> = listOf("en", "de", "ja").flatMap { language ->
            listOf(200, 240, 320, 411).map { width -> arrayOf<Any>(language, width, 2f) }
        } + listOf(arrayOf<Any>("de-ldrtl", 200, 2f))
    }
}
