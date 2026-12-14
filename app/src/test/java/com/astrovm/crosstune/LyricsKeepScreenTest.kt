package com.astrovm.crosstune

import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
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
import org.robolectric.annotation.Config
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
    fun theLastTimedLineCanScrollClearOfThePlayerAndItsTools() {
        val verses = List(42) { LyricLine(it * 4_000L, "Line $it") }
        show(state(following(playing = false), verses.joinToString("\n") { it.text }, verses))
        val list = composeRule.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(verses.lastIndex)
        val last = composeRule.onNode(hasTestTag(LYRIC_LINE_TAG) and hasText(verses.last().text))
        val room = list.getBoundsInRoot().bottom - last.getBoundsInRoot().bottom
        assertEquals("Room below the last timed line in dp", 160f, room.value, 1f)
    }

    @Test
    @Config(qualifiers = "w600dp-h800dp")
    fun aShortTimingHintIsCenteredBesideDone() {
        show(state(following(playing = false)))
        val screen = composeRule.activity
        composeRule.onNodeWithContentDescription(screen.getString(R.string.lyrics_sync)).performClick()
        val hint = composeRule.onNodeWithText(screen.getString(R.string.lyrics_sync_hint)).getUnclippedBoundsInRoot()
        val done = composeRule.onNodeWithContentDescription(screen.getString(R.string.lyrics_sync_done)).getUnclippedBoundsInRoot()
        assertTrue("Expected $hint beside $done", hint.right <= done.left)
        assertEquals("Center of the timing hint beside Done", (done.top + done.bottom).value / 2, (hint.top + hint.bottom).value / 2, 1f)
    }

    @Test
    fun aTimingOfferWaitsForTheLinesToHaveTimes() {
        val player = following(playing = false)
        var shown by mutableStateOf(state(player, lyricLines = emptyList()).copy(lyricsOffTake = true))
        composeRule.setContent { CrosstuneTheme { LyricsScreen(shown, ScreenActions()) } }
        val hint = composeRule.onNodeWithText(composeRule.activity.getString(R.string.lyrics_sync_hint))
        hint.assertDoesNotExist()
        shown = shown.copy(lyricLines = lines)
        hint.assertExists()
    }

    @Test
    fun anOfferForTheRecordingGoesAwayWhenTheWordsAreTimedByEar() {
        val player = following(playing = false)
        var shown by mutableStateOf(state(player).copy(lyricsOffTake = true))
        composeRule.setContent { CrosstuneTheme { LyricsScreen(shown, ScreenActions()) } }
        val hint = composeRule.onNodeWithText(composeRule.activity.getString(R.string.lyrics_sync_hint))
        hint.assertExists()
        shown = shown.copy(lyricsTimedByEar = true, lyricsOffTake = false)
        hint.assertDoesNotExist()
    }

    @Test
    fun thePositionArrivingAfterTheTitleOffersTimingOnceForThatSong() {
        val player = following(playing = false)
        val waiting = player.copy(timingKnown = false, loading = true)
        var shown by mutableStateOf(state(waiting).copy(lyricsOffTake = true))
        composeRule.setContent { CrosstuneTheme { LyricsScreen(shown, ScreenActions()) } }
        val reason = composeRule.onNodeWithText(composeRule.activity.getString(R.string.lyrics_sync_reason))
        reason.assertDoesNotExist()
        shown = shown.copy(following = player)
        reason.assertExists()
        shown = shown.copy(following = waiting)
        reason.assertDoesNotExist()
        shown = shown.copy(following = player)
        reason.assertExists()
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.lyrics_sync_done)).performClick()
        shown = shown.copy(following = waiting)
        reason.assertDoesNotExist()
        shown = shown.copy(following = player)
        reason.assertDoesNotExist()
    }

    @Test
    fun liningUpAVideoOffersTimingOnlyAfterTheWordsAreStillOff() {
        val video = following(playing = false).copy(video = true)
        var shown by mutableStateOf(state(video.copy(timingKnown = false)).copy(lyricsOffTake = true))
        composeRule.setContent { CrosstuneTheme { LyricsScreen(shown, ScreenActions()) } }
        val reason = composeRule.onNodeWithText(composeRule.activity.getString(R.string.lyrics_sync_reason))
        reason.assertDoesNotExist()
        shown = shown.copy(following = video)
        reason.assertDoesNotExist()
        shown = shown.copy(lyricsOffTake = false)
        reason.assertDoesNotExist()
        shown = shown.copy(lyricsOffTake = true)
        reason.assertExists()
        shown = shown.copy(following = video.copy(ad = true))
        reason.assertDoesNotExist()
        shown = shown.copy(lyricsFor = MusicMetadata("Another Way", "The Walkers"))
        reason.assertDoesNotExist()
        shown = shown.copy(following = video)
        reason.assertExists()
    }

    @Test
    fun aTimingOfferWaitsForTheSongAfterAMarkedAd() {
        val player = following(playing = false)
        var shown by mutableStateOf(state(player.copy(ad = true)).copy(lyricsOffTake = true))
        composeRule.setContent { CrosstuneTheme { LyricsScreen(shown, ScreenActions()) } }
        val strip = composeRule.onNodeWithText(composeRule.activity.getString(R.string.lyrics_sync_hint))
        strip.assertDoesNotExist()
        shown = shown.copy(following = player)
        strip.assertExists()
        shown = shown.copy(following = player.copy(ad = true))
        strip.assertDoesNotExist()
        shown = shown.copy(following = player)
        strip.assertExists()
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.lyrics_sync_done)).performClick()
        shown = shown.copy(lyricsFor = song.copy(artworkUrl = "https://example.com/cover.jpg"))
        strip.assertDoesNotExist()
    }

    @Test
    fun findingADifferentLengthWhileFixingTimingByHandKeepsTheManualInstructions() {
        val player = following(playing = false)
        var shown by mutableStateOf(state(player))
        composeRule.setContent { CrosstuneTheme { LyricsScreen(shown, ScreenActions()) } }
        val sync = composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.lyrics_sync))
        val hint = composeRule.onNodeWithText(composeRule.activity.getString(R.string.lyrics_sync_hint))
        sync.performClick()
        hint.assertExists()
        shown = shown.copy(lyricsOffTake = true)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.lyrics_sync_reason)).assertDoesNotExist()
        shown = shown.copy(following = null)
        hint.assertDoesNotExist()
        shown = shown.copy(following = player)
        hint.assertExists()
        sync.performClick()
        hint.assertDoesNotExist()
    }

    @Test
    fun onlyAnAutomaticTimingOfferExplainsTheDifferentRecording() {
        show(state(following(playing = false)).copy(lyricsOffTake = true))
        val reason = composeRule.onNodeWithText(composeRule.activity.getString(R.string.lyrics_sync_reason))
        reason.assertExists()
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.lyrics_sync_done)).performClick()
        reason.assertDoesNotExist()
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.lyrics_sync)).performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.lyrics_sync_hint)).assertExists()
        reason.assertDoesNotExist()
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
    fun theSongGivesALittleTowardASongThePlayerCantReachAndGoesOutAllTheWayTowardOneItCan() {
        var shown by mutableStateOf(state().copy(canSkipNext = false, canSkipPrevious = true))
        val skips = mutableListOf<Boolean>()
        composeRule.setContent { CrosstuneTheme { LyricsScreen(shown, ScreenActions(onSkipSong = { skips += it })) } }
        val header = composeRule.onNodeWithTag(LYRICS_SONG_TAG)
        fun left(title: String) = composeRule.onNodeWithText(title, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.x
        val place = left("River Road")
        val width = header.fetchSemanticsNode().size.width
        // Toward the next song, which the player can't go to, it follows a quarter of the way the finger goes.
        header.performTouchInput {
            down(center)
            moveBy(Offset(-viewConfiguration.touchSlop - 80f, 0f))
        }
        composeRule.mainClock.autoAdvance = false
        assertEquals(place - 20f, left("River Road"), 1f)
        header.performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(1_000)
        assertEquals(place, left("River Road"), 1f)
        assertTrue(skips.isEmpty())
        // Back, which it can go to, the song goes out all the way, and the one skipped to comes in where it was.
        header.performTouchInput {
            down(center)
            moveBy(Offset(viewConfiguration.touchSlop + width / 2f, 0f))
            up()
        }
        composeRule.mainClock.advanceTimeBy(300)
        assertEquals(listOf(false), skips)
        assertEquals(place + width, left("River Road"), 1f)
        shown = shown.copy(lyricsFor = MusicMetadata("Other", "Band"))
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(1_000)
        assertEquals(place, left("Other"), 1f)
        composeRule.mainClock.autoAdvance = true
        // A screen reader offers going back alone, and it's taken.
        val previous = header.fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        assertEquals(composeRule.activity.getString(R.string.lyrics_previous_song), previous.label)
        composeRule.runOnIdle { assertTrue(previous.action()) }
        assertEquals(listOf(false, false), skips)
    }

    @Test
    fun aSwipeBackToWhereItStartedOrOfJustAQuarterOfTheWidthSkipsNothing() {
        val skips = mutableListOf<Boolean>()
        composeRule.setContent {
            CrosstuneTheme { LyricsScreen(state().copy(canSkipNext = true, canSkipPrevious = false), ScreenActions(onSkipSong = { skips += it })) }
        }
        val header = composeRule.onNodeWithTag(LYRICS_SONG_TAG)
        fun left() = composeRule.onNodeWithText("River Road", useUnmergedTree = true).fetchSemanticsNode().positionInRoot.x
        val place = left()
        val width = header.fetchSemanticsNode().size.width
        composeRule.mainClock.autoAdvance = false
        // Toward the next song it follows the finger; back to where it started, it's no way to go, so it gives a quarter.
        header.performTouchInput {
            down(center)
            moveBy(Offset(-viewConfiguration.touchSlop - 40f, 0f))
            moveBy(Offset(40f, 0f))
        }
        assertEquals(place - 30f, left(), 0.5f)
        header.performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(1_000)
        assertEquals(place, left(), 0.5f)
        // Just a quarter of the way across is not yet far enough to skip.
        header.performTouchInput {
            down(center)
            moveBy(Offset(-viewConfiguration.touchSlop - width / 4f, 0f))
            up()
        }
        composeRule.mainClock.advanceTimeBy(1_000)
        assertTrue(skips.isEmpty())
        assertEquals(place, left(), 0.5f)
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun theWordsStopWatchingForAScreenReaderOnceTheyGo() {
        val manager = composeRule.activity.getSystemService(AccessibilityManager::class.java)
        val listeners = AccessibilityManager::class.java.getDeclaredField("mTouchExplorationStateChangeListeners").apply { isAccessible = true }
        fun watching() = (listeners.get(manager) as Map<*, *>).size
        var shown by mutableStateOf(false)
        composeRule.setContent { if (shown) CrosstuneTheme { LyricsScreen(state(), ScreenActions()) } }
        composeRule.waitForIdle()
        val before = watching()
        shown = true
        composeRule.waitForIdle()
        assertTrue(watching() > before)
        shown = false
        composeRule.waitForIdle()
        assertEquals(before, watching())
    }

    @Test
    fun backWhileTheWordsAreBeingPutInTimeStopsThatAndLeavesTheWords() {
        var dismissed = 0
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state(following(playing = false)), ScreenActions(onDismissLyrics = { dismissed++ })) } }
        val strip = composeRule.onNodeWithText(composeRule.activity.getString(R.string.lyrics_sync_hint))
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.lyrics_sync)).performClick()
        strip.assertExists()
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        strip.assertDoesNotExist()
        assertEquals(0, dismissed)
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test
    fun onATvTheRemoteLandsOnTheBarsFirstToolAsTheWordsComeAndGo() {
        val words = state().copy(phone = Phone.TV)
        var shown by mutableStateOf(words.copy(lyrics = "", lyricLines = emptyList()))
        composeRule.setContent {
            // As with a remote, where the tools take focus.
            val modes = LocalInputModeManager.current
            remember { modes.requestInputMode(InputMode.Keyboard) }
            CrosstuneTheme { LyricsScreen(shown, ScreenActions()) }
        }
        fun tool(label: Int) = composeRule.onNodeWithContentDescription(composeRule.activity.getString(label))
        tool(R.string.visuals_show).assertIsFocused()
        // The words put their own tools first on the bar, and the remote goes there.
        shown = words
        tool(R.string.lyrics_learn).assertIsFocused()
        // Back from practising, it's on Study, which opened it; with the words gone again, on the first tool there is.
        shown = words.copy(practice = Practice(queue = emptyList(), total = 0))
        composeRule.waitForIdle()
        shown = words
        tool(R.string.lyrics_study).assertIsFocused()
        shown = words.copy(lyrics = "", lyricLines = emptyList())
        tool(R.string.visuals_show).assertIsFocused()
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
            // Main's bar scrolls, and the app's button can start past its end.
            button.performScrollTo()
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
