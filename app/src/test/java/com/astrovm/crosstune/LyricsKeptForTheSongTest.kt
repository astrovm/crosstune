package com.astrovm.crosstune

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What's open on the lyrics screen is kept until it's another song. A song heard comes with no cover, which is found by its
 * name after: the same song, so the line open to study and where the words were scrolled to stay (Issue #1490). Another
 * recording of the same title and artist is another song.
 */
@RunWith(RobolectricTestRunner::class)
class LyricsKeptForTheSongTest {

    @get:Rule
    val compose = createComposeRule()

    private val song = MusicMetadata("Night Song", "Band", recordingId = "night-song-album")
    private val cover = "https://example.com/cover.jpg"
    private val lines = (1..40).map { LyricLine(it * 4_000L, "Made up line $it") }
    private var state by mutableStateOf(UiState())

    /** The words, timed and followed while the song is paused, so nothing moves them by itself. */
    private fun open() {
        state = UiState(
            lyricsFor = song, lyrics = lines.joinToString("\n") { it.text }, lyricLines = lines,
            following = Following(PlaybackClock(4_500, SystemClock.elapsedRealtime(), playing = false), "Music", canSeek = true), canFollowApps = true
        )
        compose.setContent { CrosstuneTheme { LyricsScreen(state, ScreenActions()) } }
        compose.waitForIdle()
    }

    /** How far down the words are scrolled. */
    private fun scrolled(): Float = compose.onNode(hasScrollToIndexAction()).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    /** The words scrolled down to [line], and that line open to study, as a long press opens it. */
    private fun studyDownTheWords(line: Int) {
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(line - 1)
        compose.waitForIdle()
        compose.onNodeWithText("Made up line $line").performTouchInput { longClick() }
        compose.waitForIdle()
    }

    private fun studying(line: Int) = compose.onAllNodes(hasTestTag(STUDY_LINE_TAG) and hasText("Made up line $line")).fetchSemanticsNodes().isNotEmpty()

    private fun arrives(next: MusicMetadata) {
        state = state.copy(lyricsFor = next)
        compose.waitForIdle()
    }

    // The cover the words show with: the song's own, or the one found for it by its title and artist.

    private fun coversLoaded(shown: MusicMetadata, found: MusicMetadata): List<String> {
        val loaded = mutableListOf<String>()
        state = UiState(lyricsFor = shown, result = found, lyrics = lines.joinToString("\n") { it.text })
        compose.setContent {
            CrosstuneTheme {
                LyricsScreen(
                    state,
                    ScreenActions(loadArtwork = {
                        loaded += it
                        null
                    })
                )
            }
        }
        compose.waitForIdle()
        return loaded
    }

    @Test
    fun aSongWithNoCoverShowsTheOneFoundForIt() {
        assertTrue(cover in coversLoaded(song, song.copy(artworkUrl = cover)))
    }

    @Test
    fun aSongWithACoverShowsItsOwn() {
        val own = "https://example.com/own.jpg"
        val loaded = coversLoaded(song.copy(artworkUrl = own), song.copy(artworkUrl = cover))
        assertTrue(own in loaded)
        assertFalse("The cover found for the result showed instead of the song's own", cover in loaded)
    }

    @Test
    fun aCoverFoundForAnotherTitleIsntShown() {
        assertFalse(cover in coversLoaded(song, MusicMetadata("Day Song", "Band", artworkUrl = cover)))
    }

    @Test
    fun aCoverFoundForAnotherArtistIsntShown() {
        assertFalse(cover in coversLoaded(song, MusicMetadata("Night Song", "Other Band", artworkUrl = cover)))
    }

    @Test
    fun theSongsCoverArrivingKeepsTheLineOpenToStudyAndWhereTheWordsWereScrolledTo() {
        open()
        studyDownTheWords(30)
        val down = scrolled()
        assertTrue("The words didn't scroll", down > 0f)
        assertTrue("The line didn't open to study", studying(30))
        arrives(song.copy(artworkUrl = cover))
        assertEquals("The words moved as the cover arrived", down, scrolled(), 1f)
        assertTrue("The line open to study closed as the cover arrived", studying(30))
    }

    @Test
    fun anotherRecordingWithTheSameTitleAndArtistClosesTheLineOpenToStudy() {
        open()
        studyDownTheWords(30)
        assertTrue("The line didn't open to study", studying(30))
        arrives(song.copy(artworkUrl = cover, recordingId = "night-song-live"))
        assertFalse("The line open to study stayed for another recording", studying(30))
    }
}
