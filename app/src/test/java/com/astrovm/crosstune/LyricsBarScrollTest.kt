package com.astrovm.crosstune

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The lyrics bar in a window too narrow for all its tools, at the largest font: it scrolls under a finger, a keyboard and a remote,
 * fades out at an end with tools past it, and keeps where it was scrolled to while it fades away and back, until the song changes
 * (Issue #1404).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w200dp-h800dp", fontScale = 2f)
class LyricsBarScrollTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val song = MusicMetadata("River Road", "The Walkers")

    private val lines = listOf(LyricLine(1_000, "Walking down the river road"), LyricLine(5_000, "Singing to the morning light"))

    private val calls = mutableListOf<String>()

    private val actions = ScreenActions(onPlayPause = { calls += "play or pause" }, onPlayResult = { calls += "play here" })

    /** Offline, with timed words a paused app's song follows: seven of the bar's slots. */
    private fun following(playing: Boolean = false, phone: Phone = Phone.OTHER) = UiState(
        lyricsFor = song,
        lyrics = lines.joinToString("\n") { it.text },
        lyricLines = lines,
        following = Following(PlaybackClock(1_700, SystemClock.elapsedRealtime(), playing = playing), "Spotify", canSeek = true),
        canFollowApps = true,
        offline = true,
        phone = phone
    )

    private fun string(id: Int, vararg args: Any): String = ApplicationProvider.getApplicationContext<Application>().getString(id, *args)

    private val followingTools get() = listOf(R.string.lyrics_learn, R.string.lyrics_study, R.string.visuals_show, R.string.floating_float, R.string.lyrics_sync).map { string(it) } +
        string(R.string.lyrics_following_app, "Spotify")

    private fun show(state: UiState, keys: Boolean = false) {
        composeRule.setContent {
            // A keyboard's or a remote's: Robolectric starts as a touch screen, where buttons take no focus.
            if (keys) {
                val input = LocalInputModeManager.current
                remember { input.requestInputMode(InputMode.Keyboard) }
            }
            CrosstuneTheme { LyricsScreen(state, actions) }
        }
        composeRule.waitForIdle()
    }

    private fun tool(name: String) = composeRule.onNode(hasContentDescription(name))

    private val bar get() = composeRule.onNodeWithTag(LYRICS_BAR_TAG)

    private fun ends(): BarEnds = bar.fetchSemanticsNode().config[BarEndsFaded]

    @Test
    @Config(qualifiers = "en-w240dp-h800dp", fontScale = 2f)
    fun at240DpTheEndWithToolsPastItFadesAndScrolledToTheEndTheStartDoes() {
        show(following())
        assertEquals(BarEnds(start = false, end = true), ends())
        tool(followingTools.last()).performScrollTo()
        assertEquals(BarEnds(start = true, end = false), ends())
        // Back at the start, past the offline mark too.
        swipe(toEnd = false)
        assertEquals(BarEnds(start = false, end = true), ends())
    }

    @Test
    @Config(qualifiers = "ar-w240dp-h800dp", fontScale = 2f)
    fun inArabicTooTheEndWithToolsPastItFades() {
        show(following())
        assertEquals(BarEnds(start = false, end = true), ends())
        tool(followingTools.last()).performScrollTo()
        assertEquals(BarEnds(start = true, end = false), ends())
        // Back at the start, past the offline mark too.
        swipe(toEnd = false)
        assertEquals(BarEnds(start = false, end = true), ends())
    }

    @Test
    @Config(qualifiers = "en-w360dp-h800dp", fontScale = 2f)
    fun whereEveryToolFitsNeitherEndFades() {
        show(following().copy(offline = false))
        assertEquals(BarEnds(start = false, end = false), ends())
    }

    @Test
    @Config(qualifiers = "en-w960dp-h540dp")
    fun onATvNeitherEndFades() {
        show(following(phone = Phone.TV))
        assertEquals(BarEnds(start = false, end = false), ends())
    }

    /**
     * A finger across the middle of the bar, clear of the screen's edge, where a swipe is Back, toward its end or its start as the
     * language reads, as many times as it takes to get there.
     */
    private fun swipe(toEnd: Boolean) {
        val leftward = toEnd == (bar.fetchSemanticsNode().layoutInfo.layoutDirection == LayoutDirection.Ltr)
        repeat(SWIPES) {
            bar.performTouchInput { if (leftward) swipeLeft(startX = width * 0.8f, endX = width * 0.2f) else swipeRight(startX = width * 0.2f, endX = width * 0.8f) }
            composeRule.waitForIdle()
        }
    }

    private companion object {
        /** Swipes across the bar, enough to reach its far end at 200 dp, where it's furthest. */
        const val SWIPES = 3

        /** Past the five seconds the tools stay and their fade. */
        const val TOOLS_AWAY_MS = 6_000L

        /** Past their fade back in. */
        const val TOOLS_BACK_MS = 600L
    }
}
