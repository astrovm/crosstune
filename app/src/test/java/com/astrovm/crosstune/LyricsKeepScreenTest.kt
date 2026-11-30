package com.astrovm.crosstune

import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.LayoutDirection
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/** The screen stays awake while lyrics follow a song that's playing, and sleeps again once they don't. */
@RunWith(RobolectricTestRunner::class)
class LyricsKeepScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val song = MusicMetadata("River Road", "The Walkers")

    private val lines = listOf(
        LyricLine(1_000, "Walking down the river road"),
        LyricLine(5_000, "Singing to the morning light")
    )

    private fun state(
        following: Following? = null,
        lyrics: String = lines.joinToString("\n") { it.text },
        lyricLines: List<LyricLine> = lines,
        saved: List<SavedLine> = emptyList()
    ) = UiState(
        lyricsFor = song,
        lyrics = lyrics,
        lyricLines = lyricLines,
        following = following,
        canFollowApps = true,
        savedLines = saved
    )

    /** A song being followed, by a music app unless [app] is left out, as when Crosstune heard it. */
    private fun following(playing: Boolean, app: String? = "Spotify") =
        Following(PlaybackClock(1_700, SystemClock.elapsedRealtime(), playing = playing), app, canSeek = app != null)

    private fun screenStaysOn(): Boolean {
        composeRule.waitForIdle()
        return composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
    }

    private fun show(state: UiState) {
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state, ScreenActions()) } }
    }

    @Test
    fun theScreenStaysOnWhileASongPlaysAndSleepsWhenItPauses() {
        var playing by mutableStateOf(true)
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state(following(playing)), ScreenActions()) } }
        assertTrue("screen slept while the song played", screenStaysOn())

        playing = false
        assertFalse("screen stayed on after the song paused", screenStaysOn())

        playing = true
        assertTrue("screen slept when the song played again", screenStaysOn())
    }

    @Test
    fun theScreenSleepsWhileAFollowedSongIsPaused() {
        show(state(following(playing = false)))
        assertFalse(screenStaysOn())
    }

    @Test
    fun aSongTimedForAnotherTakeOffersSyncOnceAndTheNextSongCanOfferItAgain() {
        val clock = following(playing = false)
        var shown by mutableStateOf(state(clock))
        composeRule.setContent { CrosstuneTheme { LyricsScreen(shown, ScreenActions()) } }
        val hint = composeRule.activity.getString(R.string.lyrics_sync_hint)
        val done = composeRule.activity.getString(R.string.lyrics_sync_done)
        val strip = composeRule.onNodeWithText(hint)
        strip.assertDoesNotExist()

        shown = shown.copy(lyricsOffTake = true)
        strip.assertExists()
        composeRule.onNodeWithContentDescription(done).performClick()
        strip.assertDoesNotExist()

        shown = shown.copy(lyricsOffTake = false)
        strip.assertDoesNotExist()
        shown = shown.copy(lyricsOffTake = true)
        strip.assertDoesNotExist()

        shown = shown.copy(lyricsFor = song.copy(title = "The Next Song"), lyricsOffTake = false)
        strip.assertDoesNotExist()
        shown = shown.copy(lyricsOffTake = true)
        strip.assertExists()
    }

    @Test
    fun theLyricsSwipeAndAccessibleSkipOnlyGoWhereThePlayerCanGoInRightToLeftLayout() {
        val shown = state().copy(canSkipNext = true, canSkipPrevious = false)
        val skips = mutableListOf<Boolean>()
        val actions = ScreenActions(onSkipSong = { skips += it })
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CrosstuneTheme { LyricsScreen(shown, actions) }
            }
        }
        val header = composeRule.onNodeWithTag(LYRICS_SONG_TAG)
        header.performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertTrue(skips.isEmpty())
        header.performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        assertEquals(listOf(true), skips)
        val next = header.fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        assertEquals(composeRule.activity.getString(R.string.lyrics_next_song), next.label)
        composeRule.runOnIdle { assertTrue(next.action()) }
        assertEquals(listOf(true, true), skips)
    }

    @Test
    fun aSongTimedForAnotherTakeOffersSyncOnceWhereItIsIsKnownNotJustOnceItsFollowed() {
        val unknown = following(playing = true).copy(timingKnown = false)
        var shown by mutableStateOf(state(unknown).copy(lyricsOffTake = true))
        composeRule.setContent { CrosstuneTheme { LyricsScreen(shown, ScreenActions()) } }
        val strip = composeRule.onNodeWithText(composeRule.activity.getString(R.string.lyrics_sync_hint))
        strip.assertDoesNotExist()
        shown = shown.copy(following = unknown.copy(timingKnown = true))
        strip.assertExists()
    }

    @Test
    fun theScreenSleepsWhenNothingIsFollowed() {
        show(state())
        assertFalse(screenStaysOn())
    }

    @Test
    fun theScreenStaysOnWhileWhatCrosstuneHeardIsPlaying() {
        show(state(following(playing = true, app = null)))
        assertTrue(screenStaysOn())
    }

    @Test
    fun theScreenStaysOnForWordsWithNoTimesWhileASongPlays() {
        show(state(following(playing = true), lyrics = "Walking down the river road", lyricLines = emptyList()))
        assertTrue(screenStaysOn())
    }

    @Test
    fun theScreenSleepsOnceTheWordsGoAway() {
        var shown by mutableStateOf(true)
        composeRule.setContent {
            if (shown) CrosstuneTheme { LyricsScreen(state(following(playing = true)), ScreenActions()) }
        }
        assertTrue(screenStaysOn())
        shown = false
        assertFalse("screen stayed on after the words closed", screenStaysOn())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theFollowedAppShowsItsIconOrAMusicNoteWhenAndroidHasNone() {
        val colored = "example.music.colored"
        val clear = "example.music.clear"
        val manager = shadowOf(composeRule.activity.packageManager)
        listOf(colored to android.graphics.Color.RED, clear to android.graphics.Color.TRANSPARENT).forEach { (app, color) ->
            manager.installPackage(installedApp(app, "Music"))
            manager.setApplicationIcon(app, ColorDrawable(color))
        }
        var app by mutableStateOf<String?>(colored)
        var playing by mutableStateOf(false)
        var hasSource by mutableStateOf(true)
        var microphone by mutableStateOf(MicAccess.ALLOWED)
        composeRule.setContent {
            val source = if (hasSource) following(playing, app = "Music").copy(appPackage = app) else null
            CrosstuneTheme { LyricsScreen(state(source).copy(microphone = microphone), ScreenActions(onPlayPause = { playing = !playing })) }
        }
        val button = composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.lyrics_following_app, "Music"))
        fun picture(): List<Color> {
            composeRule.waitForIdle()
            val pixels = button.captureToImage().toPixelMap()
            // The play badge is at the bottom right, away from the app picture or note in the middle.
            return (pixels.height / 4 until pixels.height / 2).flatMap { y ->
                (pixels.width / 3 until pixels.width * 2 / 3).map { x -> pixels[x, y] }
            }
        }
        assertTrue("The music app's red icon is visible", Color.Red in picture())
        composeRule.runOnIdle { app = clear }
        val blank = picture()
        assertFalse(Color.Red in blank)
        composeRule.runOnIdle { app = "example.music.not.installed" }
        val note = picture()
        assertFalse(Color.Red in note)
        assertTrue("A note fills in for the missing icon", note != blank)
        composeRule.runOnIdle { app = null }
        assertEquals(note, picture())

        fun badgeHasInkInTheMiddle(): Boolean {
            val pixels = button.captureToImage().toPixelMap()
            val x = pixels.width / 2 + pixels.height * 3 / 16
            return pixels[x, pixels.height * 2 / 3].luminance() > 0.75f
        }
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.lyrics_play)).assertExists()
        assertTrue("Play draws a triangle through its center", badgeHasInkInTheMiddle())
        button.performClick()
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.lyrics_pause)).assertExists()
        assertFalse("Pause has a gap between its two bars", badgeHasInkInTheMiddle())
        composeRule.runOnIdle { hasSource = false }
        button.assertDoesNotExist()
        val listen = composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.lyrics_listen_along))
        fun microphoneHasASlash(): Boolean {
            val pixels = listen.captureToImage().toPixelMap()
            val x = pixels.width * 13 / 20
            val nearSlash = pixels[x, pixels.height * 13 / 20].luminance()
            val awayFromSlash = pixels[x, pixels.height * 7 / 20].luminance()
            return awayFromSlash - nearSlash > 0.1f
        }
        assertFalse("An allowed microphone has no slash", microphoneHasASlash())
        composeRule.runOnIdle { microphone = MicAccess.DENIED }
        assertTrue("The icon shows that the microphone is not allowed", microphoneHasASlash())
    }
}
