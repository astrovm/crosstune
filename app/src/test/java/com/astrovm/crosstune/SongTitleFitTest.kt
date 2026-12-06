package com.astrovm.crosstune

import android.app.Application
import android.icu.text.BreakIterator
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The song's title at the top of the sheet about it, in a narrow window at a big font: its lines break only where a
 * line may, between words, and a word too wide for a line on its own is made smaller rather than broken. Where it
 * fits, it's as big as ever.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SongTitleFitTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private lateinit var measurer: TextMeasurer
    private lateinit var style: TextStyle

    /** The title as it's laid out in the sheet about a song named [title]. */
    private fun title(title: String): TextLayoutResult = laidOut(UiState(lyricsFor = MusicMetadata(title, "The Walkers")), title)

    /** [text] as it's laid out in the sheet about the song in [shown], over its words. */
    private fun laidOut(shown: UiState, text: String): TextLayoutResult {
        val state = shown.copy(lyrics = "Walking down the river road", lyricLines = listOf(LyricLine(1_000, "Walking down the river road")))
        composeRule.setContent {
            CrosstuneTheme {
                measurer = rememberTextMeasurer()
                style = MaterialTheme.typography.titleLarge
                LyricsScreen(state, ScreenActions())
            }
        }
        composeRule.onNode(hasContentDescription(app.getString(R.string.lyrics_about_song))).performClick()
        composeRule.waitForIdle()
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNode(hasText(text) and hasAnyAncestor(isDialog()), useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    /** A song named in kanji, with how they read, and then a Latin word, and the name in Latin letters. */
    private val tokyo = LineReading(listOf(Ruby("東京", "とうきょう"), Ruby(" Riverbend")), "とうきょう Riverbend", "Toukyou Riverbend")

    /** [layout] is whole, breaking only where a line may. */
    private fun assertWholeWords(layout: TextLayoutResult) {
        assertTrue("${lines(layout)} breaks inside a word", breaksWhereLinesMay(layout))
        assertWhole(layout)
    }

    private fun lines(layout: TextLayoutResult) = (0 until layout.lineCount).map { layout.layoutInput.text.text.substring(layout.getLineStart(it), layout.getLineEnd(it)) }

    /** Whether each line but the last ends where a line may: between words, or between the characters of a language without spaces. */
    private fun breaksWhereLinesMay(layout: TextLayoutResult): Boolean {
        val breaks = BreakIterator.getLineInstance().apply { setText(layout.layoutInput.text.text) }
        return (0 until layout.lineCount - 1).all { breaks.isBoundary(layout.getLineEnd(it)) }
    }

    /**
     * Whether [layout] is drawn at [size]: its first character as wide as it is laid out at that size. The size the layout says it was
     * given is the one set, not the one it's made.
     */
    private fun drawnAt(layout: TextLayoutResult, size: TextUnit): Boolean {
        val at = measurer.measure(layout.layoutInput.text, style.copy(fontSize = size), constraints = layout.layoutInput.constraints)
        return at.getBoundingBox(0) == layout.getBoundingBox(0) && lines(at) == lines(layout)
    }

    /** The title shown whole: none of it cut short or cut off. */
    private fun assertWhole(layout: TextLayoutResult) {
        assertFalse("${lines(layout)} is cut short", (0 until layout.lineCount).any(layout::isLineEllipsized))
        assertFalse("${lines(layout)} is cut off", layout.hasVisualOverflow)
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun aTitleBreaksOnlyBetweenWords() {
        val layout = title("Riverbend Lullaby")
        assertTrue("${lines(layout)} breaks inside a word", breaksWhereLinesMay(layout))
        assertFalse("${lines(layout)} is as big as it's set", drawnAt(layout, style.fontSize))
        assertWhole(layout)
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun aWordTooWideAtTheSmallestSizeWrapsWhole() {
        val layout = title("Supercalifragilisticexpialidocious")
        assertTrue("${lines(layout)} is made the smallest", drawnAt(layout, 8.sp))
        assertTrue("${lines(layout)} wraps", layout.lineCount > 1)
        assertWhole(layout)
    }

    @Test
    @Config(qualifiers = "ja-w200dp-h800dp", fontScale = 2f)
    fun aTitleWithoutSpacesBreaksBetweenItsCharactersAtItsSize() {
        val layout = title("川の道を歩いていく夜")
        assertTrue("${lines(layout)} wraps", layout.lineCount > 1)
        assertTrue("${lines(layout)} is as big as it's set", drawnAt(layout, style.fontSize))
        assertWhole(layout)
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun aTitleWithReadingsOverItsKanjiBreaksOnlyBetweenWords() {
        val name = "東京 Riverbend"
        val shown = UiState(lyricsFor = MusicMetadata(name, "The Walkers"), learning = Learning(readings = true, names = listOf(tokyo)))
        val layout = laidOut(shown, name)
        // Drawn with its readings over it.
        composeRule.onNode(SemanticsMatcher.expectValue(ReadingsShown, listOf("とうきょう")) and hasAnyAncestor(isDialog()), useUnmergedTree = true).assertExists()
        assertWholeWords(layout)
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun aTitleInLatinLettersBreaksOnlyBetweenWords() {
        val shown = UiState(lyricsFor = MusicMetadata("東京 Riverbend", "The Walkers"), learning = Learning(romanized = true, names = listOf(tokyo)))
        assertWholeWords(laidOut(shown, "Toukyou Riverbend"))
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun whatATitleMeansBreaksOnlyBetweenWords() {
        val shown = UiState(lyricsFor = MusicMetadata("Río", "The Walkers"), learning = Learning(translation = true, titleMeaning = "Der Flussweg"))
        assertWholeWords(laidOut(shown, "Der Flussweg"))
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun aTitleThatFitsIsAsBigAsEver() {
        val layout = title("River Road")
        assertTrue("${lines(layout)} is as big as it's set", drawnAt(layout, style.fontSize))
    }
}
