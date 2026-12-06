package com.astrovm.crosstune

import android.app.Application
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * Where a TV's remote is on the lyrics screen as what's on it changes by itself: the tools going and coming back (Issue #1483),
 * the words going back to loading and coming again (Issue #1484), the visuals turned off or on (Issue #1459), and the timing
 * card, which opens by itself once for words timed for another take (Issue #1485). The screen is the TV's, 960 x 540 dp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp")
class LyricsFocusOnTvTest {
    @get:Rule val rule = createRemoteComposeRule()
    private var controller: ActivityController<ComponentActivity>? = null

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
    }

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun string(id: Int, vararg args: Any): String = app.getString(id, *args)

    // What the screen shows, so a test can change it as the app does.
    private val screen = mutableStateOf(UiState())

    private fun change(to: (UiState) -> UiState) {
        rule.runOnIdle { screen.value = to(screen.value) }
        rule.waitForIdle()
    }

    private val song = MusicMetadata("Night Song", "Band")

    private val lines = listOf(
        LyricLine(0, "The first made up line"), LyricLine(4_000, "The second made up line"),
        LyricLine(8_000, "The third made up line"), LyricLine(12_000, "The fourth made up line"),
        LyricLine(16_000, "The fifth made up line"), LyricLine(20_000, "The sixth made up line")
    )

    private fun playing(playing: Boolean = true) = Following(PlaybackClock(5_000, SystemClock.elapsedRealtime(), playing = playing), "Music", canSeek = true)

    /** The words as they are once found, or [loading] as they are while they're looked for again. */
    private fun words(state: UiState, loading: Boolean = false) =
        if (loading) state.copy(lyrics = "", lyricLines = emptyList(), isLoadingLyrics = true)
        else state.copy(lyrics = lines.joinToString("\n") { it.text }, lyricLines = lines, isLoadingLyrics = false)

    private fun show(
        loading: Boolean = false, following: Following? = playing(), offer: ModelOffer? = null, visuals: Boolean = true, offTake: Boolean = false,
        more: (UiState) -> UiState = { it }
    ) {
        val state = more(
            words(
                UiState(
                    phone = Phone.TV, lyricsFor = song, following = following, visuals = visuals, microphone = MicAccess.ALLOWED,
                    singingModel = offer, lyricsOffTake = offTake
                ),
                loading
            )
        )
        val actions = ScreenActions(
            onVisualsChange = { on -> screen.value = screen.value.copy(visuals = on) },
            onFetchSingingModel = { screen.value = screen.value.copy(singingModel = ModelOffer.FETCHING) }
        )
        val started = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller = started
        screen.value = state
        started.get().setContent { CompositionLocalProvider(LocalVisuals provides { _, _ -> }) { CrosstuneTheme { LyricsScreen(screen.value, actions) } } }
        rule.waitForIdle()
    }

    private fun passes(ms: Long) {
        rule.mainClock.advanceTimeBy(ms)
        rule.waitForIdle()
    }

    /** The tools gone, five seconds after the last key, and faded out. */
    private fun toolsGo() {
        passes(5_000 + 400 + 100)
        assertFalse("The bar is still there", described(R.string.lyrics_learn))
    }

    private fun described(description: Int) = rule.onAllNodes(hasContentDescription(string(description))).fetchSemanticsNodes().isNotEmpty()

    private fun tool(description: Int) = rule.onNode(hasContentDescription(string(description)) and hasClickAction())

    private fun focused(): SemanticsNodeInteraction = rule.onNode(isFocused())

    private fun press(key: Key) {
        focused().performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    private fun focus(node: SemanticsNodeInteraction) {
        node.requestFocus()
        rule.waitForIdle()
    }

    private fun back() {
        rule.runOnIdle { checkNotNull(controller).get().onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    /** What the remote is on, by what it says. */
    private fun remoteOn() = rule.onAllNodes(isFocused()).fetchSemanticsNodes().map {
        it.config.getOrNull(SemanticsProperties.ContentDescription) ?: it.config.getOrNull(SemanticsProperties.Text)
    }

    /** One node has the remote, and it's this one. */
    private fun assertOnlyFocused(node: SemanticsNodeInteraction) {
        assertEquals("The remote is on ${remoteOn()}", 1, rule.onAllNodes(isFocused()).fetchSemanticsNodes().size)
        assertTrue("The remote is on ${remoteOn()}", node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true)
    }

    private fun assertOnALine() {
        assertEquals("The remote is on ${remoteOn()}, not a line of the words", 1, rule.onAllNodes(isFocused() and hasTestTag(LYRIC_LINE_TAG)).fetchSemanticsNodes().size)
    }

    private val download get() = rule.onNode(hasText(string(R.string.singing_model_download)) and hasClickAction())

    // Issue #1485: words timed for another take open the timing card by themselves, once for the song.

    private fun timingCard() = rule.onAllNodes(hasText(string(R.string.lyrics_sync_hint))).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theTimingCardOpensByItselfOnceForWordsTimedForAnotherTake() {
        show(following = playing(false), offTake = true)
        assertTrue("The timing card didn't open", timingCard())
        focus(tool(R.string.lyrics_sync_done))
        press(Key.DirectionCenter)
        assertFalse(timingCard())
        // Still timed for another take as the singing is heard and stops being heard: not offered again.
        change { it.copy(lyricsOffTake = false) }
        change { it.copy(lyricsOffTake = true) }
        assertFalse("The timing card opened again", timingCard())
    }

    @Test
    fun theSongsCoverArrivingDoesntOpenTheTimingCardAgain() {
        show(following = playing(false), offTake = true)
        assertTrue("The timing card didn't open", timingCard())
        focus(tool(R.string.lyrics_sync_done))
        press(Key.DirectionCenter)
        assertFalse(timingCard())
        // A song heard comes with no cover, which is found by its name after: it's the same song, which was offered it.
        change { it.copy(lyricsFor = song.copy(artworkUrl = "https://example.com/cover.jpg")) }
        change { it.copy(lyricsOffTake = false) }
        change { it.copy(lyricsOffTake = true) }
        assertFalse("The timing card opened again with no key pressed", timingCard())
    }

    @Test
    fun anotherSongTimedForAnotherTakeIsOfferedTheTimingCardToo() {
        show(following = playing(false), offTake = true)
        focus(tool(R.string.lyrics_sync_done))
        press(Key.DirectionCenter)
        change { it.copy(lyricsFor = MusicMetadata("Day Song", "Band"), lyricsOffTake = false) }
        change { it.copy(lyricsOffTake = true) }
        assertTrue("The next song's timing card didn't open", timingCard())
    }

    @Test
    fun theSongsCoverArrivingLeavesAMenuOpenWithTheRemoteInIt() {
        show(following = playing(false))
        focus(tool(R.string.visuals_options))
        press(Key.DirectionCenter)
        focus(rule.onAllNodes(hasText(string(R.string.visuals_drop)))[0])
        change { it.copy(lyricsFor = song.copy(artworkUrl = "https://example.com/cover.jpg")) }
        assertOnlyFocused(rule.onAllNodes(hasText(string(R.string.visuals_drop)))[0])
    }
}
