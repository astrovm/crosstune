package com.astrovm.crosstune

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The lyrics header keeps its cover only where the title, as it's laid out beside it, shows at least its first letter: a short
 * title that fits whole keeps it in the narrowest window, and a title whose first letter is wide gives it up in a wider one
 * (Issue #1404).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HeaderCoverTest {

    @get:Rule
    val composeRule = createComposeRule()

    /** Where [title] starts in the song's place, from its start as the language reads: 66 dp in, past the cover, or 4 dp with none. */
    private fun titleStart(title: String, rtl: Boolean = false): Float {
        composeRule.setContent { CrosstuneTheme { LyricsScreen(UiState(lyricsFor = MusicMetadata(title, "A singer with a long name, longer than the room")), ScreenActions()) } }
        composeRule.waitForIdle()
        val node = composeRule.onNode(hasText(title), useUnmergedTree = true)
        assertShowsItsStart(node, title)
        val shown = node.getUnclippedBoundsInRoot()
        val song = composeRule.onNodeWithTag(LYRICS_SONG_TAG).getUnclippedBoundsInRoot()
        return (if (rtl) song.right - shown.right else shown.left - song.left).value
    }

    @Test
    @Config(qualifiers = "en-w200dp-h800dp", fontScale = 2f)
    fun aOneLetterTitleKeepsTheCoverInA200DpWindow() {
        assertEquals(66f, titleStart("I"), 0.5f)
    }

    @Test
    @Config(qualifiers = "en-w200dp-h800dp", fontScale = 2f)
    fun aLongTitleTakesTheCoversRoomInA200DpWindow() {
        assertEquals(4f, titleStart("Instrumental"), 0.5f)
    }

    /** ﷽ is about two letters wide on its own, so beside the cover at 240 dp it would leave only "…". */
    @Test
    @Config(qualifiers = "en-w240dp-h800dp", fontScale = 2f)
    fun aTitleWithAWideFirstLetterTakesTheCoversRoomInA240DpWindow() {
        assertEquals(4f, titleStart("\uFDFD أغنية طويلة من التراث"), 0.5f)
    }

    @Test
    @Config(qualifiers = "ar-w240dp-h800dp", fontScale = 2f)
    fun soItDoesInArabicToo() {
        assertEquals(4f, titleStart("\uFDFD أغنية طويلة من التراث", rtl = true), 0.5f)
    }

    @Test
    @Config(qualifiers = "en-w240dp-h800dp", fontScale = 2f)
    fun aLongTitleWithNarrowLettersKeepsTheCoverInA240DpWindow() {
        assertEquals(66f, titleStart("Instrumental"), 0.5f)
    }
}
