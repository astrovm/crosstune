package com.astrovm.crosstune

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** A title that is one emoji: too wide beside the cover at 200 dp, so it takes the cover's room and shows whole. */
    @Test
    @Config(qualifiers = "en-w200dp-h800dp", fontScale = 2f)
    fun aTitleThatIsOneEmojiShowsWhole() {
        assertEquals(4f, titleStart("\uD83C\uDFB5"), 0.5f)
        assertFalse(composeRule.onNode(hasText("\uD83C\uDFB5"), useUnmergedTree = true).laidOutText().isLineEllipsized(0))
    }

    /**
     * A title that starts with a combining mark, which has no letter of its own to sit on: the mark alone before "…" is nothing to
     * read, so at 200 dp the title takes the cover's room and shows its start (Issue #1491).
     */
    @Test
    @Config(qualifiers = "en-w200dp-h800dp", fontScale = 2f)
    fun aTitleThatStartsWithACombiningMarkTakesTheCoversRoom() {
        assertEquals(4f, titleStart("\u0301Instrumental"), 0.5f)
    }

    /** A letter with its mark is a start like any letter: "é", written as "e" and a combining accent, keeps the cover at 200 dp. */
    @Test
    @Config(qualifiers = "en-w200dp-h800dp", fontScale = 2f)
    fun aLetterWithItsCombiningMarkKeepsTheCover() {
        assertEquals(66f, titleStart("e\u0301"), 0.5f)
    }

    /**
     * The font growing under the header, with nothing above it composed again, lays the title out anew: "W…" fits beside the cover
     * in 100 dp at font 1.0, and at font 2.0 only "…" would, so the cover goes.
     */
    @Test
    fun aBiggerFontUnderTheHeaderLaysTheTitleOutAgain() {
        var scale by mutableFloatStateOf(1f)
        val title = "WWWWWWWW"
        val header: @Composable () -> Unit = { Box(Modifier.width(100.dp).testTag("song")) { HeaderSong(MusicMetadata(title, "A singer")) { null } } }
        composeRule.setContent { CrosstuneTheme { Scaled(scale, header) } }
        assertEquals(66f, startIn("song", title), 0.5f)
        scale = 2f
        composeRule.waitForIdle()
        assertEquals(4f, startIn("song", title), 0.5f)
    }

    private fun startIn(tag: String, title: String): Float =
        (composeRule.onNode(hasText(title), useUnmergedTree = true).getUnclippedBoundsInRoot().left - composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot().left).value
}

/** [content] at [scale] times the font, in a provider of its own, so only what reads the density inside it is composed again. */
@Composable
private fun Scaled(scale: Float, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale), content = content)
}
