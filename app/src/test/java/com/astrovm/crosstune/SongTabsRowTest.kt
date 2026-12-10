package com.astrovm.crosstune

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The tabs of the sheet about the song where their words have room: on a common phone at the usual font they share
 * the row in thirds, starting with the sheet's words, over a line that keeps to the sheet's margins, as they did before
 * a word too wide for its third could widen its tab.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SongTabsRowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private val song = MusicMetadata("River Road", "The Walkers")

    private val state = UiState(lyricsFor = song, lyrics = "Walking down the river road", lyricLines = listOf(LyricLine(1_000, "Walking down the river road")))

    private fun string(id: Int) = app.getString(id)

    private fun tab(tab: SongTab) = composeRule.onNode(hasText(string(tab.label)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

    private fun openSheet() {
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state, ScreenActions()) } }
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_about_song))).performClick()
        composeRule.waitForIdle()
    }

    /** The tabs in whole pixels, each a third of the row rounded down, as fixed tabs are; and the row stays put. */
    private fun thirds(widthDp: Int) {
        openSheet()
        val tabs = SongTab.entries.map { tab(it).fetchSemanticsNode() }
        val start = with(composeRule.density) { 24.dp.roundToPx() }
        val third = (with(composeRule.density) { widthDp.dp.roundToPx() } - start * 2) / tabs.size
        for ((index, tab) in tabs.withIndex()) {
            assertEquals("tab $index's width", third, tab.size.width)
            assertEquals("where tab $index starts", (start + index * third).toFloat(), tab.positionInRoot.x, 0.5f)
        }
        // With every word in its third, there's nothing to scroll to: not even a pixel the thirds rounded up to.
        val scrolls = composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and hasAnyAncestor(isDialog()))
            .fetchSemanticsNodes().map { it.config[SemanticsProperties.HorizontalScrollAxisRange].maxValue() }
        assertTrue("the row scrolls by $scrolls px", scrolls.all { it == 0f })
    }

    @Test
    @Config(qualifiers = "w401dp-h891dp")
    fun aRowThatDoesntSplitInThirdsStaysPut() = thirds(401)

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun inEnglishTheTabsShareTheRowInThirds() = thirds(411)

    @Test
    @Config(qualifiers = "de-w411dp-h891dp")
    fun inGermanTheTabsShareTheRowInThirds() = thirds(411)

    @Test
    @Config(qualifiers = "ja-w411dp-h891dp")
    fun inJapaneseTheTabsShareTheRowInThirds() = thirds(411)

    /** Whether the tabs' row scrolls, any of it: there's a range to scroll along. */
    private fun scrolls() = composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and hasAnyAncestor(isDialog()))
        .fetchSemanticsNodes().isNotEmpty()

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun theTabsAreFixedJustWhileEachWordFitsItsThird() {
        var window by mutableIntStateOf(0)
        composeRule.setContent {
            CrosstuneTheme {
                // Until it's known how wide the words are, as wide as the screen.
                val width = if (window == 0) Modifier else Modifier.width(with(LocalDensity.current) { window.toDp() })
                Box(width) { WithOverlays(inside = true, rememberOverlays { false }, touch = true) { LyricsScreen(state, ScreenActions()) } }
            }
        }
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_about_song))).performClick()
        composeRule.waitForIdle()
        val words = SongTab.entries.map { composeRule.onNode(hasText(string(it.label)) and hasAnyAncestor(isDialog()), useUnmergedTree = true).fetchSemanticsNode().size.width }
        val margin = with(composeRule.density) { 24.dp.roundToPx() }
        val around = with(composeRule.density) { 16.dp.roundToPx() } * 2
        // The narrowest window where the widest word, with the room around it, is just a third of the row between the margins.
        window = (words.max() + around) * SongTab.entries.size + margin * 2
        composeRule.waitForIdle()
        assertFalse("at $window px, the row scrolls", scrolls())
        val third = words.max() + around
        SongTab.entries.forEachIndexed { index, shown -> assertEquals("tab $index's width at $window px", third, tab(shown).fetchSemanticsNode().size.width) }
        window -= 1
        composeRule.waitForIdle()
        assertTrue("at $window px, the row is fixed", scrolls())
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun aLineUnderTheTabsKeepsToTheMargins() {
        openSheet()
        val last = tab(SongTab.ARTIST).fetchSemanticsNode()
        val sheet = composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap()
        // The line is along the bottom of the row; the last tab, not shown, has no mark of its own over it.
        val line = (last.positionInRoot.y + last.size.height - 1).toInt()
        val end = (last.positionInRoot.x + last.size.width).toInt()
        val gap = with(composeRule.density) { 4.dp.roundToPx() }
        val under = sheet.getPixel(end - gap, line)
        val over = sheet.getPixel(end - gap, line - gap)
        val beside = sheet.getPixel(end + gap, line)
        assertNotEquals("a line runs under the tabs", over, under)
        assertEquals("the line stops at the sheet's margin", over, beside)
    }
}
