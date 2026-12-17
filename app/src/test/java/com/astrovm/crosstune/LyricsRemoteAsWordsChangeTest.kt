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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * Where a TV's remote is as the words change under it. Which line it's on is the one it's on where that line is now, and
 * none once it's left the words for the bar: a line it's on that the words leave behind hands it to the line being sung
 * (Issue #1524), so getting this wrong pulls the remote off a line still in sight, or off the bar. Sent back to a tool, it
 * lands on that tool as the bar is now, with the tools the words brought.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp")
class LyricsRemoteAsWordsChangeTest {
    @get:Rule val rule = createRemoteComposeRule()
    private var controller: ActivityController<ComponentActivity>? = null

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
    }

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private val screen = mutableStateOf(UiState())

    private val song = MusicMetadata("Night Song", "Band")

    private val longSong = (1..40).map { LyricLine(it * 4_000L, "Line %02d of the long song".format(it)) }

    /** Paused in its app at [atMs], so the tools stay. */
    private fun pausedAt(atMs: Long) = Following(PlaybackClock(atMs, SystemClock.elapsedRealtime(), playing = false), "Music", canSeek = true)

    private fun words(lines: List<LyricLine>): (UiState) -> UiState = { it.copy(lyrics = lines.joinToString("\n") { line -> line.text }, lyricLines = lines) }

    /** The screen with the song paused at [atMs], with its words, or [loading] them. */
    private fun show(atMs: Long, loading: Boolean = false) {
        val state = UiState(phone = Phone.TV, lyricsFor = song, following = pausedAt(atMs), visuals = true, microphone = MicAccess.ALLOWED)
        screen.value = if (loading) state.copy(isLoadingLyrics = true) else words(longSong)(state)
        val started = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller = started
        started.get().setContent {
            CompositionLocalProvider(LocalVisuals provides { _, _ -> }) {
                CrosstuneTheme {
                    WithOverlays(inside = true, rememberOverlays { false }, touch = false) { LyricsScreen(screen.value, ScreenActions()) }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun change(to: (UiState) -> UiState) {
        rule.runOnIdle { screen.value = to(screen.value) }
        rule.waitForIdle()
    }

    private fun focus(node: SemanticsNodeInteraction) {
        node.requestFocus()
        rule.waitForIdle()
    }

    private fun press(key: Key) {
        rule.onNode(isFocused()).performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    private fun line(text: String) = rule.onNode(hasTestTag(LYRIC_LINE_TAG) and hasText(text))

    private fun tool(description: Int) = rule.onNode(hasContentDescription(app.getString(description)) and hasClickAction())

    private fun remoteOn() = rule.onAllNodes(isFocused()).fetchSemanticsNodes().map {
        it.config.getOrNull(SemanticsProperties.ContentDescription) ?: it.config.getOrNull(SemanticsProperties.Text)
    }

    /** One node has the remote, and it's this one. */
    private fun assertOnlyFocused(node: SemanticsNodeInteraction) {
        assertEquals("The remote is on ${remoteOn()}", 1, rule.onAllNodes(isFocused()).fetchSemanticsNodes().size)
        assertTrue("The remote is on ${remoteOn()}", node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true)
    }

    @Test
    fun theRemoteMovedFromTheWordsToTheBarStaysThereAsTheLineItLeftScrollsAway() {
        show(atMs = 9_000)
        focus(line("Line 05 of the long song"))
        focus(line("Line 06 of the long song"))
        focus(tool(R.string.lyrics_learn))
        // Moved far on in the app: the line the remote left is long out of sight, but the remote is on the bar, not on it.
        change { it.copy(following = pausedAt(141_000)) }
        assertOnlyFocused(tool(R.string.lyrics_learn))
    }

    @Test
    fun aLineTheRemoteIsOnAfterAnIntroCameBeforeItStaysItsWhileStillInSight() {
        show(atMs = 9_000)
        line("Line 03 of the long song").assertExists()
        // Another copy of the words has an intro the first left out: every line is further down than it was, and drawn as it was.
        change(words((1..20).map { LyricLine(it * 100L, "Intro %02d".format(it)) } + longSong))
        focus(line("Line 03 of the long song"))
        // Moved on a line in the app: the line the remote is on is still in sight, where it is now, so it stays the remote's.
        change { it.copy(following = pausedAt(17_000)) }
        assertOnlyFocused(line("Line 03 of the long song"))
    }

    @Test
    fun doneOnTheTimingOfWordsThatCameAfterTheBarLeavesTheRemoteOnFixTheTiming() {
        // The bar is there before the words, without Fix the timing, which timed words bring.
        show(atMs = 9_000, loading = true)
        change { words(longSong)(it).copy(isLoadingLyrics = false) }
        focus(tool(R.string.lyrics_sync))
        press(Key.DirectionCenter)
        focus(tool(R.string.lyrics_sync_done))
        press(Key.DirectionCenter)
        assertOnlyFocused(tool(R.string.lyrics_sync))
    }
}
